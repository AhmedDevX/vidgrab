package com.vidgrab.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import android.util.Base64

/**
 * The text two phones exchange to find each other, with no server in between.
 *
 * A session description and its candidates are a few kilobytes of text. Compressed and base64ed they become one string
 * that fits a QR code and can be pasted through any chat app. This is what replaces a signalling service: nothing to sign
 * up for, nothing to pay for, and nothing that can see who is talking to whom. The cost is that a person has to move two
 * strings by hand, which is why the whole exchange has to be one line and one tap to copy.
 *
 * The format is versioned: an older app reading a newer string says so instead of failing somewhere deep in the
 * connection setup.
 */
object Signal {
    /** Bumped only when the shape changes in a way an older app cannot read. */
    const val VERSION = 1

    private const val PREFIX = "WAGHA1:"

    /** A session description plus the candidates gathered so far. */
    data class Blob(val type: String, val sdp: String, val candidates: List<String>)

    class Bad(message: String) : Exception(message)

    fun encode(blob: Blob): String {
        val root = JSONObject()
        root.put("v", VERSION)
        root.put("t", blob.type)
        root.put("s", blob.sdp)
        val arr = JSONArray()
        for (c in blob.candidates) arr.put(c)
        root.put("c", arr)

        val raw = root.toString().toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw) }
        return PREFIX + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
    }

    fun decode(text: String): Blob {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw Bad("Nothing was pasted.")
        if (!trimmed.startsWith(PREFIX)) {
            throw Bad("That is not a WAGHA code. It starts with " + PREFIX)
        }
        val body = trimmed.substring(PREFIX.length)
        val packed = try {
            Base64.decode(body, Base64.NO_WRAP or Base64.URL_SAFE)
        } catch (e: Exception) {
            throw Bad("The code is damaged: it is not valid text.")
        }
        val json = try {
            GZIPInputStream(ByteArrayInputStream(packed)).use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (e: Exception) {
            throw Bad("The code is damaged: it cannot be unpacked.")
        }
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw Bad("The code is damaged: its contents are not readable.")
        }
        val v = root.optInt("v", 0)
        if (v <= 0) throw Bad("The code has no version in it.")
        if (v > VERSION) throw Bad("This code comes from a newer WAGHA. Update the app and try again.")
        val type = root.optString("t")
        if (type != "offer" && type != "answer") throw Bad("The code is neither an offer nor an answer.")
        val sdp = root.optString("s")
        if (sdp.isBlank()) throw Bad("The code has no session description in it.")
        val candidates = ArrayList<String>()
        root.optJSONArray("c")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optString(i)
                if (c.isNotBlank()) candidates.add(c)
            }
        }
        return Blob(type, sdp, candidates)
    }

    /** What the code is, in one short line for the screen that shows it. */
    fun describe(blob: Blob): String {
        val kind = if (blob.type == "offer") "an offer" else "an answer"
        return "This is $kind with ${blob.candidates.size} network " +
            (if (blob.candidates.size == 1) "address" else "addresses") + "."
    }
}
