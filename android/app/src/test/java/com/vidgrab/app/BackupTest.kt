package com.vidgrab.app

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The backup file is the only copy of the user's lists outside the app, so both halves of it are pinned here: every
 * store goes in and comes back with its type, and a restored list finds its files again when the phone has given them
 * a new address. Pure JVM: preferences, the media index and the file system are not touched, so nothing here proves
 * what a phone does, only what the file and the rewriting rule do.
 */
class BackupTest {

    private val old = "content://media/external/downloads/11"
    private val other = "content://media/external/downloads/12"

    /** A backup of a phone that uses every store, with the shapes the app really stores. */
    private fun stores(): Map<String, Map<String, Any?>> {
        val m = LinkedHashMap<String, Map<String, Any?>>()
        m["vidgrab_settings"] = mapOf(
            "theme" to "glass",
            "last_q" to 2,
            "fast_conns" to 12,
            "frag_n" to 8,
            "fast_dl" to true,
            "dl_tree" to "content://com.android.externalstorage.documents/tree/primary%3ADownload",
            "fav_uris" to setOf(old),
            "my_order_audio" to "$old\n$other",
            "playlists_json" to """[{"n":"Drive","i":["$old"],"a":{"$old":1700000000000}}]""",
            "lock_hash" to "deadbeef",
            "lock_salt" to "cafe",
        )
        m["wagha_tasbih"] = mapOf("count" to 33, "idx" to 2)
        m["dhikr_reminders"] = mapOf("on" to true, "minutes" to 15, "content" to "both", "next_at" to 1700000000000L)
        m["wagha_prayer"] = mapOf("name" to "Giza", "lat" to 30.0444f, "auto" to true)
        return m
    }

    @Test
    fun everyStoreGoesInAndComesBack() {
        val encoded = Backup.encode(stores(), emptyList())
        val back = Backup.decode(encoded.json) ?: throw AssertionError("decode returned null")
        val s = back.stores["vidgrab_settings"]!!

        assertEquals("glass", s["theme"])
        assertEquals(2, s["last_q"])
        assertEquals(12, s["fast_conns"])
        assertEquals(true, s["fast_dl"])
        assertEquals(setOf(old), s["fav_uris"])
        assertEquals("$old\n$other", s["my_order_audio"])

        // The stores that used to be left out: the reminder, the tasbih count and the widgets.
        assertEquals(33, back.stores["wagha_tasbih"]!!["count"])
        assertEquals(true, back.stores["dhikr_reminders"]!!["on"])
        assertEquals(15, back.stores["dhikr_reminders"]!!["minutes"])
        assertEquals(1700000000000L, back.stores["dhikr_reminders"]!!["next_at"])
        assertEquals("Giza", back.stores["wagha_prayer"]!!["name"])
        assertEquals(30.0444f, back.stores["wagha_prayer"]!!["lat"])

        // The app lock never leaves the phone.
        assertFalse(s.containsKey("lock_hash"))
        assertFalse(s.containsKey("lock_salt"))

        // 9 settings keys that are kept (11 minus the two lock keys), 2 tasbih, 4 reminder, 3 prayer.
        assertEquals(18, encoded.count)
    }

    @Test
    fun onlyTheAddressKeysAreRead() {
        // dl_tree is an address too, but it is a folder permission rather than a file, and it is not in the index.
        assertEquals(setOf(old, other), Backup.collectUris(stores()).toSet())
    }

    @Test
    fun aRestoredListFindsItsFilesAgain() {
        val now = "content://com.android.externalstorage.documents/tree/primary%3ADownload/document/primary%3ADownload%2FVidGrab%2Fsong.mp3"
        val files = listOf(Backup.FileRef(old, "song.mp3", 4_000_000L))

        // The old address no longer opens; the file is on the phone under a new one, same name and size.
        val map = Backup.replacements(files, { false }, { n, size -> if (n == "song.mp3" && size == 4_000_000L) now else null })
        assertEquals(mapOf(old to now), map)

        val s = Backup.rewriteUris(stores(), map)["vidgrab_settings"]!!
        assertEquals(setOf(now), s["fav_uris"])
        assertEquals("$now\n$other", s["my_order_audio"])

        // A playlist carries its addresses twice: the list and the moment each file was added. Both have to move, or
        // the playlist loses its order.
        val pl = JSONArray(s["playlists_json"] as String)
        assertEquals(now, pl.getJSONObject(0).getJSONArray("i").getString(0))
        assertTrue(pl.getJSONObject(0).getJSONObject("a").has(now))
        assertFalse(pl.getJSONObject(0).getJSONObject("a").has(old))

        // Nothing else moved.
        assertEquals("glass", s["theme"])
        assertEquals(2, s["last_q"])
    }

    @Test
    fun anAddressThatStillOpensIsLeftAlone() {
        val files = listOf(Backup.FileRef(old, "song.mp3", 10L))
        val map = Backup.replacements(files, { true }, { _, _ -> other })
        assertTrue(map.isEmpty())
        assertEquals(stores(), Backup.rewriteUris(stores(), map))
    }

    @Test
    fun aFileThatIsNotThereKeepsItsAddress() {
        val files = listOf(Backup.FileRef(old, "gone.mp3", 10L))
        assertTrue(Backup.replacements(files, { false }, { _, _ -> null }).isEmpty())
    }

    @Test
    fun anOlderBackupStillRestores() {
        // Format 1: three stores, no file index, and the lock still skipped.
        val v1 = """{"app":"WAGHA","format":1,"stores":{"vidgrab_settings":""" +
            """{"theme":{"t":"s","v":"dark"},"lock_hash":{"t":"s","v":"x"}}}}"""
        val d = Backup.decode(v1) ?: throw AssertionError("decode returned null")
        assertEquals("dark", d.stores["vidgrab_settings"]!!["theme"])
        assertFalse(d.stores["vidgrab_settings"]!!.containsKey("lock_hash"))
        assertTrue(d.files.isEmpty())
    }

    @Test
    fun somethingElseIsNotABackup() {
        assertNull(Backup.decode("""{"hello":1}"""))
        assertNull(Backup.decode("not json at all"))
    }

    /** The automatic copy is written once a day and not more, so it never costs anything on every launch. */
    @Test
    fun theAutomaticBackupIsDueOnceADay() {
        val now = 1_000_000_000_000L
        assertTrue("never written means due", Backup.autoDue(0L, now))
        assertFalse("written an hour ago is not due", Backup.autoDue(now - 60 * 60 * 1000L, now))
        assertFalse("written 23 hours ago is not due", Backup.autoDue(now - 23 * 60 * 60 * 1000L, now))
        assertTrue("written 25 hours ago is due", Backup.autoDue(now - 25 * 60 * 60 * 1000L, now))
    }

    /** The saved words travel with the backup: they are files, not preferences, and a reinstall used to take them. */
    @Test
    fun savedWordsTravelWithTheBackup() {
        val words = mapOf("Song One" to "[0:12] first line\nsecond line", "أغنية" to "كلمات")
        val enc = Backup.encode(stores(), emptyList(), words)
        val back = Backup.decode(enc.json)
        assertEquals("both sets of words come back", 2, back!!.lyrics.size)
        assertEquals("the text is exact", words["Song One"], back.lyrics["Song One"])
        assertEquals("a non-latin name survives", "كلمات", back.lyrics["أغنية"])
    }

    /** A backup written before the words were included must still restore everything it did carry. */
    @Test
    fun anOlderBackupWithoutWordsStillRestores() {
        val enc = Backup.encode(stores(), emptyList())
        val back = Backup.decode(enc.json)
        assertTrue("no words is not a failure", back!!.lyrics.isEmpty())
        assertTrue("the stores are still there", back.stores.isNotEmpty())
    }
}
