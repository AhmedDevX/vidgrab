package com.vidgrab.app

/**
 * Who may talk to the two local servers.
 *
 * Both the transfer receiver and the share server listen on every interface, which is what lets the phone be reached
 * at whatever address the network gives it. That also means they are reachable from anything the phone can be reached
 * from, so each request is checked against this: the same Wi-Fi, a hotspot, or the phone itself. Anything else is
 * refused before a route runs, because a phone on mobile data can be addressed from the internet and a file server
 * has no business answering there.
 */
object LanPeers {

    /** True for loopback, link-local and the private ranges an IPv4 LAN or a phone hotspot hands out. */
    fun isLan(ip: String?): Boolean {
        val raw = ip?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return false
        if (raw.isEmpty()) return false
        // An IPv4-mapped IPv6 peer (::ffff:192.168.1.5) is the same peer as its IPv4 form.
        val v4 = if (raw.startsWith("::ffff:", true)) raw.substring(7) else raw
        if (v4.contains(':')) return isLanV6(v4)
        return isLanV4(v4)
    }

    private fun isLanV4(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val o = IntArray(4)
        for (i in 0 until 4) {
            val v = parts[i].toIntOrNull() ?: return false
            if (v < 0 || v > 255) return false
            o[i] = v
        }
        return when {
            o[0] == 127 -> true                                  // loopback
            o[0] == 10 -> true                                   // 10/8
            o[0] == 172 && o[1] in 16..31 -> true                // 172.16/12
            o[0] == 192 && o[1] == 168 -> true                   // 192.168/16
            o[0] == 169 && o[1] == 254 -> true                   // link-local, a phone hotspot without DHCP
            else -> false                                        // public, and 100.64/10 carrier NAT: not the LAN
        }
    }

    private fun isLanV6(ip: String): Boolean {
        val lower = ip.lowercase()
        if (lower == "::1") return true                          // loopback
        if (lower.startsWith("fe8") || lower.startsWith("fe9") ||
            lower.startsWith("fea") || lower.startsWith("feb")) return true   // fe80::/10 link-local
        if (lower.startsWith("fc") || lower.startsWith("fd")) return true     // fc00::/7 unique local
        return false
    }
}
