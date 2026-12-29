package com.vidgrab.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The TikTok read is the whole speed fix, so its parser is pinned here against the shape the real page serves.
 *
 * The fixture is the video in his 1.6.58 log (id 7724471117825510657): three qualities, the H.265 720p one being
 * 1,003,929 bytes, which is the byte count that log reports. yt-dlp picked `bytevc1_720p_143331-1` for it, and
 * 143331 is the Bitrate of that same entry. If this shape ever changes, these tests fail before a phone does.
 */
class TikTokTest {

    private fun page(vararg bitrates: String, desc: String = "#حياتي #محمد_نور ", duration: Long = 56,
                     width: Int = 576, height: Int = 1024, id: String = "7724471117825510657",
                     playAddr: String = ""): String {
        val arr = bitrates.joinToString(",")
        val scope = JSONObject()
            .put("webapp.video-detail", JSONObject()
                .put("itemInfo", JSONObject()
                    .put("itemStruct", JSONObject()
                        .put("id", id)
                        .put("desc", desc)
                        .put("author", JSONObject().put("nickname", "8.inui").put("uniqueId", "inui"))
                        .put("video", JSONObject()
                            .put("duration", duration)
                            .put("width", width)
                            .put("height", height)
                            .put("cover", "https://p16-common-sign.tiktokcdn-us.com/cover.jpg")
                            .put("playAddr", playAddr)
                            .put("bitrateInfo", org.json.JSONArray("[$arr]"))))))
        val data = JSONObject().put("__DEFAULT_SCOPE__", scope)
        return "<html><head><script id=\"__UNIVERSAL_DATA_FOR_REHYDRATION__\" type=\"application/json\">" +
            data.toString() + "</script></head><body></body></html>"
    }

    private fun bitrate(codec: String, w: Int, h: Int, size: Long, kbps: Long, url: String) = JSONObject()
        .put("CodecType", codec)
        .put("Bitrate", kbps)
        .put("PlayAddr", JSONObject()
            .put("Width", w)
            .put("Height", h)
            .put("DataSize", size.toString())
            .put("UrlList", org.json.JSONArray().put(url)))
        .toString()

    /** The three entries the real page listed for that video, in the order it listed them. */
    private fun hisVideo() = page(
        bitrate("h264", 576, 1024, 1_614_361L, 230_483L, "https://v16-webapp-prime.us.tiktok.com/h264-576.mp4"),
        bitrate("h265_hvc1", 720, 1280, 1_003_929L, 143_331L, "https://v16-webapp-prime.us.tiktok.com/h265-720.mp4"),
        bitrate("h265_hvc1", 576, 1024, 838_193L, 119_669L, "https://v16-webapp-prime.us.tiktok.com/h265-576.mp4"),
    )

    private fun read(html: String) = TikTok.parse(html, "https://www.tiktok.com/@_/video/7724471117825510657", "ttwid=x", 0L)

    /** The read, with the failure named: a bare !! would only say "null". */
    private fun readOk(html: String): TikTok.Info {
        val info = read(html)
        assertNotNull("the page did not parse", info)
        return info!!
    }

    @Test
    fun readsEveryQualityFromThePage() {
        val info = readOk(hisVideo())
        assertEquals("7724471117825510657", info.id)
        assertEquals("#حياتي #محمد_نور", info.title)
        assertEquals("8.inui", info.uploader)
        assertEquals(56L, info.seconds)
        assertEquals(3, info.streams.size)
        assertEquals(720, info.topHeight)
        // Portrait: the short side names the quality, and the list is tallest first.
        assertEquals(listOf(720, 576, 576), info.streams.map { it.height })
        assertEquals(1_003_929L, info.streams.first().size)
        assertEquals("H.265", info.streams.first().codec)
    }

    @Test
    fun theChosenQualityIsTheOneHisLogDownloaded() {
        val info = readOk(hisVideo())
        // 720p asked: the 720p stream, which is the byte count and bitrate his log shows for bytevc1_720p_143331-1.
        val at720 = TikTok.pick(info, 720)
        assertNotNull("no 720p stream was picked", at720)
        at720!!
        assertEquals(720, at720.height)
        assertEquals(1_003_929L, at720.size)
        assertEquals(143_331, at720.bitrateKbps)
        // Best quality, and any cap above the top, is the same stream: a cap is a ceiling, not a promise.
        assertEquals(at720.url, TikTok.pick(info, null)!!.url)
        assertEquals(at720.url, TikTok.pick(info, 1080)!!.url)
    }

    @Test
    fun aCapBelowEveryQualityTakesTheSmallestRatherThanNothing() {
        val info = readOk(hisVideo())
        val low = TikTok.pick(info, 360)
        assertNotNull("no stream was picked under a 360 cap", low)
        low!!
        assertEquals(576, low.height)
    }

    @Test
    fun h264WinsAtTheSameHeight() {
        val info = readOk(hisVideo())
        val at576 = TikTok.pick(info, 576)
        assertNotNull("no stream was picked at 576", at576)
        at576!!
        assertEquals(576, at576.height)
        assertEquals("H.264", at576.codec)
    }

    @Test
    fun aQualityRowSaysTheWholeFileBecauseTheStreamCarriesItsOwnSound() {
        val fmts = TikTok.fmts(readOk(hisVideo()))
        assertEquals(3, fmts.size)
        for (f in fmts) {
            assertTrue("a TikTok stream is picture and sound in one file", f.hasVideo && f.hasAudio)
            assertTrue("its size is the file's own", f.size > 0)
        }
        // The size the sheet shows for 720p is the size that will be written.
        val pick = SizeEstimate.pickFor(fmts, QUALITIES[2].format, false, "mp3", 56)
        assertNotNull("no pick for the 720p row", pick)
        pick!!
        assertEquals(1_003_929L, pick.bytes)
        assertNull("nothing to join: the sound is inside the stream", pick.audio)
    }

    @Test
    fun aPageWithOnlyTheStandardCopyStillReads() {
        val html = page(desc = "no qualities", playAddr = "https://v16.tiktok.com/play.mp4")
        val info = readOk(html)
        assertEquals(1, info.streams.size)
        assertEquals(576, info.streams.first().height)
        assertEquals("https://v16.tiktok.com/play.mp4", info.streams.first().url)
    }

    @Test
    fun theOlderScriptNameIsUnderstoodToo() {
        // Some answers carry SIGI_STATE with an ItemModule keyed by the video id instead of the default scope.
        val item = JSONObject()
            .put("desc", "older shape")
            .put("video", JSONObject()
                .put("duration", 12)
                .put("width", 720)
                .put("height", 1280)
                .put("bitrateInfo", org.json.JSONArray()
                    .put(JSONObject(bitrate("h264", 720, 1280, 500_000L, 200_000L, "https://v.tiktok.com/a.mp4")))))
        val html = "<script id=\"SIGI_STATE\" type=\"application/json\">" +
            JSONObject().put("ItemModule", JSONObject().put("7724471117825510657", item)).toString() + "</script>"
        val info = readOk(html)
        assertEquals("older shape", info.title)
        assertEquals(720, info.streams.first().height)
    }

    @Test
    fun aPageWithoutVideoDataReadsAsNothing() {
        assertNull(read("<html><body>This video is unavailable</body></html>"))
        assertNull(read(""))
    }

    @Test
    fun theLinkIsRecognised() {
        assertTrue(TikTok.isTikTok("https://www.tiktok.com/@someone/video/7724471117825510657"))
        assertTrue(TikTok.isTikTok("https://vt.tiktok.com/ZSabcDEF/"))
        assertFalse(TikTok.isTikTok("https://www.youtube.com/watch?v=abc"))
        assertFalse(TikTok.isTikTok("https://not-tiktok.com/x"))
        assertEquals("7724471117825510657", TikTok.videoId("https://www.tiktok.com/@x/video/7724471117825510657?is_from_webapp=1"))
        assertNull(TikTok.videoId("https://vt.tiktok.com/ZSabcDEF/"))
    }
}
