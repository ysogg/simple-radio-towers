package io.github.ysogg.radiotowers.media

import com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManagers
import com.sedmelluq.discord.lavaplayer.source.youtube.YoutubeAudioSourceManager as LegacyYoutubeAudioSourceManager
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist
import com.sedmelluq.discord.lavaplayer.track.AudioTrack
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason
import dev.lavalink.youtube.YoutubeAudioSourceManager
import dev.lavalink.youtube.YoutubeSourceOptions
import dev.lavalink.youtube.clients.Android
import dev.lavalink.youtube.clients.AndroidMusic
import dev.lavalink.youtube.clients.AndroidVr
import dev.lavalink.youtube.clients.Ios
import dev.lavalink.youtube.clients.MWeb
import dev.lavalink.youtube.clients.Music
import dev.lavalink.youtube.clients.Tv
import dev.lavalink.youtube.clients.Web
import dev.lavalink.youtube.clients.WebEmbedded
import dev.lavalink.youtube.clients.skeleton.Client
import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.Text
import io.github.ysogg.radiotowers.audio.FRAME_SAMPLES
import io.github.ysogg.radiotowers.data.QueuedMedia
import io.github.ysogg.radiotowers.data.Radio
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import java.util.Properties
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Media playback for radios that broadcast music: YouTube (videos, playlists, searches), Spotify (matched to
 * YouTube by song name), SoundCloud, Bandcamp, Vimeo, Twitch and direct audio links, all decoded by lavaplayer.
 * Each radio has its own player and queue; the audio thread pulls one 20 ms frame per radio per tick.
 */
class MediaService(private val plugin: RadioTowersPlugin) {
    private lateinit var manager: AudioPlayerManager
    private val stations = ConcurrentHashMap<String, Station>()
    private lateinit var spotify: SpotifyResolver
    @Volatile private var started = false
    private val controlThread: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "RadioTowers-Media").apply { isDaemon = true } }

    data class NowPlaying(val title: String, val positionMs: Long, val lengthMs: Long, val paused: Boolean)

    fun start() {
        val s = plugin.settings
        manager = DefaultAudioPlayerManager().apply {
            configuration.outputFormat = StandardAudioDataFormats.DISCORD_PCM_S16_BE
            setPlayerCleanupThreshold(Long.MAX_VALUE)
        }
        if (s.youtubeEnabled) {
            runCatching { manager.registerSourceManager(youtube()) }
                .onFailure { plugin.logger.severe("YouTube support failed to start: $it") }
        }
        if (s.otherSources) {
            @Suppress("DEPRECATION")
            AudioSourceManagers.registerRemoteSources(manager, LegacyYoutubeAudioSourceManager::class.java)
        }
        spotify = SpotifyResolver(s.spotifyClientId, s.spotifyClientSecret, s.spotifyMaxTracks)
        started = true
        // Pick up queues saved before the last shutdown.
        plugin.store.loadedQueues.forEach { (id, queue) ->
            val radio = plugin.store.radio(id) ?: return@forEach
            val station = station(radio)
            synchronized(station) { queue.forEach { station.queue.addLast(Entry(it, null)) } }
            station.playNextIfIdle()
        }
        plugin.store.loadedQueues.clear()
    }

    private fun youtube(): YoutubeAudioSourceManager {
        val s = plugin.settings
        val options = YoutubeSourceOptions()
            .setAllowSearch(true)
            .setAllowDirectVideoIds(true)
            .setAllowDirectPlaylistIds(true)
        if (s.youtubeCipherUrl.isNotEmpty()) options.setRemoteCipher(s.youtubeCipherUrl, s.youtubeCipherPassword.ifEmpty { null }, "SimpleRadioTowers")
        val clients: Array<Client> = s.youtubeClients.mapNotNull { name ->
            clientByName(name) ?: run { plugin.logger.warning("Unknown YouTube client '$name' in config.yml; skipping it."); null }
        }.ifEmpty { YoutubeAudioSourceManager.DEFAULT_CLIENTS.toList() }.let { list ->
            // OAuth only works through the TV client; put it first among the clients that play (after MUSIC, which only searches).
            if (s.youtubeOauth && list.none { it is Tv }) {
                val i = list.indexOfFirst { it !is Music }.let { if (it < 0) list.size else it }
                list.take(i) + Tv() + list.drop(i)
            } else list
        }.toTypedArray()
        if (s.youtubePoToken.isNotEmpty() && s.youtubeVisitorData.isNotEmpty()) {
            Web.setPoTokenAndVisitorData(s.youtubePoToken, s.youtubeVisitorData)
        }
        val yt = YoutubeAudioSourceManager(options, *clients)
        plugin.logger.info("YouTube: youtube-source ${youtubeSourceVersion()}, clients ${clients.joinToString { it.identifier }}, signature cipher ${s.youtubeCipherUrl.ifEmpty { "built in" }}")
        if (s.youtubeOauth) {
            yt.useOauth2(s.youtubeRefreshToken.ifEmpty { null }, false)
            if (s.youtubeRefreshToken.isEmpty()) {
                plugin.logger.warning("YouTube OAuth is on without a refresh token: follow the device-code instructions printed in the console, then copy the refresh token it prints into media.youtube.oauth.refresh-token.")
            }
        }
        return yt
    }

    /** The youtube-source build baked into this jar (from gradle.properties). */
    private fun youtubeSourceVersion(): String = runCatching {
        Properties().apply { plugin.getResource("build.properties")!!.use { load(it) } }.getProperty("youtubeSource")
    }.getOrNull() ?: "unknown"

    private fun clientByName(name: String): Client? = when (name.replace("_", "").replace("-", "")) {
        "MUSIC" -> Music()
        "TV", "TVHTML5" -> Tv()
        "WEB" -> Web()
        "WEBEMBEDDED" -> WebEmbedded()
        "MWEB" -> MWeb()
        "ANDROID" -> Android()
        "ANDROIDMUSIC" -> AndroidMusic()
        "ANDROIDVR" -> AndroidVr()
        "IOS" -> Ios()
        else -> null
    }

    fun shutdown() {
        if (!started) return
        started = false
        stations.values.forEach { runCatching { it.player.destroy() } }
        stations.clear()
        controlThread.shutdownNow()
        runCatching { manager.shutdown() }
    }

    /** One 20 ms mono frame from this radio's media player, or null if it isn't playing. Audio thread. */
    fun provide(radioId: String): ShortArray? {
        val station = stations[radioId] ?: return null
        val frame = station.player.provide() ?: return null
        val data = frame.data
        val channels = frame.format.channelCount
        val out = ShortArray(FRAME_SAMPLES)
        val samples = minOf(FRAME_SAMPLES, data.size / (2 * channels))
        for (i in 0 until samples) {
            var sum = 0
            for (c in 0 until channels) {
                val o = (i * channels + c) * 2
                sum += ((data[o].toInt() shl 8) or (data[o + 1].toInt() and 0xff)).toShort().toInt()
            }
            out[i] = (sum / channels).toShort()
        }
        return out
    }

    fun forget(radioId: String) {
        stations.remove(radioId)?.let { runCatching { it.player.destroy() } }
    }

    // ---- what players can do ----

    /** Queues whatever [input] is: a link (YouTube, Spotify, SoundCloud, a stream...) or words to search YouTube for. */
    fun enqueue(radio: Radio, input: String, who: CommandSender) {
        if (!started) return Text.error(who, "Media playback isn't running.")
        val text = input.trim()
        if (text.isEmpty()) return
        val station = station(radio)
        if (station.size() >= plugin.settings.maxQueue) return Text.error(who, "This radio's queue is full (${plugin.settings.maxQueue}).")

        val spotifyLink = if (plugin.settings.spotifyEnabled) spotify.parse(text) else null
        if (spotifyLink != null) {
            val requester = (who as? Player)?.uniqueId
            Text.info(who, "Looking up that Spotify ${spotifyLink.type}...")
            Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
                val result = runCatching { spotify.resolve(spotifyLink) }
                sync {
                    result.onFailure { Text.error(who, "Spotify: ${it.message}") }
                    result.onSuccess { songs ->
                        if (songs.isEmpty()) return@onSuccess Text.error(who, "That Spotify link has no songs.")
                        val prefix = plugin.settings.youtubeSearchPrefix
                        val added = station.addAll(songs.map { song ->
                            val label = if (song.artists.isBlank()) song.title else "${song.artists} - ${song.title}"
                            val fallback = if (prefix != YoutubeAudioSourceManager.SEARCH_PREFIX) YoutubeAudioSourceManager.SEARCH_PREFIX + label else null
                            Entry(QueuedMedia(prefix + label, label, fallback), null, requester)
                        })
                        Text.ok(who, if (songs.size == 1) "Queued ${songs[0].title}." else "Queued $added songs from Spotify (found on YouTube as they come up).")
                        station.playNextIfIdle()
                    }
                }
            })
            return
        }

        val isLink = text.startsWith("http://", true) || text.startsWith("https://", true)
        val query = if (isLink) text else plugin.settings.youtubeSearchPrefix + text
        val fallback = if (!isLink && plugin.settings.youtubeSearchPrefix != YoutubeAudioSourceManager.SEARCH_PREFIX) YoutubeAudioSourceManager.SEARCH_PREFIX + text else null
        load(station, query, fallback, who)
    }

    private fun load(station: Station, query: String, fallback: String?, who: CommandSender) {
        val requester = (who as? Player)?.uniqueId
        manager.loadItemOrdered(station, query, object : AudioLoadResultHandler {
            override fun trackLoaded(track: AudioTrack) = sync {
                station.addAll(listOf(Entry(QueuedMedia(track.info.uri ?: query, title(track)), track, requester)))
                Text.ok(who, "Queued ${title(track)} (${Text.duration(track.duration)}).")
                station.playNextIfIdle()
            }

            override fun playlistLoaded(playlist: AudioPlaylist) = sync {
                if (playlist.isSearchResult) {
                    val track = playlist.tracks.firstOrNull() ?: return@sync Text.error(who, "Nothing found.")
                    station.addAll(listOf(Entry(QueuedMedia(track.info.uri ?: query, title(track)), track, requester)))
                    Text.ok(who, "Queued ${title(track)} (${Text.duration(track.duration)}).")
                } else {
                    val added = station.addAll(playlist.tracks.map { Entry(QueuedMedia(it.info.uri ?: it.identifier, title(it)), it, requester) })
                    Text.ok(who, "Queued $added tracks from \"${playlist.name}\".")
                }
                station.playNextIfIdle()
            }

            override fun noMatches() {
                if (fallback != null) return load(station, fallback, null, who)
                sync { Text.error(who, "Nothing playable found for that.") }
            }

            override fun loadFailed(exception: FriendlyException) = sync {
                Text.error(who, "Couldn't load that: ${exception.message}")
            }
        })
    }

    fun skip(radio: Radio) { stations[radio.id]?.skip() }

    fun stop(radio: Radio) { stations[radio.id]?.clear() }

    /** Returns the new paused state. */
    fun togglePause(radio: Radio): Boolean {
        val p = stations[radio.id]?.player ?: return false
        p.isPaused = !p.isPaused
        return p.isPaused
    }

    fun nowPlaying(radio: Radio): NowPlaying? {
        val station = stations[radio.id] ?: return null
        val track = station.player.playingTrack ?: return null
        return NowPlaying(station.current?.media?.title ?: title(track), track.position, track.duration, station.player.isPaused)
    }

    fun upcoming(radio: Radio): List<QueuedMedia> = stations[radio.id]?.let { s -> synchronized(s) { s.queue.map { it.media } } } ?: emptyList()

    fun lastError(radio: Radio): String? = stations[radio.id]?.lastError

    /** Current item first, then the queue; what gets saved to radios.yml. */
    fun snapshot(radio: Radio): List<QueuedMedia> {
        val s = stations[radio.id] ?: return emptyList()
        return synchronized(s) { listOfNotNull(s.current?.media?.takeIf { s.player.playingTrack != null }) + s.queue.map { it.media } }
    }

    private fun station(radio: Radio): Station = stations.computeIfAbsent(radio.id) { Station(radio.id, manager.createPlayer()) }

    private fun title(track: AudioTrack): String {
        val info = track.info
        return if (info.author.isNullOrBlank() || info.title.contains(info.author)) info.title else "${info.author} - ${info.title}"
    }

    /** The useful line of a lavaplayer error ("All clients failed" alone says nothing; the per-client causes do). */
    private fun reason(e: Throwable): String {
        val chain = generateSequence(e) { t -> t.cause?.takeIf { it !== t } }.take(10).toList()
        val clients = chain.flatMap { (it.message ?: "").lines() }.map { it.trim() }.filter { it.startsWith("Client [") }.distinct()
        if (clients.isNotEmpty()) return "YouTube refused it (${clients.joinToString("; ")})"
        val deepest = chain.last()
        return (deepest.message ?: e.message ?: e.toString()).lines().firstOrNull { it.isNotBlank() }?.trim() ?: e.toString()
    }

    /** Runs queue control on the one media control thread. */
    private fun control(block: () -> Unit) {
        if (!started) return
        runCatching { controlThread.execute { runCatching(block).onFailure { plugin.logger.warning("Media control failed: $it") } } }
    }

    private fun sync(block: () -> Unit) {
        if (plugin.isEnabled) Bukkit.getScheduler().runTask(plugin, Runnable(block))
    }

    /** [requester] is told if the entry can't be played; null for restored queues. */
    private class Entry(val media: QueuedMedia, var track: AudioTrack?, val requester: UUID? = null)

    /**
     * One radio's player and queue. Queue contents are synchronized on the station; everything that starts or
     * stops tracks runs on the single [control] thread, so the main thread and lavaplayer's threads never race
     * to start the next song (or deadlock on each other's locks).
     */
    private inner class Station(val radioId: String, val player: AudioPlayer) : AudioEventAdapter() {
        val queue = ArrayDeque<Entry>()
        @Volatile var current: Entry? = null
        @Volatile var lastError: String? = null
        private var failuresInRow = 0
        private var loading = false

        init { player.addListener(this) }

        fun size(): Int = synchronized(this) { queue.size }

        fun addAll(entries: List<Entry>): Int = synchronized(this) {
            val room = (plugin.settings.maxQueue - queue.size).coerceAtLeast(0)
            val take = entries.take(room)
            queue.addAll(take)
            plugin.store.markDirty()
            take.size
        }

        fun playNextIfIdle() = control { nextIfIdle() }

        fun skip() = control {
            player.stopTrack()
            nextIfIdle()
        }

        fun clear() = control {
            synchronized(this) { queue.clear(); current = null }
            player.stopTrack()
            plugin.store.markDirty()
        }

        // ---- control thread only ----

        private fun nextIfIdle() {
            if (player.playingTrack == null && !loading) next()
        }

        private fun next() {
            val entry = synchronized(this) {
                val e = queue.removeFirstOrNull()
                current = e
                e
            }
            plugin.store.markDirty()
            if (entry == null) return
            val track = entry.track
            if (track != null) {
                player.isPaused = false
                player.startTrack(track.makeClone(), false)
                return
            }
            loading = true
            loadLazy(entry, entry.media.query, entry.media.fallback)
        }

        /** Spotify songs and saved queues are only looked up when their turn comes. */
        private fun loadLazy(entry: Entry, query: String, fallback: String?) {
            manager.loadItemOrdered(this, query, object : AudioLoadResultHandler {
                override fun trackLoaded(track: AudioTrack) = start(track)

                override fun playlistLoaded(playlist: AudioPlaylist) {
                    val t = playlist.selectedTrack ?: playlist.tracks.firstOrNull()
                    if (t == null) fail("nothing found for ${entry.media.title}") else start(t)
                }

                override fun noMatches() {
                    if (fallback != null) loadLazy(entry, fallback, null) else fail("nothing found for ${entry.media.title}")
                }

                override fun loadFailed(exception: FriendlyException) = fail(reason(exception))

                private fun start(t: AudioTrack) = control {
                    loading = false
                    // Skipped or cleared while it was being looked up.
                    if (current !== entry) return@control nextIfIdle()
                    entry.track = t
                    player.isPaused = false
                    player.startTrack(t.makeClone(), false)
                }

                private fun fail(why: String) = control {
                    loading = false
                    if (current === entry) onFailure(entry, why) else nextIfIdle()
                }
            })
        }

        private fun onFailure(entry: Entry?, why: String) {
            val title = entry?.media?.title ?: "a track"
            lastError = "$title: $why"
            plugin.logger.warning("Radio $radioId couldn't play \"$title\": $why")
            entry?.requester?.let { id ->
                sync { plugin.server.getPlayer(id)?.let { Text.error(it, "Couldn't play $title: $why") } }
            }
            failuresInRow++
            // Don't spin forever on a queue where nothing loads.
            if (failuresInRow <= 5) nextIfIdle() else { failuresInRow = 0; synchronized(this) { current = null } }
        }

        // ---- lavaplayer events (its threads, or the control thread) ----

        @Volatile private var trackFailure: String? = null

        override fun onTrackStart(player: AudioPlayer, track: AudioTrack) {
            trackFailure = null
        }

        override fun onTrackEnd(player: AudioPlayer, track: AudioTrack, endReason: AudioTrackEndReason) {
            val finished = current
            control {
                val radio = plugin.store.radio(radioId)
                if (radio != null && radio.loopMedia && finished != null && endReason == AudioTrackEndReason.FINISHED) {
                    synchronized(this) { queue.addLast(finished) }
                }
                if (endReason == AudioTrackEndReason.FINISHED) { failuresInRow = 0; lastError = null }
                when {
                    endReason == AudioTrackEndReason.LOAD_FAILED -> onFailure(finished, trackFailure ?: "it failed to load")
                    endReason.mayStartNext -> nextIfIdle()
                }
            }
        }

        override fun onTrackException(player: AudioPlayer, track: AudioTrack, exception: FriendlyException) {
            trackFailure = reason(exception)
        }

        override fun onTrackStuck(player: AudioPlayer, track: AudioTrack, thresholdMs: Long) {
            lastError = "stuck: ${track.info.title}"
            control { player.stopTrack(); nextIfIdle() }
        }
    }
}
