/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ListenTogetherServer(
    val name: String,
    val url: String,
    val location: String,
    val operator: String
)

/**
 * The Listen Together server list. Pagaska runs its own server now
 * (Cloudflare Worker + Durable Object, JSON protocol v2): rooms are
 * created with `POST {base}/rooms` and joined over
 * `wss://{host}/rooms/{code}/ws`, so a server address here is a base
 * URL, not a bare WebSocket endpoint like the old protocol used.
 *
 * A custom server can still be entered in settings, but it has to
 * speak the same JSON v2 protocol; pointing the app at a server from
 * the old protocol will simply fail to create or join rooms.
 */
object ListenTogetherServers {
    const val DEFAULT_BASE_URL = "https://listen.vex.web.id"

    private const val ServersJson = """
        [
          {
            "name": "Pagaska Listen Together",
            "url": "https://listen.vex.web.id",
            "location": "Cloudflare",
            "operator": "Pagaska"
          }
        ]
    """

    private val json = Json { ignoreUnknownKeys = true }

    val servers: List<ListenTogetherServer> by lazy {
        json.decodeFromString(ServersJson)
    }

    val defaultServerUrl: String
        get() = servers.first().url

    fun findByUrl(url: String): ListenTogetherServer? {
        val normalized = normalizeServerUrl(url)
        return servers.firstOrNull { normalizeServerUrl(it.url) == normalized }
    }

    /**
     * Normalizes a stored or user-entered server address to the base
     * URL the JSON v2 client needs (`https://host[/prefix]`).
     *
     * Migration: addresses saved by older versions point at the old
     * third-party server (the meowery.eu host) with a `wss://…/ws`
     * shape. Those rooms and sessions do not exist on the Pagaska
     * server, so any such address is replaced with the new default
     * instead of being carried over. Other `ws://`/`wss://` addresses
     * are converted to their `http(s)://` base and a trailing `/ws`
     * path segment is dropped, so a self-hosted JSON v2 server entered
     * in the old shape still works. Blank or unusable input falls back
     * to the default.
     */
    fun normalizeServerUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return DEFAULT_BASE_URL
        // Migration from the old server: see KDoc above.
        if (trimmed.contains("meowery.eu", ignoreCase = true)) return DEFAULT_BASE_URL

        var url = trimmed.trimEnd('/')
        if (url.endsWith("/ws", ignoreCase = true)) {
            url = url.dropLast(3).trimEnd('/')
        }
        url =
            when {
                url.startsWith("wss://", ignoreCase = true) -> "https://" + url.substring(6)
                url.startsWith("ws://", ignoreCase = true) -> "http://" + url.substring(5)
                url.startsWith("https://", ignoreCase = true) -> "https://" + url.substring(8)
                url.startsWith("http://", ignoreCase = true) -> "http://" + url.substring(7)
                "://" in url -> return DEFAULT_BASE_URL
                else -> "https://$url"
            }
        val host = url.substringAfter("://").substringBefore('/').substringBefore('?')
        if (host.isBlank() || host.any { it.isWhitespace() }) return DEFAULT_BASE_URL
        // The owner secret and profile photo must never travel in
        // plaintext: a custom http:// server is upgraded to https://
        // (and simply fails if it cannot speak TLS), except loopback
        // addresses used for local development.
        val hostName = host.substringBefore(':').lowercase()
        val isLoopback =
            hostName == "localhost" || hostName == "127.0.0.1" || hostName == "[::1]"
        if (url.startsWith("http://") && !isLoopback) {
            url = "https://" + url.substring(7)
        }
        return url
    }

    /** True when [raw] is an address saved for the old server. */
    fun isLegacyServerUrl(raw: String): Boolean =
        raw.contains("meowery.eu", ignoreCase = true)

    /**
     * The WebSocket URL for one room on the server at [baseUrl]:
     * `wss://host[/prefix]/rooms/{code}/ws`.
     */
    fun roomWebSocketUrl(
        baseUrl: String,
        roomCode: String,
    ): String {
        val base = normalizeServerUrl(baseUrl)
        val wsBase =
            when {
                base.startsWith("https://") -> "wss://" + base.substring(8)
                base.startsWith("http://") -> "ws://" + base.substring(7)
                else -> base
            }
        return "$wsBase/rooms/${roomCode.uppercase()}/ws"
    }
}
