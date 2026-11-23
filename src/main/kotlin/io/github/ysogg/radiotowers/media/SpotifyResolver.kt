package io.github.ysogg.radiotowers.media

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Base64

/** A song as Spotify lists it. Spotify doesn't let anyone stream its audio, so these are matched on YouTube. */
data class SpotifySong(val title: String, val artists: String)

/**
 * Turns Spotify track/album/playlist links into song names.
 *
 * With a client id and secret (a free app at developer.spotify.com) it uses the Web API, which handles any
 * size of playlist. Without them it reads Spotify's public embed page, which works for public links but only
 * sees the first 100 or so songs.
 *
 * Blocking; call it off the main thread.
 */
class SpotifyResolver(
    private val clientId: String,
    private val clientSecret: String,
    private val maxTracks: Int,
) {
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
    private var token: String? = null
    private var tokenExpires = 0L

    data class Link(val type: String, val id: String)

    fun parse(input: String): Link? {
        URI_PATTERN.matchEntire(input.trim())?.let { return Link(it.groupValues[1], it.groupValues[2]) }
        URL_PATTERN.find(input.trim())?.let { return Link(it.groupValues[1], it.groupValues[2]) }
        return null
    }

    fun resolve(link: Link): List<SpotifySong> =
        if (clientId.isNotEmpty() && clientSecret.isNotEmpty()) resolveApi(link) else resolveEmbed(link)

    // ---- Web API ----

    private fun resolveApi(link: Link): List<SpotifySong> = when (link.type) {
        "track" -> listOf(song(getJson("$API/tracks/${link.id}").asJsonObject))
        "album" -> paged("$API/albums/${link.id}/tracks?limit=50") { it }
        "playlist" -> {
            // Spotify renamed the playlist "tracks" endpoint to "items"; try the new one first.
            runCatching { paged("$API/playlists/${link.id}/items?limit=100") { it.entry() } }
                .getOrElse { paged("$API/playlists/${link.id}/tracks?limit=100") { it.entry() } }
        }
        else -> throw IllegalArgumentException("Spotify ${link.type} links can't be played; use a track, album or playlist.")
    }

    private fun JsonObject.entry(): JsonObject? =
        (get("track") ?: get("item"))?.takeIf { it.isJsonObject }?.asJsonObject

    private fun paged(first: String, pick: (JsonObject) -> JsonObject?): List<SpotifySong> {
        val songs = ArrayList<SpotifySong>()
        var url: String? = first
        while (url != null && songs.size < maxTracks) {
            val page = getJson(url).asJsonObject
            page.getAsJsonArray("items")?.forEach { el ->
                val track = pick(el.asJsonObject) ?: return@forEach
                if (track.has("name") && !track.get("name").isJsonNull) songs += song(track)
            }
            url = page.get("next")?.takeIf { !it.isJsonNull }?.asString
        }
        return songs.take(maxTracks)
    }

    private fun song(track: JsonObject): SpotifySong {
        val artists = track.getAsJsonArray("artists")?.joinToString(", ") { it.asJsonObject.get("name").asString } ?: ""
        return SpotifySong(track.get("name").asString, artists)
    }

    private fun getJson(url: String): JsonElement {
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(15))
            .header("Authorization", "Bearer ${accessToken()}")
            .GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() == 401) { token = null }
        if (response.statusCode() !in 200..299) throw IllegalStateException("Spotify answered ${response.statusCode()} for that link (is it public?)")
        return JsonParser.parseString(response.body())
    }

    @Synchronized
    private fun accessToken(): String {
        val now = System.currentTimeMillis()
        token?.let { if (now < tokenExpires) return it }
        val basic = Base64.getEncoder().encodeToString("$clientId:$clientSecret".toByteArray())
        val request = HttpRequest.newBuilder(URI.create("https://accounts.spotify.com/api/token"))
            .timeout(Duration.ofSeconds(15))
            .header("Authorization", "Basic $basic")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString("grant_type=" + URLEncoder.encode("client_credentials", StandardCharsets.UTF_8)))
            .build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) throw IllegalStateException("Spotify rejected the client id/secret (${response.statusCode()}).")
        val json = JsonParser.parseString(response.body()).asJsonObject
        val value = json.get("access_token").asString
        token = value
        tokenExpires = now + (json.get("expires_in")?.asLong ?: 3600L) * 1000L - 60_000L
        return value
    }

    // ---- public embed page (no credentials) ----

    private fun resolveEmbed(link: Link): List<SpotifySong> {
        val request = HttpRequest.newBuilder(URI.create("https://open.spotify.com/embed/${link.type}/${link.id}"))
            .timeout(Duration.ofSeconds(15))
            .header("User-Agent", BROWSER_UA)
            .header("Accept-Language", "en")
            .GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) throw IllegalStateException("Spotify answered ${response.statusCode()} for that link (is it public?)")
        val json = NEXT_DATA.find(response.body())?.groupValues?.get(1)
            ?: throw IllegalStateException("Couldn't read that Spotify page. Set media.spotify.client-id/secret for reliable Spotify links.")
        val entity = JsonParser.parseString(json).asJsonObject
            .path("props", "pageProps", "state", "data", "entity")
            ?: throw IllegalStateException("Spotify's page had no track list. Set media.spotify.client-id/secret for reliable Spotify links.")
        val list = entity.getAsJsonArray("trackList")
        if (list == null) {
            val title = entity.get("title")?.asString ?: entity.get("name")?.asString ?: throw IllegalStateException("No songs found in that link.")
            val artists = entity.getAsJsonArray("artists")?.joinToString(", ") { it.asJsonObject.get("name").asString } ?: ""
            return listOf(SpotifySong(title, artists))
        }
        return list.mapNotNull { el ->
            val o = el.asJsonObject
            val title = o.get("title")?.asString ?: return@mapNotNull null
            // The embed separates artists with a non-breaking space and comma.
            val artists = (o.get("subtitle")?.asString ?: "").replace(' ', ' ')
            SpotifySong(title, artists)
        }.take(maxTracks)
    }

    private fun JsonObject.path(vararg keys: String): JsonObject? {
        var cur: JsonObject = this
        for (k in keys) cur = cur.get(k)?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        return cur
    }

    companion object {
        private const val API = "https://api.spotify.com/v1"
        private const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
        private val URL_PATTERN = Regex("""open\.spotify\.com/(?:intl-[a-zA-Z-]+/)?(?:embed/)?(track|album|playlist|artist|episode|show)/([A-Za-z0-9]+)""")
        private val URI_PATTERN = Regex("""spotify:(track|album|playlist|artist|episode|show):([A-Za-z0-9]+)""")
        private val NEXT_DATA = Regex("""<script id="__NEXT_DATA__" type="application/json">(.+?)</script>""", RegexOption.DOT_MATCHES_ALL)
    }
}
