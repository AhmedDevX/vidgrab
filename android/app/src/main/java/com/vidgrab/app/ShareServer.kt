package com.vidgrab.app

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import fi.iki.elonen.NanoHTTPD
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLEncoder
import java.security.SecureRandom
import android.util.Base64

private val random = SecureRandom()

fun randomToken(bytes: Int): String {
    val buf = ByteArray(bytes)
    random.nextBytes(buf)
    return Base64.encodeToString(buf, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}

/** Every IPv4 address of this phone as (interface, address), best first: Wi-Fi and hotspot interfaces, then Ethernet,
 *  then the rest; mobile-data, VPN and Wi-Fi Direct interfaces last. Private (192.168 / 10 / 172.16) addresses come first. */
fun lanAddresses(): List<Pair<String, String>> = try {
    val found = ArrayList<Triple<Int, String, String>>()
    for (ni in NetworkInterface.getNetworkInterfaces().toList()) {
        if (!ni.isUp || ni.isLoopback) continue
        val n = ni.name.lowercase()
        val rank = when {
            n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") -> 0
            n.startsWith("eth") -> 1
            n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") || n.startsWith("ppp") ||
                n.startsWith("dummy") || n.startsWith("p2p") || n.startsWith("v4-") -> 9
            else -> 5
        }
        for (a in ni.inetAddresses.toList()) {
            if (a is Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress) {
                found.add(Triple(rank + if (a.isSiteLocalAddress) 0 else 3, ni.name, a.hostAddress ?: continue))
            }
        }
    }
    found.sortedBy { it.first }.map { it.second to it.third }
} catch (e: Exception) {
    emptyList()
}

fun lanIp(): String = lanAddresses().firstOrNull()?.second ?: "127.0.0.1"

/** The addresses a QR code offers to the sender: every Wi-Fi/hotspot/Ethernet one (the sender tries them in turn). */
fun lanHosts(): List<String> {
    val all = lanAddresses()
    val good = all.filter { val n = it.first.lowercase(); !(n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("dummy") || n.startsWith("p2p") || n.startsWith("v4-")) }
    return (good.ifEmpty { all }).map { it.second }.distinct()
}

data class SharedEntry(val id: String, val name: String, val size: Long, val uri: Uri)

fun entryFor(resolver: ContentResolver, uri: Uri): SharedEntry {
    var name = "file"
    var size = -1L
    resolver.query(uri, null, null, null, null)?.use { c ->
        val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
        if (c.moveToFirst()) {
            if (nameIdx >= 0) c.getString(nameIdx)?.let { name = it }
            if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
        }
    }
    return SharedEntry(randomToken(8), name, size, uri)
}

/**
 * Scoped first-version share server.
 *
 * Serves only the explicitly selected files, each behind a random file id,
 * all under an unpredictable session token. Request paths are never used as
 * filesystem paths, so traversal is not possible. Expires automatically.
 * Traffic is plain HTTP on the local network: not encrypted.
 */
class ShareServer(
    port: Int,
    private val resolver: ContentResolver,
    entries: List<SharedEntry>,
    private val token: String,
    private val expiresAtMillis: Long,
) : NanoHTTPD(port) {

    private val byId = entries.associateBy { it.id }

    override fun serve(session: IHTTPSession): Response {
        // Same rule as the receiver: the LAN, the hotspot, or the phone itself, and nothing from the internet.
        if (!LanPeers.isLan(session.remoteIpAddress)) return notFound()
        if (System.currentTimeMillis() >= expiresAtMillis) return notFound()
        val parts = session.uri.trimStart('/').split('/')
        if (parts.isEmpty() || parts[0] != token) return notFound()
        return when {
            parts.size == 1 || (parts.size == 2 && parts[1].isEmpty()) -> listing()
            parts.size == 3 -> byId[parts[1]]?.let { serveFile(it, session.headers["range"]) } ?: notFound()
            else -> notFound()
        }
    }

    private fun notFound(): Response =
        newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain; charset=utf-8", "Not found")

    private fun esc(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** One URL path segment: percent-encode everything that could break the link
     *  (# ? spaces / non-ASCII). URLEncoder is form encoding, so + becomes %20. */
    private fun segment(name: String): String =
        URLEncoder.encode(name, "UTF-8").replace("+", "%20")

    private fun listing(): Response {
        val rows = byId.values.joinToString("") { e ->
            val mb = if (e.size >= 0) " (${e.size / (1024 * 1024)} MB)" else ""
            "<li><a href=\"$token/${e.id}/${segment(e.name)}\">${esc(e.name)}</a>$mb</li>"
        }
        val page = "<!doctype html><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width\">" +
            "<title>WAGHA Share</title><h2>WAGHA shared files</h2><ul>$rows</ul>" +
            "<p>This page expires when sharing stops.</p>"
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page)
    }

    /** Name/size as they are now, not as they were when sharing started: the file may
     *  have been renamed or replaced since. Falls back to the listed values. */
    private fun fresh(entry: SharedEntry): SharedEntry = try {
        var name = entry.name
        var size = entry.size
        resolver.query(entry.uri, null, null, null, null)?.use { c ->
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst()) {
                if (nameIdx >= 0) c.getString(nameIdx)?.let { name = it }
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
            }
        }
        entry.copy(name = name, size = size)
    } catch (_: Exception) { entry }

    /** "bytes=start-end", "bytes=start-" or "bytes=-suffix" against [size];
     *  null when absent/unparseable/unsatisfiable (the caller then serves the whole
     *  file, which HTTP allows). Only the first range is honoured. */
    private fun parseRange(header: String?, size: Long): LongRange? {
        if (header == null || size <= 0) return null
        val spec = header.trim().lowercase().removePrefix("bytes=").substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startText = spec.substring(0, dash).trim()
        val endText = spec.substring(dash + 1).trim()
        return if (startText.isEmpty()) {
            val suffix = endText.toLongOrNull() ?: return null
            if (suffix <= 0) null else maxOf(0L, size - suffix) until size
        } else {
            val start = startText.toLongOrNull() ?: return null
            if (start < 0 || start >= size) return null
            val end = if (endText.isEmpty()) size - 1 else minOf(endText.toLongOrNull() ?: return null, size - 1)
            if (end < start) null else start..end
        }
    }

    private fun serveFile(listed: SharedEntry, rangeHeader: String?): Response {
        val entry = fresh(listed)
        val stream = resolver.openInputStream(entry.uri) ?: return notFound()
        val encoded = segment(entry.name)
        val range = parseRange(rangeHeader, entry.size)
        val response = when {
            range != null -> {
                // Skip to the range start; if the stream cannot get there, serve whole.
                var toSkip = range.first
                while (toSkip > 0) {
                    val skipped = stream.skip(toSkip)
                    if (skipped <= 0) break
                    toSkip -= skipped
                }
                if (toSkip > 0) {
                    try { stream.close() } catch (_: Exception) {}
                    val again = resolver.openInputStream(entry.uri) ?: return notFound()
                    newFixedLengthResponse(Response.Status.OK, "application/octet-stream", again, entry.size)
                } else {
                    val len = range.last - range.first + 1
                    newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, "application/octet-stream", stream, len).apply {
                        addHeader("Content-Range", "bytes ${range.first}-${range.last}/${entry.size}")
                    }
                }
            }
            entry.size >= 0 ->
                newFixedLengthResponse(Response.Status.OK, "application/octet-stream", stream, entry.size)
            else ->
                newChunkedResponse(Response.Status.OK, "application/octet-stream", stream)
        }
        response.addHeader("Accept-Ranges", "bytes")
        response.addHeader("Content-Disposition", "attachment; filename*=UTF-8''$encoded")
        return response
    }
}
