package com.vidgrab.app

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Joins a video-only MP4 and an audio-only MP4 into one file by copying the media data and rewriting the sample
 *  tables, without decoding anything and without asking the platform to re-mux.
 *
 *  The platform muxer costs about a millisecond per sample on the phone this was written for: a two hour video is
 *  460,000 samples and seven minutes of merge after a one minute download. Copying the two payloads and shifting the
 *  chunk offsets is one bulk pass over the bytes, and the tables are a few hundred kilobytes.
 *
 *  Everything here works on the files' own box structure, so it can be tested on a desktop JVM. A file whose tables
 *  cannot be read, or a fragmented file whose samples live in moof boxes, is refused with [Fail] and the caller keeps
 *  its old merge path: a correct slow file beats a fast broken one.
 */
object Mp4Remux {

    class Fail(message: String) : Exception(message)

    /** What the merge actually wrote, taken from the sample tables, not from a duration read. */
    class Result(
        val vSamples: Long, val aSamples: Long,
        val vEndUs: Long, val aEndUs: Long,
        val bytes: Long,
        /** Where each track starts on the content timeline, in microseconds. The same number for both means the two
         *  streams began together; a difference is the offset the merge now carries into the edit list. */
        val vStartUs: Long = 0, val aStartUs: Long = 0,
        /** How far each track is actually held back in the merged file, in microseconds: the difference between the
         *  two starts plus whatever the stream's own init segment asked for. */
        val vHoldUs: Long = 0, val aHoldUs: Long = 0,
        /** Each input's first edit as it stated it ("duration/mediaTime"), or "none", for the log. */
        val vEdit: String = "none", val aEdit: String = "none",
    )

    private const val BUF = 1 shl 20

    // ---------------------------------------------------------------- boxes

    private class Box(val type: String, val start: Long, val size: Long, val header: Int) {
        val bodyStart get() = start + header
        val bodySize get() = size - header
        val end get() = start + size
    }

    private fun readAt(raf: RandomAccessFile, at: Long, n: Int): ByteArray {
        val b = ByteArray(n)
        raf.seek(at)
        raf.readFully(b)
        return b
    }

    private fun boxes(raf: RandomAccessFile, from: Long, to: Long): List<Box> {
        val out = ArrayList<Box>()
        var pos = from
        while (pos + 8 <= to) {
            val hdr = readAt(raf, pos, 8)
            val size32 = ((hdr[0].toLong() and 0xff) shl 24) or ((hdr[1].toLong() and 0xff) shl 16) or
                ((hdr[2].toLong() and 0xff) shl 8) or (hdr[3].toLong() and 0xff)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var size = size32
            var header = 8
            if (size32 == 1L) {
                val big = readAt(raf, pos + 8, 8)
                size = 0
                for (i in 0 until 8) size = (size shl 8) or (big[i].toLong() and 0xff)
                header = 16
            } else if (size32 == 0L) {
                size = to - pos
            }
            if (size < header || pos + size > to) break
            out.add(Box(type, pos, size, header))
            pos += size
        }
        return out
    }

    private fun child(raf: RandomAccessFile, parent: Box, type: String): Box? =
        boxes(raf, parent.bodyStart, parent.end).firstOrNull { it.type == type }

    private fun path(raf: RandomAccessFile, start: Box, vararg types: String): Box? {
        var cur: Box? = start
        for (t in types) {
            cur = cur?.let { child(raf, it, t) } ?: return null
        }
        return cur
    }

    private fun u32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xff) shl 24) or ((b[at + 1].toLong() and 0xff) shl 16) or
            ((b[at + 2].toLong() and 0xff) shl 8) or (b[at + 3].toLong() and 0xff)

    private fun u64(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[at + i].toLong() and 0xff)
        return v
    }

    private fun put32(b: ByteArray, at: Int, v: Long) {
        b[at] = ((v shr 24) and 0xff).toByte()
        b[at + 1] = ((v shr 16) and 0xff).toByte()
        b[at + 2] = ((v shr 8) and 0xff).toByte()
        b[at + 3] = (v and 0xff).toByte()
    }

    private fun put64(b: ByteArray, at: Int, v: Long) {
        for (i in 0 until 8) b[at + i] = ((v shr (56 - 8 * i)) and 0xff).toByte()
    }

    /** One sample as the fragments describe it: where its bytes are in the input, how big it is, how long it lasts and
     *  whether a player can start decoding there. */
    private class Sample(val offset: Long, val size: Long, val dur: Long, val sync: Boolean,
                         /** Composition offset: how far this sample's presentation time sits from its decode time. A
                          *  stream with B-frames lives or dies by this, and dropping it is what broke his video. */
                         val cts: Int = 0)

    /** Reads the samples of a fragmented file out of its moof/traf/trun boxes.
     *
     *  A fragmented MP4 keeps no sample table in moov: every fragment carries its own run of samples with a base time
     *  and a byte offset, and the defaults live in trex/tfhd. Rebuilding those runs into one index is arithmetic on
     *  numbers the file already states, so nothing is decoded and nothing is guessed: a run that does not state its
     *  sizes or durations and has no default to fall back on is refused rather than filled in. */
    /** The samples of one fragmented input, and the decode time the track's first fragment states it starts at. */
    private class Frags(val samples: List<Sample>, val baseTicks: Long)

    private fun fragmentSamples(raf: RandomAccessFile, top: List<Box>, moov: Box, trak: Box): Frags {
        val tkhd = path(raf, trak, "mdia", "hdlr")?.let { path(raf, trak, "tkhd") } ?: path(raf, trak, "tkhd")
            ?: throw Fail("no track header")
        val tk = readAt(raf, tkhd.bodyStart, minOf(tkhd.bodySize, 24L).toInt())
        val version = tk[0].toInt()
        val trackId = if (version == 1) u32(tk, 20) else u32(tk, 12)

        // trex defaults for this track: description index, duration, size, flags.
        var defDur = 0L
        var defSize = 0L
        var defFlags = 0L
        val mvex = child(raf, moov, "mvex") ?: throw Fail("fragmented without mvex")
        for (t in boxes(raf, mvex.bodyStart, mvex.end).filter { it.type == "trex" }) {
            val b = readAt(raf, t.bodyStart, t.bodySize.toInt())
            if (u32(b, 4) != trackId) continue
            defDur = u32(b, 12)
            defSize = u32(b, 16)
            defFlags = u32(b, 20)
        }

        val out = ArrayList<Sample>()
        // The decode time the first fragment starts at. Every fragment states its own in tfdt, and the merge used to
        // ignore it: both tracks were rebuilt from zero, so two streams that do not start at the same instant came out
        // shifted by exactly that difference. Durations still added up, which is why the log looked right while the
        // picture played behind the sound.
        var firstBase = -1L
        for (moof in top.filter { it.type == "moof" }) {
            for (traf in boxes(raf, moof.bodyStart, moof.end).filter { it.type == "traf" }) {
                val tfhd = child(raf, traf, "tfhd") ?: continue
                val tf = readAt(raf, tfhd.bodyStart, tfhd.bodySize.toInt())
                val tfFlags = u32(tf, 0) and 0xffffff
                val tfTrack = u32(tf, 4)
                if (tfTrack != trackId) continue
                var at = 8
                var baseData = moof.start
                if (tfFlags and 0x1L != 0L) { baseData = u64(tf, at); at += 8 }
                if (tfFlags and 0x2L != 0L) at += 4
                var runDur = defDur
                var runSize = defSize
                var runFlags = defFlags
                if (tfFlags and 0x8L != 0L) { runDur = u32(tf, at); at += 4 }
                if (tfFlags and 0x10L != 0L) { runSize = u32(tf, at); at += 4 }
                if (tfFlags and 0x20L != 0L) { runFlags = u32(tf, at); at += 4 }

                // tfdt: the absolute decode time of this fragment's first sample. Read for the track's start, which the
                // output has to state as an edit; the samples themselves are still written back to back.
                child(raf, traf, "tfdt")?.let { tfdt ->
                    val td = readAt(raf, tfdt.bodyStart, minOf(tfdt.bodySize, 12L).toInt())
                    if (td.size >= 8) {
                        val base = if (td[0].toInt() == 1 && td.size >= 12) u64(td, 4) else u32(td, 4)
                        if (firstBase < 0L) firstBase = base
                    }
                }

                for (trun in boxes(raf, traf.bodyStart, traf.end).filter { it.type == "trun" }) {
                    val tr = readAt(raf, trun.bodyStart, trun.bodySize.toInt())
                    val trFlags = u32(tr, 0) and 0xffffff
                    val count = u32(tr, 4).toInt()
                    var p = 8
                    var dataOffset = 0L
                    if (trFlags and 0x1L != 0L) { dataOffset = u32(tr, p).toInt().toLong(); p += 4 }
                    var firstFlags: Long? = null
                    if (trFlags and 0x4L != 0L) { firstFlags = u32(tr, p); p += 4 }
                    val perDur = trFlags and 0x100L != 0L
                    val perSize = trFlags and 0x200L != 0L
                    val perFlags = trFlags and 0x400L != 0L
                    val perCts = trFlags and 0x800L != 0L
                    var off = baseData + dataOffset
                    for (i in 0 until count) {
                        val dur = if (perDur) { val v = u32(tr, p); p += 4; v } else runDur
                        val size = if (perSize) { val v = u32(tr, p); p += 4; v } else runSize
                        val cts = if (perCts) { val v = u32(tr, p).toInt(); p += 4; v } else 0
                        val flags = if (perFlags) { val v = u32(tr, p); p += 4; v } else runFlags
                        val effective = if (i == 0 && firstFlags != null) firstFlags else flags
                        // Bit 16 is "sample is not a sync sample"; everything else can be decoded from.
                        val sync = (effective and 0x00010000L) == 0L
                        if (dur <= 0 || size <= 0) throw Fail("fragment states no size or duration")
                        out.add(Sample(off, size, dur, sync, cts))
                        off += size
                    }
                }
            }
        }
        if (out.isEmpty()) throw Fail("no samples in the fragments")
        return Frags(out, if (firstBase < 0L) 0L else firstBase)
    }

    // ---------------------------------------------------------------- one input

    /** One input file: its single track, where its media data sits, and where that data will sit in the output. */
    private class Input(
        val file: File,
        val raf: RandomAccessFile,
        val moov: Box,
        val trak: Box,
        val stbl: Box,
        val handler: String,
        val mdhdTimescale: Long,
        val sampleCount: Long,
        val endUs: Long,
        /** Media data spans in this file, in output order. */
        val spans: List<Box>,
        /** Where each span's body starts in the output. */
        val newStarts: LongArray,
        /** Samples read from the fragments, or null when the file has a plain sample table. */
        val samples: List<Sample>?,
        /** The first sample's presentation time in media ticks: the decode time it lands on plus its composition
         *  offset. Zero for a plain sample table, whose own edit list is left alone. */
        val firstPts: Long = 0,
        /** Where this track starts on the content timeline, in microseconds: the decode time its first fragment states
         *  (tfdt) plus its first composition offset. Two streams that do not start at the same instant must keep that
         *  difference in the merged file, or the picture and the sound are shifted against each other for the whole
         *  file. Zero for a plain sample table, whose own edit list already says where it starts. */
        val startUs: Long = 0,
        /** The input's own movie timescale, needed to read its edit list. Zero when it has no movie header. */
        val movieScale: Long = 0,
        /** How long the input's first edit holds the track back before it plays anything, in microseconds: an empty
         *  edit (media time -1) in the stream's init segment. Dropped by the merge until now, which moved the whole
         *  stream that much earlier and put the picture behind the sound for the rest of the file. */
        val editEmptyUs: Long = 0,
        /** The first edit as the input stated it, for the log: "duration/mediaTime" or "none". */
        val editDesc: String = "none",
    ) {
        /** Where each sample of a fragmented input lands in the output, once the layout is decided. Null until then,
         *  and always null for a plain sample table, whose chunk offsets are mapped through [newStarts] instead. */
        var sampleOffsets: LongArray? = null
    }

    /** One contiguous run of one input's bytes that will sit at one place in the output: about a second of one track,
     *  or, for a plain sample table, one whole media span. */
    private class Piece(val inp: Input, val src: Long, val len: Long,
                        val firstSample: Int, val count: Int, val startUs: Long)

    /** How much media one piece holds. A player reads a few seconds ahead of the point it is playing, so a second is
     *  enough for the two tracks to stay within one piece of each other in the file, and it keeps the number of reads
     *  and writes in the thousands instead of the hundreds of thousands a per-sample copy would need. */
    private const val WINDOW_US = 1_000_000L

    /** The samples of one track grouped into pieces of about [windowUs], each a contiguous run of the input. A piece
     *  ends early where the source stops being contiguous, so a file whose samples are not laid out in order is still
     *  copied correctly instead of silently scrambled. */
    private fun windows(inp: Input, windowUs: Long): List<Piece> {
        val s = inp.samples ?: return emptyList()
        val scale = if (inp.mdhdTimescale > 0) inp.mdhdTimescale else 1
        val windowTicks = maxOf(windowUs * scale / 1_000_000L, 1L)
        val out = ArrayList<Piece>()
        var i = 0
        var ticksSoFar = 0L
        while (i < s.size) {
            var j = i + 1
            var ticks = s[i].dur
            var len = s[i].size
            var end = s[i].offset + s[i].size
            while (j < s.size && ticks < windowTicks && s[j].offset == end) {
                ticks += s[j].dur
                len += s[j].size
                end = s[j].offset + s[j].size
                j++
            }
            out.add(Piece(inp, s[i].offset, len, i, j - i, ticksSoFar * 1_000_000L / scale))
            for (k in i until j) ticksSoFar += s[k].dur
            i = j
        }
        return out
    }

    /** The two tracks' pieces in one order: whichever comes first in time, the picture on a tie. */
    private fun interleave(v: List<Piece>, a: List<Piece>): List<Piece> {
        val out = ArrayList<Piece>(v.size + a.size)
        var i = 0
        var j = 0
        while (i < v.size || j < a.size) {
            val takeVideo = j >= a.size || (i < v.size && v[i].startUs <= a[j].startUs)
            if (takeVideo) out.add(v[i++]) else out.add(a[j++])
        }
        return out
    }

    private fun open(file: File): Input {
        val raf = RandomAccessFile(file, "r")
        val top = boxes(raf, 0, raf.length())
        val moov = top.firstOrNull { it.type == "moov" } ?: throw Fail("no moov in " + file.name)
        val traks = boxes(raf, moov.bodyStart, moov.end).filter { it.type == "trak" }
        if (traks.size != 1) throw Fail("expected one track in " + file.name + ", found " + traks.size)
        val trak = traks[0]
        val stbl = path(raf, trak, "mdia", "minf", "stbl") ?: throw Fail("no sample table in " + file.name)
        val fragmented = path(raf, moov, "mvex") != null || top.any { it.type == "moof" }
        val hdlr = path(raf, trak, "mdia", "hdlr") ?: throw Fail("no handler in " + file.name)
        val handler = String(readAt(raf, hdlr.bodyStart + 8, 4), Charsets.ISO_8859_1)
        val mdhd = path(raf, trak, "mdia", "mdhd") ?: throw Fail("no media header in " + file.name)
        val mdhdBody = readAt(raf, mdhd.bodyStart, mdhd.bodySize.toInt())
        val version = mdhdBody[0].toInt()
        val timescale = if (version == 1) u32(mdhdBody, 20) else u32(mdhdBody, 12)
        if (timescale <= 0) throw Fail("bad timescale in " + file.name)

        // Sample count and the time the last sample ends, both from the tables.
        val stsz = child(raf, stbl, "stsz") ?: throw Fail("no sample sizes in " + file.name)
        val stszBody = readAt(raf, stsz.bodyStart, minOf(stsz.bodySize, 12L).toInt())
        val fixed = u32(stszBody, 4)
        val sampleCount = if (fixed != 0L) u32(stszBody, 8) else u32(stszBody, 8)
        val stts = child(raf, stbl, "stts") ?: throw Fail("no time table in " + file.name)
        val sttsBody = readAt(raf, stts.bodyStart, stts.bodySize.toInt())
        val entries = u32(sttsBody, 4).toInt()
        var total = 0L
        var i = 0
        while (i < entries && 8 + 8 * (i + 1) <= sttsBody.size) {
            val count = u32(sttsBody, 8 + 8 * i)
            val delta = u32(sttsBody, 12 + 8 * i)
            total += count * delta
            i++
        }
        val endUs = if (timescale > 0) total * 1_000_000L / timescale else 0L
        // A fragmented file keeps an empty sample table in moov; its samples are read from the fragments below.
        if (!fragmented && sampleCount <= 0) throw Fail("no samples in " + file.name)

        val spans = top.filter { it.type == "mdat" }
        if (spans.isEmpty()) throw Fail("no media data in " + file.name)
        // The input's own edit list: an empty edit in the init segment is the stream saying "hold me back this long".
        val inputMovieScale = run {
            val mv = child(raf, moov, "mvhd")
            if (mv == null) 0L else {
                val raw = readAt(raf, mv.bodyStart, minOf(mv.bodySize, 32L).toInt())
                if (raw.size < 20) 0L else if (raw[0].toInt() == 1) u32(raw, 20) else u32(raw, 12)
            }
        }
        val firstEd = firstEdit(raf, trak)
        val editEmptyUs = if (firstEd != null && firstEd[1] < 0L && inputMovieScale > 0)
            firstEd[0] * 1_000_000L / inputMovieScale else 0L
        val editDesc = if (firstEd == null) "none" else firstEd[0].toString() + "/" + firstEd[1]
        if (fragmented) {
            val frags = fragmentSamples(raf, top, moov, trak)
            val samples = frags.samples
            val dur = samples.sumOf { it.dur }
            // Where the picture or the sound actually starts on the presentation timeline. A stream with B-frames
            // decodes its first sample at 0 but shows it two frames later, and that difference is what an edit list
            // exists to state. The output needs it, because the input's own edit list cannot be reused.
            var dts = 0L
            var earliest = Long.MAX_VALUE
            for (s in samples) {
                val pts = dts + s.cts
                if (pts < earliest) earliest = pts
                dts += s.dur
            }
            val firstPts = if (earliest == Long.MAX_VALUE || earliest < 0L) 0L else earliest
            // Where the track itself begins, in microseconds: the fragment's own stated start plus the composition
            // offset of its first presented frame.
            val startUs = if (timescale > 0) (frags.baseTicks + firstPts) * 1_000_000L / timescale else 0L
            return Input(file, raf, moov, trak, stbl, handler, timescale, samples.size.toLong(),
                if (timescale > 0) dur * 1_000_000L / timescale else 0L, spans, LongArray(spans.size), samples,
                firstPts, startUs, inputMovieScale, editEmptyUs, editDesc)
        }
        return Input(file, raf, moov, trak, stbl, handler, timescale, sampleCount, endUs, spans, LongArray(spans.size),
            null, 0L, 0L, inputMovieScale, editEmptyUs, editDesc)
    }

    /** A trak rebuilt for the output: chunk offsets moved to where the payload landed, and, for a fragmented input,
     *  a whole sample table built from the fragment runs.
     *
     *  Two fields are set here that the inputs cannot supply, and both were wrong in 1.6.52:
     *  - the track ID. Each input is a one-track file, so both carry track_ID 1, and the merged file had two tracks
     *    with the same ID. Android's player keys its audio and video sources by that number, so the second track
     *    overwrote the first: the file played sound and showed no picture while ffmpeg read it as perfect.
     *  - the track duration. A fragmented DASH stream keeps 0 in tkhd (the fragments carry the real timing), and the
     *    merge never wrote it, so the finished file declared a track of length zero next to a movie of 87 minutes.
     *  A player that reads tkhd for its timeline got a nonsense length from it.
     */
    private fun rebuildTrak(inp: Input, newTrackId: Long, movieScale: Long, delayUs: Long = 0L): ByteArray {
        val samples = inp.samples
        val newMdia: ByteArray
        if (samples != null) {
            val stsd = child(inp.raf, inp.stbl, "stsd") ?: throw Fail("no sample description in " + inp.file.name)
            val stsdBytes = readAt(inp.raf, stsd.start, stsd.size.toInt())
            val stbl = buildStbl(inp, samples, stsdBytes)
            val minf = path(inp.raf, inp.trak, "mdia", "minf")!!
            val newMinf = rebuild(inp.raf, minf, mapOf("stbl" to stbl))
            val mdia = path(inp.raf, inp.trak, "mdia")!!
            val mdhd = path(inp.raf, inp.trak, "mdia", "mdhd")!!
            // A fragmented file's media header carries no useful duration; the fragments just told us what it is.
            val newMdhd = patchDuration(inp.raf, mdhd, samples.sumOf { it.dur })
            newMdia = rebuild(inp.raf, mdia, mapOf("minf" to newMinf, "mdhd" to newMdhd))
        } else {
            val stco = child(inp.raf, inp.stbl, "stco") ?: child(inp.raf, inp.stbl, "co64")
                ?: throw Fail("no chunk offsets in " + inp.file.name)
            val is64 = stco.type == "co64"
            val stcoBody = readAt(inp.raf, stco.bodyStart, stco.bodySize.toInt())
            val count = u32(stcoBody, 4).toInt()
            val ents = count
            val need = 8 + ents * (if (is64) 8 else 4)
            if (need > stcoBody.size) throw Fail("truncated chunk table in " + inp.file.name)
            for (i in 0 until ents) {
                val at = 8 + i * (if (is64) 8 else 4)
                val old = if (is64) u64(stcoBody, at) else u32(stcoBody, at)
                // Which media span this chunk lives in, and where that span now starts.
                var idx = -1
                for (k in inp.spans.indices) {
                    val sp = inp.spans[k]
                    if (old >= sp.bodyStart && old < sp.end) { idx = k; break }
                }
                if (idx < 0) throw Fail("chunk offset outside the media data in " + inp.file.name)
                val moved = inp.newStarts[idx] + (old - inp.spans[idx].bodyStart)
                if (is64) put64(stcoBody, at, moved) else {
                    if (moved > 0xffffffffL) throw Fail("offset needs 64 bits in " + inp.file.name)
                    put32(stcoBody, at, moved)
                }
            }
            // Rebuild trak with the new stco body, leaving every other byte as it was.
            val newStco = box(stco.type, stcoBody)
            val newStbl = rebuild(inp.raf, inp.stbl, mapOf("stco" to newStco, "co64" to newStco))
            val minf = path(inp.raf, inp.trak, "mdia", "minf")!!
            val newMinf = rebuild(inp.raf, minf, mapOf("stbl" to newStbl))
            val mdia = path(inp.raf, inp.trak, "mdia")!!
            newMdia = rebuild(inp.raf, mdia, mapOf("minf" to newMinf))
        }
        val replace = HashMap<String, ByteArray>()
        val drop = HashSet<String>()
        replace["mdia"] = newMdia
        if (samples != null) {
            // The input's edit list describes the timeline of the sample table that was just thrown away, so it is
            // rebuilt here rather than copied. A DASH init states segment_duration 0 ("unknown") and media_time
            // 1024; a player that reads that against the new table starts the picture late or shows nothing while
            // every count and the movie length still add up. That is what 1.6.54 shipped.
            val stated = firstEdit(inp.raf, inp.trak)?.let { it[1] }
            val mediaTime = if (stated != null && stated >= 0L) stated else inp.firstPts
            // The other track started earlier than this one by [delayUs]: say so with an empty edit, which is how a
            // file states "hold this track back", instead of starting it early and playing the whole file out of sync.
            // The track is held back by whatever the other stream's start needs plus whatever this stream's own init
            // said, so an input that states a delay keeps it instead of being moved earlier.
            val holdUs = delayUs + inp.editEmptyUs
            val emptyTicks = if (movieScale > 0) holdUs * movieScale / 1_000_000L else 0L
            if (emptyTicks > 0L || mediaTime > 0L) {
                // The play segment states the media that is actually there from mediaTime on, in movie ticks; the
                // empty edit in front of it is the delay. Stating the whole media length there instead would make the
                // track claim a few frames it does not have.
                val mediaStartUs = if (inp.mdhdTimescale > 0) mediaTime * 1_000_000L / inp.mdhdTimescale else 0L
                val playTicks = if (movieScale > 0) maxOf(0L, inp.endUs - mediaStartUs) * movieScale / 1_000_000L else 0L
                replace["edts"] = box("edts", box("elst", elstBox(playTicks, mediaTime, emptyTicks)))
            } else {
                // No edit is the same statement as "start at the media's first sample": an empty edit would hold the
                // track back by a gap instead, which is the one thing that must never be carried over.
                drop.add("edts")
            }
        }
        val tkhd = path(inp.raf, inp.trak, "tkhd")
        if (tkhd != null) {
            val b = readAt(inp.raf, tkhd.start, tkhd.size.toInt())
            val ver = b[tkhd.header].toInt()
            val idAt = tkhd.header + if (ver == 1) 20 else 12
            if (newTrackId > 0 && idAt + 4 <= b.size) put32(b, idAt, newTrackId)
            val durAt = tkhd.header + if (ver == 1) 28 else 20
            val dur = if (movieScale > 0) inp.endUs * movieScale / 1_000_000L else 0L
            if (ver == 1 && durAt + 8 <= b.size) put64(b, durAt, dur) else if (durAt + 4 <= b.size) put32(b, durAt, dur)
            replace["tkhd"] = b
        }
        // tkhd | edts | mdia: the edit list goes where every player looks for it, whether or not the input had one.
        return rebuild(inp.raf, inp.trak, replace, drop, "edts", "tkhd", replace["edts"])
    }

    /** The media time the track's first edit starts at, or null when it has no edit list. A negative value is an empty
     *  edit: a gap in front of the media, not a place to start reading it. */
    /** The track's first edit as [segment duration, media time] in the input's own units, or null when it has none.
     *  A media time of -1 is an empty edit: the file is saying "hold this track back for this long", which is a
     *  statement the merged track has to keep, because dropping it moves the whole stream earlier by that much. */
    private fun firstEdit(raf: RandomAccessFile, trak: Box): LongArray? {
        val edts = child(raf, trak, "edts") ?: return null
        val elst = child(raf, edts, "elst") ?: return null
        if (elst.bodySize < 20L) return null
        val b = readAt(raf, elst.bodyStart, minOf(elst.bodySize, 44L).toInt())
        if (u32(b, 4) < 1L) return null
        return if (b[0].toInt() == 1) {
            if (b.size < 32) null else longArrayOf(u64(b, 8), ByteBuffer.wrap(b).getLong(16))
        } else {
            longArrayOf(u32(b, 8), ByteBuffer.wrap(b).getInt(12).toLong())
        }
    }

    /** One edit that plays the media from [mediaTime] for [duration] movie ticks: the entry ffmpeg writes, and the one
     *  every player reads. Version 0, because 32-bit fields are what the platform parsers expect. */
    private fun elstBox(duration: Long, mediaTime: Long, emptyTicks: Long = 0L): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        writeU32(out, 0)
        writeU32(out, if (emptyTicks > 0L) 2 else 1)
        if (emptyTicks > 0L) {
            // Entry one is an empty edit: nothing plays for this long, which delays the track by exactly that much.
            writeU32(out, emptyTicks)
            writeU32(out, 0xffffffffL)     // media_time -1: an empty edit, not a place in the media
            writeU32(out, 0x00010000)
        }
        writeU32(out, duration)
        writeU32(out, mediaTime and 0xffffffffL)
        writeU32(out, 0x00010000)      // media_rate 1.0
        return out.toByteArray()
    }

    /** Copy [box] with some of its children replaced; children not named are copied byte for byte, and children named
     *  in [drop] are left out. A child the input does not have can be added with [insert], which goes in right after
     *  the child of type [insertAfter]. */
    private fun rebuild(raf: RandomAccessFile, box: Box, replace: Map<String, ByteArray>,
                        drop: Set<String> = emptySet(),
                        insertType: String? = null, insertAfter: String? = null, insert: ByteArray? = null): ByteArray {
        val kids = boxes(raf, box.bodyStart, box.end).filter { it.type !in drop }
        // A box the input does not carry at all cannot be replaced into place - replace only swaps children that are
        // already there - so it has to be added, right after the child named here. This is what made the new edit list
        // come out of a fragmented input that has no edts of its own as no edit list at all.
        val insertBytes: ByteArray? = if (insert != null && insertType != null && insertAfter != null &&
            kids.any { it.type == insertAfter } && kids.none { it.type == insertType }) insert else null
        var size = box.header.toLong() + (insertBytes?.size?.toLong() ?: 0L)
        for (k in kids) size += if (replace.containsKey(k.type)) replace[k.type]!!.size.toLong() else k.size
        if (size > Int.MAX_VALUE) throw Fail("box too large")
        val out = ByteArray(size.toInt())
        var at = 0
        // Header of the outer box: keep the original bytes, then fix the 32-bit size.
        val head = readAt(raf, box.start, box.header)
        System.arraycopy(head, 0, out, 0, box.header)
        put32(out, 0, size)
        at = box.header
        var added = false
        for (k in kids) {
            val bytes = replace[k.type] ?: readAt(raf, k.start, k.size.toInt())
            System.arraycopy(bytes, 0, out, at, bytes.size)
            at += bytes.size
            if (insertBytes != null && !added && k.type == insertAfter) {
                System.arraycopy(insertBytes, 0, out, at, insertBytes.size)
                at += insertBytes.size
                added = true
            }
        }
        return out
    }

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArray(8 + body.size)
        put32(out, 0, (8 + body.size).toLong())
        System.arraycopy(type.toByteArray(Charsets.ISO_8859_1), 0, out, 4, 4)
        System.arraycopy(body, 0, out, 8, body.size)
        return out
    }

    /** Rewrites the duration field of mvhd, tkhd or mdhd in place and returns the whole box. */
    private fun patchDuration(raf: RandomAccessFile, box: Box, duration: Long): ByteArray {
        val b = readAt(raf, box.start, box.size.toInt())
        val ver = b[box.header].toInt()
        val off = when (box.type) {
            "mvhd" -> box.header + if (ver == 1) 24 else 16
            "tkhd" -> box.header + if (ver == 1) 28 else 20
            "mdhd" -> box.header + if (ver == 1) 24 else 16
            else -> return b
        }
        if (off + 4 > b.size) return b
        if (ver == 1 && off + 8 <= b.size) put64(b, off, duration) else put32(b, off, duration)
        return b
    }

    /** The sample table for a fragmented input: sizes, durations, one chunk per sample, and the sync samples. */
    private fun buildStbl(inp: Input, samples: List<Sample>, stsd: ByteArray): ByteArray {
        val n = samples.size
        // stts: runs of the same duration.
        var cttsBox: ByteArray? = null
        val sttsOut = java.io.ByteArrayOutputStream()
        var k = 0
        val pairs = ArrayList<Pair<Long, Long>>()
        while (k < n) {
            val d = samples[k].dur
            var j = k
            while (j < n && samples[j].dur == d) j++
            pairs.add((j - k).toLong() to d)
            k = j
        }
        writeU32(sttsOut, 0) // version + flags
        writeU32(sttsOut, pairs.size.toLong())
        for ((count, delta) in pairs) { writeU32(sttsOut, count); writeU32(sttsOut, delta) }

        // stsz: every size listed.
        val stszOut = java.io.ByteArrayOutputStream()
        writeU32(stszOut, 0)
        writeU32(stszOut, 0)             // sample_size 0: the table follows
        writeU32(stszOut, n.toLong())
        for (sm in samples) writeU32(stszOut, sm.size)

        // ctts: the composition offsets the fragments carried. A fragmented stream with B-frames keeps presentation
        // order here, and the merge used to drop it: every count still matched and a player stopped partway through
        // because the presentation times no longer lined up with the decode times.
        val ctsRuns = ArrayList<Pair<Long, Int>>()
        var ci = 0
        while (ci < n) {
            val v = samples[ci].cts
            var cj = ci
            while (cj < n && samples[cj].cts == v) cj++
            ctsRuns.add((cj - ci).toLong() to v)
            ci = cj
        }
        if (ctsRuns.size > 1 || (ctsRuns.isNotEmpty() && ctsRuns[0].second != 0)) {
            val neg = ctsRuns.any { it.second < 0 }
            val cttsOut = java.io.ByteArrayOutputStream()
            writeU32(cttsOut, if (neg) 0x01000000 else 0)   // version 1 carries signed offsets
            writeU32(cttsOut, ctsRuns.size.toLong())
            for ((c, v) in ctsRuns) {
                writeU32(cttsOut, c)
                if (neg) writeI32(cttsOut, v) else writeU32(cttsOut, v.toLong() and 0xffffffffL)
            }
            cttsBox = box("ctts", cttsOut.toByteArray())
        }

        // One chunk per sample, so stsc is a single entry and stco lists every sample's offset.
        val stscOut = java.io.ByteArrayOutputStream()
        writeU32(stscOut, 0)
        writeU32(stscOut, 1)
        writeU32(stscOut, 1)             // first_chunk
        writeU32(stscOut, 1)             // samples per chunk
        writeU32(stscOut, 1)             // sample description index

        val stcoOut = java.io.ByteArrayOutputStream()
        writeU32(stcoOut, 0)
        writeU32(stcoOut, n.toLong())
        val offs = inp.sampleOffsets
        for (i in samples.indices) writeU32(stcoOut, offs?.get(i) ?: mapOffset(inp, samples[i].offset))

        val parts = ArrayList<ByteArray>()
        parts.add(stsd)
        parts.add(box("stts", sttsOut.toByteArray()))
        cttsBox?.let { parts.add(it) }
        parts.add(box("stsc", stscOut.toByteArray()))
        parts.add(box("stsz", stszOut.toByteArray()))
        val syncIdx = samples.indices.filter { samples[it].sync }
        if (syncIdx.size != n) {
            val stssOut = java.io.ByteArrayOutputStream()
            writeU32(stssOut, 0)
            writeU32(stssOut, syncIdx.size.toLong())
            for (idx in syncIdx) writeU32(stssOut, (idx + 1).toLong())
            parts.add(box("stss", stssOut.toByteArray()))
        }
        parts.add(box("stco", stcoOut.toByteArray()))
        val body = java.io.ByteArrayOutputStream()
        for (p2 in parts) body.write(p2)
        return box("stbl", body.toByteArray())
    }

    /** Where a byte that lives in one of the input's media spans ends up in the output. */
    private fun mapOffset(inp: Input, old: Long): Long {
        for (k in inp.spans.indices) {
            val sp = inp.spans[k]
            if (old >= sp.bodyStart && old < sp.end) return inp.newStarts[k] + (old - sp.bodyStart)
        }
        throw Fail("sample outside the media data in " + inp.file.name)
    }

    private fun writeI32(out: java.io.ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xff)
        out.write((v ushr 16) and 0xff)
        out.write((v ushr 8) and 0xff)
        out.write(v and 0xff)
    }

    private fun writeU32(out: java.io.ByteArrayOutputStream, v: Long) {
        out.write(((v shr 24) and 0xff).toInt())
        out.write(((v shr 16) and 0xff).toInt())
        out.write(((v shr 8) and 0xff).toInt())
        out.write((v and 0xff).toInt())
    }

    // ---------------------------------------------------------------- merge

    fun isFragmented(file: File): Boolean = try {
        RandomAccessFile(file, "r").use { raf ->
            val top = boxes(raf, 0, raf.length())
            val moov = top.firstOrNull { it.type == "moov" } ?: return true
            top.any { it.type == "moof" } || path(raf, moov, "mvex") != null
        }
    } catch (_: Throwable) { true }

    /** The bulk merge, and from 1.6.59 the DEFAULT: the platform muxer is the fallback.
     *
     *  Why the platform muxer stopped being the default (29 December 2026): it costs about a millisecond per sample on
     *  his phone. His 1.6.58 log has 58,602 ms of a 135,548 ms download inside MediaMuxer for 240,811,828 bytes in:
     *  271 us per sample, 43% of the whole job spent after the bytes were already on disk, for a file that only needed
     *  two payloads copied and one index rewritten.
     *
     *  Why this path is now safe to be the default, when 1.6.55 shipped it and his phone stuttered: its output had
     *  every count right and still had one structural difference from a muxed file. It wrote all of the video payload
     *  and then all of the audio payload, so a player reading both tracks in time order jumped between the two ends of
     *  a 250 MB file for every sample. It now lays the payload out in time order in runs of about a second, which is
     *  what a muxer writes and what the phone's player reads.
     *
     *  The history that made it safe to turn on at all: it was switched off on 20 December 2026 after a 513 MB
     *  download merged with both tracks counted to their declared end and still broke partway through playback; the
     *  cause was a missing ctts box, because the merge read each fragment's per-sample composition offset and stepped
     *  over it. Proved by decoding a fragmented pair WITH B-frames (x264 veryfast, has_b_frames=2) end to end before
     *  and after, and then a 10-minute 720p pair: 18,000 of 18,000 frames. Never prove a merge correct from sample
     *  counts or durations; they were right while the file was broken. */
    const val ENABLED = true

    /** A track that ends more than two seconds before the duration the source declares lost samples on the way here.
     *  The platform merge applies the same rule to its own counts, so both paths hold a file to one standard. A declared
     *  duration of zero means the source did not say, and then nothing is claimed. */
    fun shortOf(endUs: Long, declaredMs: Long): Boolean =
        declaredMs > 0 && endUs > 0 && endUs < declaredMs * 1000L - 2_000_000L

    /** Merge [video] and [audio] into [out]. Throws [Fail] when either file's tables cannot be used. */
    fun merge(video: File, audio: File, out: File): Result {
        val v = open(video)
        val a = open(audio)
        try {
            if (v.handler != "vide" && a.handler != "vide") throw Fail("no video track")
            if (v.handler != "soun" && a.handler != "soun") throw Fail("no audio track")
            val ftyp = run {
                val raf = RandomAccessFile(video, "r")
                try {
                    val top = boxes(raf, 0, raf.length())
                    val f = top.firstOrNull { it.type == "ftyp" } ?: throw Fail("no ftyp")
                    readAt(raf, f.start, f.size.toInt())
                } finally { raf.close() }
            }
            val mvhd = child(v.raf, v.moov, "mvhd") ?: throw Fail("no movie header")
            val mvhdRaw = readAt(v.raf, mvhd.start, minOf(mvhd.size, 40L).toInt())
            val mvVer = mvhdRaw[mvhd.header].toInt()
            val movieScale = if (mvVer == 1) u32(mvhdRaw, mvhd.header + 20) else u32(mvhdRaw, mvhd.header + 12)
            val endUs = maxOf(v.endUs, a.endUs)
            // The movie starts where the earlier of the two tracks starts; the later one is held back by the
            // difference. Rebuilding both timelines from zero threw that difference away.
            val movieStartUs = minOf(v.startUs, a.startUs)
            // Two tracks, two numbers: the video keeps 1, the audio gets 2, and the movie says 3 is free next.
            val vTrak = rebuildTrak(v, 1, movieScale, v.startUs - movieStartUs)
            val aTrak = rebuildTrak(a, 2, movieScale, a.startUs - movieStartUs)
            val mvhdBytes = patchDuration(v.raf, mvhd, if (movieScale > 0) endUs * movieScale / 1_000_000L else 0L)
            patchNextTrackId(mvhdBytes, mvhd.header, mvVer, 3)
            val moovBody = mvhdBytes + vTrak + aTrak
            // ftyp | moov | mdat: the index in front of the media, which is what a player can open and seek without
            // walking to the end of a 238 MB file first. The stco entries are 4 bytes each whatever they hold, so the
            // moov is laid out once with placeholder offsets to learn its size, then again with the real ones.
            val moovSize = box("moov", moovBody).size.toLong()
            // The payload is laid out in the order a player reads it: the two tracks' samples interleaved by time, in
            // runs of about a second.
            //
            // Two shipped failures meet here. 1.6.55 wrote every video span and then every audio span, so a player that
            // follows both tracks in time order jumped between the two halves of a 250 MB file for every sample, and
            // the picture stuttered. 1.6.58 avoided that by handing the whole file to the platform muxer, which costs
            // 271 us per sample on his phone: 58,602 ms of a 135,548 ms download for 240 MB, 43% of the whole job
            // spent after the bytes were already on disk. Copying the runs in time order is two sequential reads and
            // one sequential write with no per-sample work at all.
            val pieces: List<Piece>
            val perSample: Boolean
            if (v.samples != null && a.samples != null) {
                v.sampleOffsets = LongArray(v.samples.size)
                a.sampleOffsets = LongArray(a.samples.size)
                pieces = interleave(windows(v, WINDOW_US), windows(a, WINDOW_US))
                perSample = true
            } else {
                // A plain sample table is not rebuilt here, so its chunks are mapped through the spans they live in.
                // Interleaving those would mean rewriting stsc/stsz as well; the older layout is correct, just less
                // friendly to a player, and every merged input this app sees (a DASH stream from yt-dlp) is
                // fragmented, which is the case above.
                val order = ArrayList<Long>()
                run {
                    val vTotal = v.spans.sumOf { it.bodySize }
                    val aTotal = a.spans.sumOf { it.bodySize }
                    var vi = 0; var ai = 0; var vDone = 0L; var aDone = 0L
                    while (vi < v.spans.size || ai < a.spans.size) {
                        val takeVideo = ai >= a.spans.size ||
                            (vi < v.spans.size && (aTotal <= 0L || vDone * aTotal <= aDone * vTotal))
                        if (takeVideo) { order.add(vi.toLong()); vDone += v.spans[vi].bodySize; vi++ }
                        else { order.add((1L shl 32) or ai.toLong()); aDone += a.spans[ai].bodySize; ai++ }
                    }
                }
                pieces = order.map { k ->
                    val i = (k and 0xffffffffL).toInt()
                    if (k ushr 32 == 0L) Piece(v, v.spans[i].bodyStart, v.spans[i].bodySize, 0, 0, 0L)
                    else Piece(a, a.spans[i].bodyStart, a.spans[i].bodySize, 0, 0, 0L)
                }
                perSample = false
            }
            val mdatStart = ftyp.size + moovSize
            var at = mdatStart + 8
            for (p in pieces) {
                if (perSample) {
                    val s = p.inp.samples!!
                    val offs = p.inp.sampleOffsets!!
                    var delta = 0L
                    for (k in p.firstSample until p.firstSample + p.count) {
                        offs[k] = at + delta
                        delta += s[k].size
                    }
                } else {
                    // A span piece: where it lands is where its media data starts in the output.
                    val idx = p.inp.spans.indexOfFirst { it.bodyStart == p.src }
                    if (idx < 0) throw Fail("a media span was lost")
                    p.inp.newStarts[idx] = at
                }
                at += p.len
            }
            val vTrak2 = rebuildTrak(v, 1, movieScale, v.startUs - movieStartUs)
            val aTrak2 = rebuildTrak(a, 2, movieScale, a.startUs - movieStartUs)
            val moov = box("moov", mvhdBytes + vTrak2 + aTrak2)
            if (moov.size.toLong() != moovSize) throw Fail("movie index changed size between passes")

            RandomAccessFile(out, "rw").use { o ->
                o.setLength(0)
                o.write(ftyp)
                o.write(moov)
                val mh = ByteArray(8)
                // The media data box holds exactly what is copied into it, which is the sum of the pieces: a
                // span's body can carry padding the samples do not cover.
                put32(mh, 0, 8L + pieces.sumOf { it.len })
                System.arraycopy("mdat".toByteArray(Charsets.ISO_8859_1), 0, mh, 4, 4)
                o.write(mh)
                for (p in pieces) copyRange(p.inp, p.src, p.len, o)
                o.fd.sync()
            }
            val result = Result(v.sampleCount, a.sampleCount, v.endUs, a.endUs, out.length(), v.startUs, a.startUs,
                v.startUs - movieStartUs + v.editEmptyUs, a.startUs - movieStartUs + a.editEmptyUs, v.editDesc, a.editDesc)
            // The output must be about the size of its parts: a table rewrite cannot shrink the media.
            val inBytes = video.length() + audio.length()
            // One percent, or 64 KB on a small file: the merge drops each input's edit lists and metadata, which is a
            // rounding error on a 400 MB download and most of a 20 KB one. Media itself is never dropped.
            if (result.bytes < inBytes - maxOf(inBytes / 100, 65536L)) throw Fail("output smaller than its parts")
            // The file is read back before it is handed over. Every count in the tables can be right while a player
            // still shows nothing, which is exactly what 1.6.52 shipped, so the check is on the structure a player
            // uses: two tracks with two different IDs, one picture and one sound, the sample counts that were written,
            // every chunk offset inside the media data, and a movie length that matches the tracks.
            verify(out, result, movieScale)
            return result
        } finally {
            try { v.raf.close() } catch (_: Throwable) {}
            try { a.raf.close() } catch (_: Throwable) {}
        }
    }

    /** mvhd's last field: the next free track ID, so a player adding a track does not reuse one that exists. */
    private fun patchNextTrackId(b: ByteArray, header: Int, ver: Int, id: Long) {
        val at = header + if (ver == 1) 108 else 96
        if (at + 4 <= b.size) put32(b, at, id)
    }

    /** Reads the merged file the way a player would and throws [Fail] on anything that would make it unplayable or
     *  mis-sized. Called before the file is handed back, so a bad merge is a fallback to the platform muxer instead of
     *  a download that opens to sound only. */
    fun verify(file: File, r: Result, movieScale: Long) {
        val raf = RandomAccessFile(file, "r")
        try {
            val top = boxes(raf, 0, raf.length())
            val moov = top.firstOrNull { it.type == "moov" } ?: throw Fail("no movie index in the merged file")
            val mdat = top.firstOrNull { it.type == "mdat" } ?: throw Fail("no media data in the merged file")
            if (moov.start > mdat.start) throw Fail("the movie index sits after the media")
            val kids = boxes(raf, moov.bodyStart, moov.end)
            val traks = kids.filter { it.type == "trak" }
            if (traks.size != 2) throw Fail("merged file has " + traks.size + " tracks")
            val ids = HashSet<Long>()
            var video = false
            var audio = false
            for (trak in traks) {
                val tkhd = child(raf, trak, "tkhd") ?: throw Fail("a track has no header")
                val tk = readAt(raf, tkhd.bodyStart, minOf(tkhd.bodySize, 40L).toInt())
                val ver = tk[0].toInt()
                val id = if (ver == 1) u32(tk, 20) else u32(tk, 12)
                if (!ids.add(id)) throw Fail("two tracks share track ID " + id)
                val hdlr = path(raf, trak, "mdia", "hdlr") ?: throw Fail("a track has no handler")
                when (String(readAt(raf, hdlr.bodyStart + 8, 4), Charsets.ISO_8859_1)) {
                    "vide" -> video = true
                    "soun" -> audio = true
                }
                val stbl = path(raf, trak, "mdia", "minf", "stbl") ?: throw Fail("a track has no sample table")
                val stsz = child(raf, stbl, "stsz") ?: throw Fail("a track has no sample sizes")
                val sz = readAt(raf, stsz.bodyStart, 12)
                val n = u32(sz, 8)
                val want = if (String(readAt(raf, hdlr.bodyStart + 8, 4), Charsets.ISO_8859_1) == "vide") r.vSamples else r.aSamples
                if (n != want) throw Fail("a track lists " + n + " samples, wrote " + want)
                val stco = child(raf, stbl, "stco") ?: child(raf, stbl, "co64") ?: throw Fail("a track has no chunk offsets")
                val co = readAt(raf, stco.bodyStart, stco.bodySize.toInt())
                val wide = stco.type == "co64"
                val cnt = u32(co, 4).toInt()
                for (i in 0 until cnt) {
                    val at2 = 8 + i * (if (wide) 8 else 4)
                    if (at2 + (if (wide) 8 else 4) > co.size) throw Fail("truncated chunk offsets")
                    val off = if (wide) u64(co, at2) else u32(co, at2)
                    if (off < mdat.bodyStart || off >= mdat.end) throw Fail("a chunk points outside the media data")
                }
                if (cnt.toLong() == n && cnt > 1) {
                    // One chunk per sample: those offsets are the sample offsets, and the layout writes the runs in
                    // time order, so they must climb. A merge that mixed the runs up still passes every count above.
                    var prev = -1L
                    for (i in 0 until cnt) {
                        val at2 = 8 + i * (if (wide) 8 else 4)
                        val off = if (wide) u64(co, at2) else u32(co, at2)
                        if (off <= prev) throw Fail("a track's samples are not in file order")
                        prev = off
                    }
                }
                // An edit list is where a file states the moment a track's presentation starts, and every count above
                // still adds up while a player shows a late picture or none at all. So the list is checked against the
                // starts this merge computed: at most two entries, an empty edit that holds the track back by exactly
                // the difference between this stream's start and the earlier one, then one edit that plays the media
                // from a media time inside the track.
                val isVideo = String(readAt(raf, hdlr.bodyStart + 8, 4), Charsets.ISO_8859_1) == "vide"
                val edts = child(raf, trak, "edts")
                if (edts != null) {
                    val elst = child(raf, edts, "elst") ?: throw Fail("a track has an edit box with no edit list")
                    val eb = readAt(raf, elst.bodyStart, minOf(elst.bodySize, 32L).toInt())
                    if (eb.size < 20 || eb[0].toInt() != 0) throw Fail("a track's edit list is not the one this merge writes")
                    val editCount = u32(eb, 4).toInt()
                    if (editCount != 1 && editCount != 2) throw Fail("a track's edit list has " + editCount + " entries")
                    var editAt = 8
                    var held = 0L
                    if (editCount == 2) {
                        if (eb.size < 32) throw Fail("a track's edit list is cut short")
                        held = u32(eb, editAt)
                        if (ByteBuffer.wrap(eb).getInt(editAt + 4).toLong() != -1L) throw Fail("a track's first edit is not an empty edit")
                        if (held <= 0L) throw Fail("a track is held back by nothing")
                        editAt += 12
                    }
                    val mt = ByteBuffer.wrap(eb).getInt(editAt + 4).toLong()
                    if (mt < 0L) throw Fail("a track carries an empty edit")
                    val wantHeld = if (movieScale > 0)
                        (if (isVideo) r.vHoldUs else r.aHoldUs) * movieScale / 1_000_000L else 0L
                    if (held != wantHeld) throw Fail("a track is held back by " + held + " ticks, not the " + wantHeld + " its start states")
                    val sttsBox = child(raf, stbl, "stts") ?: throw Fail("a track has no time table")
                    val sb = readAt(raf, sttsBox.bodyStart, sttsBox.bodySize.toInt())
                    var ticks = 0L
                    val entries = u32(sb, 4).toInt()
                    for (k in 0 until entries) {
                        if (8 + 8 * (k + 1) > sb.size) break
                        ticks += u32(sb, 8 + 8 * k) * u32(sb, 12 + 8 * k)
                    }
                    if (mt >= ticks) throw Fail("an edit starts past the end of its track")
                }
            }
            if (!video || !audio) throw Fail("merged file is missing a picture or a sound track")
            val mvhd = kids.firstOrNull { it.type == "mvhd" } ?: throw Fail("no movie header")
            val raw = readAt(raf, mvhd.start, minOf(mvhd.size, 40L).toInt())
            val ver = raw[mvhd.header].toInt()
            val scale = if (ver == 1) u32(raw, mvhd.header + 20) else u32(raw, mvhd.header + 12)
            val dur = if (ver == 1) u64(raw, mvhd.header + 24) else u32(raw, mvhd.header + 16)
            val endUs = maxOf(r.vEndUs, r.aEndUs)
            if (scale <= 0) throw Fail("movie timescale is zero")
            val want = endUs * scale / 1_000_000L
            // A tenth of a percent: the movie length is built from the tracks and must not disagree with them.
            if (kotlin.math.abs(dur - want) > maxOf(want / 1000L, 1L)) throw Fail("movie length " + dur + " is not " + want)
            if (movieScale > 0 && scale != movieScale) throw Fail("movie timescale changed")
        } finally {
            try { raf.close() } catch (_: Throwable) {}
        }
    }

    private fun copy(inp: Input, spans: List<Box>, out: RandomAccessFile) {
        val buf = ByteArray(BUF)
        for (s in spans) {
            inp.raf.seek(s.bodyStart)
            var left = s.bodySize
            while (left > 0) {
                val n = minOf(left, buf.size.toLong()).toInt()
                inp.raf.readFully(buf, 0, n)
                out.write(buf, 0, n)
                left -= n
            }
        }
    }

    /** Copies one run of one input's bytes to the current position of the output. */
    private fun copyRange(inp: Input, src: Long, len: Long, out: RandomAccessFile) {
        val buf = ByteArray(BUF)
        inp.raf.seek(src)
        var left = len
        while (left > 0) {
            val n = minOf(left, buf.size.toLong()).toInt()
            inp.raf.readFully(buf, 0, n)
            out.write(buf, 0, n)
            left -= n
        }
    }
}
