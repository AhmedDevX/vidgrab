package com.vidgrab.app

import android.content.Context

/**
 * Where a transfer over the internet gets its STUN and TURN servers.
 *
 * Nothing about the relay is baked into the app. The address, the username and the credential are read at runtime, so the
 * same build works against a coturn on a home network, against Baton's free relay, or against any other provider, and
 * switching between them is a settings change instead of a new APK.
 *
 * With no TURN settings the app will only try a direct connection through STUN. That works when both phones can reach
 * each other and fails behind the carrier NAT that mobile data puts in the way, which is why the relay is a setting
 * rather than an assumption.
 */
object Relay {
    const val K_TURN_URL = "relay_turn_url"
    const val K_TURN_USER = "relay_turn_user"
    const val K_TURN_CRED = "relay_turn_cred"
    const val K_STUN_URL = "relay_stun_url"

    /** Google's STUN, used when nothing else is set. It only reports an address; it never carries a byte. */
    const val DEFAULT_STUN = "stun:stun.l.google.com:19302"

    /** One ICE server as plain data, so the rules below can be checked without the WebRTC library in the way. */
    data class Server(val urls: List<String>, val username: String = "", val credential: String = "")

    private fun p(c: Context) = c.getSharedPreferences("vidgrab_settings", Context.MODE_PRIVATE)

    fun turnUrl(c: Context): String = p(c).getString(K_TURN_URL, "").orEmpty().trim()
    fun turnUser(c: Context): String = p(c).getString(K_TURN_USER, "").orEmpty().trim()
    fun turnCredential(c: Context): String = p(c).getString(K_TURN_CRED, "").orEmpty().trim()

    fun stunUrl(c: Context): String =
        p(c).getString(K_STUN_URL, "").orEmpty().trim().ifEmpty { DEFAULT_STUN }

    fun setTurn(c: Context, url: String, user: String, credential: String) {
        p(c).edit()
            .putString(K_TURN_URL, url.trim())
            .putString(K_TURN_USER, user.trim())
            .putString(K_TURN_CRED, credential.trim())
            .apply()
    }

    fun setStun(c: Context, url: String) {
        p(c).edit().putString(K_STUN_URL, url.trim()).apply()
    }

    fun clearTurn(c: Context) {
        p(c).edit().remove(K_TURN_URL).remove(K_TURN_USER).remove(K_TURN_CRED).apply()
    }

    /** True when a relay is configured: all three parts are needed, a URL on its own cannot authenticate. */
    fun relayConfigured(c: Context): Boolean =
        turnUrl(c).isNotEmpty() && turnUser(c).isNotEmpty() && turnCredential(c).isNotEmpty()

    /**
     * The list the peer connection is built from: STUN first, so a direct path is tried before a relay is paid for, then
     * the relay when one is configured. An empty list means no ICE server at all, which still works on one network.
     */
    fun servers(c: Context): List<Server> {
        val out = ArrayList<Server>(2)
        val stun = stunUrl(c)
        if (stun.isNotEmpty()) out += Server(listOf(stun))
        if (relayConfigured(c)) out += Server(listOf(turnUrl(c)), turnUser(c), turnCredential(c))
        return out
    }

    /**
     * What is wrong with a set of settings, or empty when they can be used. Written for the settings screen and for the
     * tests: a relay address without a username or a credential is the mistake that looks like it works and then fails
     * at the first transfer, so it is refused here rather than at the moment a file is picked.
     */
    fun problem(url: String, user: String, credential: String): String {
        val u = url.trim()
        if (u.isEmpty()) {
            return if (user.isNotEmpty() || credential.isNotEmpty())
                "A username and a credential were given with no relay address."
            else ""
        }
        val lower = u.lowercase()
        if (!lower.startsWith("turn:") && !lower.startsWith("turns:")) return "The relay address has to start with turn: or turns:."
        val afterScheme = u.substringAfter(':')
        if (afterScheme.startsWith("//")) return "The relay address does not take //, for example turn:relay.example.com:3478."
        val host = afterScheme.substringBefore('?').substringBefore(':')
        if (host.isEmpty()) return "The relay address has no host in it."
        if (user.isEmpty()) return "The relay needs a username."
        if (credential.isEmpty()) return "The relay needs a credential."
        return ""
    }

    /**
     * A description that is safe to show and safe to log: the address and the username, never the credential. The
     * credential is the one piece here that is a secret, and a log that carries it is a log that leaks it.
     */
    fun describe(c: Context): String {
        if (!relayConfigured(c)) {
            return if (turnUrl(c).isNotEmpty()) "relay incomplete: " + problem(turnUrl(c), turnUser(c), turnCredential(c))
            else "no relay configured: direct connections only"
        }
        return turnUrl(c) + " as " + turnUser(c)
    }
}
