package com.vidgrab.app

import java.net.URLDecoder
import java.net.URLEncoder

/** The text inside the pairing QR code of a RECEIVING device: its addresses, port, full certificate fingerprint, name and
 *  device id, so the sender can connect without any discovery. The sender checks that the certificate it meets over TLS
 *  has exactly this fingerprint; a wrong address or a different device therefore cannot be trusted by mistake. */
object QrLink {
    class Link(val hosts: List<String>, val port: Int, val fingerprint: String, val name: String, val deviceId: String)

    private val IPV4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
    private val FP = Regex("^[0-9a-fA-F]{64}$")

    fun build(hosts: List<String>, port: Int, fingerprint: String, name: String, deviceId: String): String =
        "vidgrab://connect?h=" + hosts.joinToString(",") + "&p=" + port + "&fp=" + fingerprint +
            "&n=" + URLEncoder.encode(name, "UTF-8") + "&id=" + URLEncoder.encode(deviceId, "UTF-8")

    fun parse(text: String): Link? {
        val t = text.trim()
        val prefix = "vidgrab://connect?"
        if (!t.startsWith(prefix)) return null
        val q = HashMap<String, String>()
        for (part in t.substring(prefix.length).split('&')) {
            val i = part.indexOf('=')
            if (i <= 0) continue
            q[part.substring(0, i)] = try { URLDecoder.decode(part.substring(i + 1), "UTF-8") } catch (_: Exception) { part.substring(i + 1) }
        }
        val hosts = (q["h"] ?: "").split(',').map { it.trim() }.filter { h ->
            val m = IPV4.matchEntire(h) ?: return@filter false
            m.groupValues.drop(1).all { it.toInt() in 0..255 }
        }
        val port = q["p"]?.toIntOrNull() ?: return null
        val fp = q["fp"] ?: return null
        if (hosts.isEmpty() || port !in 1..65535 || !FP.matches(fp)) return null
        val name = (q["n"] ?: "").ifBlank { "device" }.take(60)
        val id = (q["id"] ?: "").take(80).ifBlank { "qr-" + fp.take(16).lowercase() }
        return Link(hosts, port, fp.lowercase(), name, id)
    }
}
