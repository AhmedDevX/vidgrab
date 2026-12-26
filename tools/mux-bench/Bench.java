import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/**
 * Where the merge's time goes, measured on Android itself.
 *
 * Three passes over the same pair of files:
 *   read  - the extractor only, both tracks in presentation order. This is the cost of reading.
 *   feed  - exactly what FastDl.passMerged does today: read one sample into a 4 MB direct buffer and hand it
 *           straight to MediaMuxer.writeSampleData, alternating tracks by timestamp.
 *   ring  - the same samples, but the reader copies each one into a 32 MB ring buffer and a separate thread
 *           drains it into the muxer, so the reader never waits for the muxer's own buffers.
 *
 * It prints samples/s and MB/s for each pass, and the size of the two outputs, so a change in the writing can be
 * told apart from a change in the bytes. Run on an emulator by tools/mux-bench.sh; the numbers are the emulator's,
 * which is why they are compared with each other and not with a phone's.
 */
public final class Bench {

    private static final int BUF = 4 << 20;

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.out.println("usage: Bench <video.mp4> <audio.m4a> <outPrefix>");
            return;
        }
        String v = args[0], a = args[1], out = args[2];
        pass("read", v, a, null, 0);
        pass("feed", v, a, out + "-feed.mp4", 0);
        pass("ring", v, a, out + "-ring.mp4", 32 << 20);
        System.out.println("sizes feed=" + new java.io.File(out + "-feed.mp4").length()
                + " ring=" + new java.io.File(out + "-ring.mp4").length());
    }

    private static void pass(String name, String vf, String af, String out, int ringBytes) throws Exception {
        MediaExtractor ve = new MediaExtractor();
        MediaExtractor ae = new MediaExtractor();
        ve.setDataSource(vf);
        ae.setDataSource(af);
        int vt = track(ve, "video/");
        int at = track(ae, "audio/");
        if (vt < 0 || at < 0) { System.out.println(name + ": missing a track"); return; }

        MediaMuxer muxer = null;
        int vo = -1, ao = -1;
        if (out != null) {
            new java.io.File(out).delete();
            muxer = new MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            vo = muxer.addTrack(ve.getTrackFormat(vt));
            ao = muxer.addTrack(ae.getTrackFormat(at));
            muxer.start();
        }
        ve.selectTrack(vt);
        ae.selectTrack(at);

        Ring ring = ringBytes > 0 ? new Ring(ringBytes, muxer, vo, ao) : null;
        ByteBuffer buf = ByteBuffer.allocateDirect(BUF);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

        long samples = 0, bytes = 0;
        long t0 = System.nanoTime();
        boolean vDone = false, aDone = false;
        while (!vDone || !aDone) {
            boolean video = aDone || (!vDone && ve.getSampleTime() <= ae.getSampleTime());
            MediaExtractor ex = video ? ve : ae;
            int n;
            if (ring != null) {
                long slot = ring.reserve(0);           // room for the sample we are about to read
                n = ex.readSampleData(ring.buffer, (int) slot);
                if (n < 0) { ring.cancel(slot); if (video) vDone = true; else aDone = true; continue; }
                ring.commit(slot, n, ex.getSampleTime(), ex.getSampleFlags(), video ? 0 : 1);
            } else {
                n = ex.readSampleData(buf, 0);
                if (n < 0) { if (video) vDone = true; else aDone = true; continue; }
                if (muxer != null) {
                    info.offset = 0;
                    info.size = n;
                    info.presentationTimeUs = ex.getSampleTime();
                    info.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    muxer.writeSampleData(video ? vo : ao, buf, info);
                }
            }
            samples++;
            bytes += n;
            ex.advance();
        }
        if (ring != null) ring.finish();
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        if (muxer != null) { muxer.stop(); muxer.release(); }
        ve.release();
        ae.release();
        System.out.printf("%s: samples=%d bytes=%d ms=%d samples/s=%.0f MB/s=%.2f%n",
                name, samples, bytes, Math.max(ms, 1), samples * 1000.0 / Math.max(ms, 1),
                bytes / 1e6 / (Math.max(ms, 1) / 1000.0));
    }

    private static int track(MediaExtractor ex, String prefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (m != null && m.startsWith(prefix)) return i;
        }
        return -1;
    }

    /** A byte ring the reader fills and a writer thread drains into the muxer, so writeSampleData's own buffer
     *  waits never reach the reader. */
    private static final class Ring {
        final ByteBuffer buffer;
        final int cap;
        private final MediaMuxer muxer;
        private final int vo, ao;
        private final ArrayDeque<long[]> queue = new ArrayDeque<>();
        private long pending;           // bytes reserved but not yet written
        private int tail;
        private volatile boolean done;
        private final Thread writer;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private volatile Throwable failure;

        Ring(int cap, MediaMuxer muxer, int vo, int ao) {
            this.cap = cap;
            this.buffer = ByteBuffer.allocateDirect(cap);
            this.muxer = muxer;
            this.vo = vo;
            this.ao = ao;
            // No lambda: this is compiled against android.jar, which has no LambdaMetafactory on its bootclasspath.
            writer = new Thread(new Runnable() {
                @Override public void run() { drain(); }
            }, "mux-writer");
            writer.start();
        }

        synchronized long reserve(int size) {
            int need = Math.max(size, BUF);
            while (tail + need > cap) {
                if (pending == 0) { tail = 0; break; }
                try { wait(200); } catch (InterruptedException ignored) { }
            }
            return tail;
        }

        synchronized void cancel(long slot) { }

        synchronized void commit(long slot, int size, long pts, int flags, int which) {
            tail += size;
            pending += size;
            queue.add(new long[]{which, slot, size, pts, flags});
            notifyAll();
        }

        void finish() throws Exception {
            synchronized (this) { done = true; notifyAll(); }
            writer.join();
            if (failure != null) throw new RuntimeException(failure);
        }

        private void drain() {
            try {
                while (true) {
                    long[] e;
                    synchronized (this) {
                        while (queue.isEmpty()) {
                            if (done) return;
                            try { wait(200); } catch (InterruptedException ignored) { }
                        }
                        e = queue.poll();
                    }
                    info.offset = (int) e[1];
                    info.size = (int) e[2];
                    info.presentationTimeUs = e[3];
                    info.flags = (e[4] & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    muxer.writeSampleData(e[0] == 0 ? vo : ao, buffer, info);
                    synchronized (this) { pending -= e[2]; notifyAll(); }
                }
            } catch (Throwable t) {
                failure = t;
                synchronized (this) { done = true; notifyAll(); }
            }
        }
    }
}
