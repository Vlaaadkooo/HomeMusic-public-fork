package com.eddyizm.tempus.homemusic

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class HubLoginTarget(val music: String, val base: String, val username: String, val password: String) {
    override fun toString(): String = "HubLoginTarget(credentials withheld)"
}

/** Endpoints explicitly selected on the first screen, with the default Compose LAN ports. */
object LocalServers {
    fun loginTarget(base: String, boundMusic: String?, activeMusic: String?, hub: String?, local: String?,
                    user: String?, password: String?): HubLoginTarget? {
        if (!same(boundMusic, activeMusic) || !same(base, hub) && !same(base, local) || user.isNullOrEmpty() || password.isNullOrEmpty()) return null
        return HubLoginTarget(activeMusic!!, base, user, password)
    }

    fun music(input: String): String? = endpoint(input, 4533)

    fun hub(input: String): String? = endpoint(input, 8080)

    fun suggestedHub(music: String): String? = music.toHttpUrlOrNull()?.newBuilder()
        ?.port(8080)?.encodedPath("/")?.query(null)?.fragment(null)?.build()?.toString()?.trimEnd('/')

    fun same(a: String?, b: String?): Boolean {
        val first = a?.toHttpUrlOrNull() ?: return false
        val second = b?.toHttpUrlOrNull() ?: return false
        return first == second
    }

    /** The host of an address written with or without a scheme; null when there is none. */
    fun host(input: String?): String? {
        val raw = input?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return (if ("://" in raw) raw else "http://$raw").toHttpUrlOrNull()?.host
    }

    /** A private network address (10/8, 172.16/12, 192.168/16), a LAN name (.local, .lan) or localhost. */
    fun isLanAddress(input: String?): Boolean {
        val host = host(input) ?: return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".lan")) return true
        val octets = ipv4(host) ?: return false
        return octets[0] == 10 || (octets[0] == 172 && octets[1] in 16..31) || (octets[0] == 192 && octets[1] == 168)
    }

    /** A Tailscale address: the CGNAT range 100.64.0.0/10 that Tailscale hands out to its devices. */
    fun isTailscaleHost(input: String?): Boolean {
        val octets = ipv4(host(input) ?: return false) ?: return false
        return octets[0] == 100 && octets[1] in 64..127
    }

    /** No TLS needed: a LAN address, or a Tailscale one, which WireGuard already encrypts. */
    fun isCleartextHost(input: String?): Boolean = isLanAddress(input) || isTailscaleHost(input)

    /**
     * The Navidrome address on the Tailscale network, as the app keeps it (port 4533 when none is written); null when
     * [input] is empty or is not an address in 100.64.0.0/10.
     */
    fun tailscale(input: String?): String? {
        if (input.isNullOrBlank()) return null
        val address = music(input.trim()) ?: return null
        return address.takeIf { isTailscaleHost(it) }
    }

    /**
     * The Navidrome address in the home network, as the app keeps it (port 4533 when none is written): a private
     * address, a .local/.lan name, localhost or a plain host name such as "music-pc"; null when [input] is empty,
     * is on Tailscale, or is a public address. Those belong to another field.
     */
    fun lan(input: String?): String? {
        if (input.isNullOrBlank()) return null
        val address = music(input.trim()) ?: return null
        if (isTailscaleHost(address)) return null
        val name = host(address) ?: return null
        // A public name has dots and is not a LAN address; "music-pc" and "music-pc.local" have none or are one.
        return address.takeIf { isLanAddress(address) || !name.contains('.') }
    }

    /**
     * The home address to try: the one set in the settings, else the one remembered at sign-in. Both are checked
     * the same way, so a value of another kind is not used.
     */
    fun preferredLan(configured: String?, remembered: String?): String? = lan(configured) ?: lan(remembered)

    /**
     * The other addresses Navidrome may answer on, in the order they are tried: the LAN one, then the Tailscale one.
     * The public [server] is not among them (it is the account's identity, and the fallback), and no address is listed twice.
     */
    fun alternates(server: String?, lan: String?, tailscaleInput: String?): List<String> =
        listOfNotNull(music(lan.orEmpty()), tailscale(tailscaleInput))
            .distinctBy { it }
            .filter { !same(it, server) }

    private fun ipv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = parts.map { it.toIntOrNull() ?: return null }
        return if (octets.all { it in 0..255 }) octets.toIntArray() else null
    }

    /** A Hub address as the app keeps it: http for a LAN or Tailscale host, https otherwise; no slash or fragment. */
    fun normalizeHub(url: String?): String? {
        var u = url?.trim().orEmpty()
        if (u.isEmpty()) return null
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) {
            u = (if (isCleartextHost(u)) "http://" else "https://") + u
        }
        // The PWA lives at the root, so a pasted "/#/search" or trailing slash is dropped.
        return u.substringBefore('#').trimEnd('/')
    }

    /**
     * The summary of a Hub address field: the address as set ([configured], or [notSet] when there is none), and the
     * address the app talks to now ([inUse]) when it knows it. Both are marked when they are the same.
     */
    fun hubAddressSummary(configured: String?, inUse: String?, notSet: String, usedLabel: String, nowLabel: String): String {
        val set = configured ?: notSet
        if (inUse.isNullOrBlank()) return set
        if (same(inUse, configured)) return "$set\n$usedLabel"
        return "$set\n$nowLabel: $inUse"
    }

    /**
     * The other address of a music account. [typed] stays the account's identity (the server it was signed in to);
     * the first of [candidates] that is another address of it is returned, preferring one of the other kind (LAN
     * versus public). Null when none differs.
     */
    fun musicPair(typed: String, candidates: List<String?>): String? {
        val typedLan = isLanAddress(typed)
        val others = candidates.filterNotNull().mapNotNull { music(it) }.filter { !same(it, typed) }
        return others.firstOrNull { isLanAddress(it) != typedLan } ?: others.firstOrNull()
    }

    private fun endpoint(input: String, port: Int): String? {
        val raw = input.trim()
        if (raw.isEmpty() || raw.any { it.isWhitespace() || it.code > 127 }) return null
        val bare = "://" !in raw
        val url = (if (bare) "http://$raw" else raw).toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
        val authority = raw.substringBefore('/')
        val explicitPort = if (authority.startsWith('[')) authority.substringAfter(']', "").startsWith(':')
        else ':' in authority
        val selected = if (bare && !explicitPort) url.newBuilder().port(port).build() else url
        return selected.toString().trimEnd('/')
    }
}
