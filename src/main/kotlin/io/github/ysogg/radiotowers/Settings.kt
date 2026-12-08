package io.github.ysogg.radiotowers

import io.github.ysogg.radiotowers.portable.MicMode
import org.bukkit.configuration.file.FileConfiguration
import kotlin.math.roundToInt

/** Everything read from config.yml, resolved once per load so the rest of the plugin never parses YAML. */
data class Settings(
    val headTexture: String,
    val recipesEnabled: Boolean,
    val onlyOwnerCanBreak: Boolean,
    val onlyOwnerCanConfigure: Boolean,
    val maxRadiosPerPlayer: Int,

    /** Frequencies are kept in kHz so steps never suffer floating-point drift. */
    val bandMinKhz: Int,
    val bandMaxKhz: Int,
    val bandStepKhz: Int,
    val defaultFrequencyKhz: Int,

    val speakerRange: Float,
    val defaultVolume: Int,
    val micRange: Double,
    val micDefaultOn: Boolean,

    val portableRadioTexture: String,
    val portableRadioAntennaHeight: Double,
    val portableRadioSpeakerRange: Float,
    val portableRadioDefaultMode: MicMode,
    val portableRadioActionBar: Boolean,

    val maxTowerHeight: Int,
    val yagiMinElements: Int,
    val yagiMaxElements: Int,
    val yagiMaxBoom: Int,

    val cableMaxLength: Double,
    val cableLossPerBlock: Double,

    val updateSeconds: Int,
    val horizonFactor: Double,
    val elevationWeight: Double,
    val noAntennaReach: Double,
    val obstructionLossPerBlock: Double,
    val foliageLossPerBlock: Double,
    val rainLoss: Double,
    val yagiGainPerElement: Double,
    val yagiBackGain: Double,
    val yagiTaperBonus: Double,
    val yagiNoDirectorGain: Double,
    val maxChunkLoadsPerUpdate: Int,

    val radioFilter: Boolean,
    val staticNoise: Boolean,
    val squelchTail: Boolean,
    val mediaGain: Float,
    val voiceGain: Float,

    val maxQueue: Int,
    val otherSources: Boolean,
    val youtubeEnabled: Boolean,
    val youtubeClients: List<String>,
    val youtubeSearchPrefix: String,
    val youtubeOauth: Boolean,
    val youtubeRefreshToken: String,
    val youtubePoToken: String,
    val youtubeVisitorData: String,
    val youtubeCipherUrl: String,
    val youtubeCipherPassword: String,
    val spotifyEnabled: Boolean,
    val spotifyClientId: String,
    val spotifyClientSecret: String,
    val spotifyMaxTracks: Int,
) {
    fun clampFrequency(khz: Int): Int {
        val snapped = bandMinKhz + ((khz - bandMinKhz).toDouble() / bandStepKhz).roundToInt() * bandStepKhz
        return snapped.coerceIn(bandMinKhz, bandMaxKhz)
    }

    companion object {
        fun load(c: FileConfiguration): Settings {
            val min = mhzToKhz(c.getDouble("band.min-mhz", 87.5))
            val max = mhzToKhz(c.getDouble("band.max-mhz", 108.0)).coerceAtLeast(min + 100)
            val step = mhzToKhz(c.getDouble("band.step-mhz", 0.1)).coerceAtLeast(5)
            val def = mhzToKhz(c.getDouble("band.default-mhz", 100.0)).coerceIn(min, max)
            return Settings(
                headTexture = c.getString("radios.head-texture", DEFAULT_TEXTURE)!!.ifBlank { DEFAULT_TEXTURE },
                recipesEnabled = c.getBoolean("radios.recipes-enabled", true),
                onlyOwnerCanBreak = c.getBoolean("radios.only-owner-can-break", false),
                onlyOwnerCanConfigure = c.getBoolean("radios.only-owner-can-configure", false),
                maxRadiosPerPlayer = c.getInt("radios.max-per-player", 0).coerceAtLeast(0),

                bandMinKhz = min,
                bandMaxKhz = max,
                bandStepKhz = step,
                defaultFrequencyKhz = def,

                speakerRange = c.getDouble("speaker.range", 24.0).toFloat().coerceIn(2f, 128f),
                defaultVolume = c.getInt("speaker.default-volume", 100).coerceIn(0, 200),
                micRange = c.getDouble("microphone.range", 4.0).coerceIn(1.0, 32.0),
                micDefaultOn = c.getBoolean("microphone.default-on", false),

                portableRadioTexture = c.getString("portable-radio.head-texture", PORTABLE_RADIO_TEXTURE)!!.ifBlank { PORTABLE_RADIO_TEXTURE },
                portableRadioAntennaHeight = c.getDouble("portable-radio.antenna-height", 3.0).coerceIn(0.25, 64.0),
                portableRadioSpeakerRange = c.getDouble("portable-radio.speaker-range", 6.0).toFloat().coerceIn(0f, 64f),
                portableRadioDefaultMode = when (c.getString("portable-radio.default-mode", "push-to-talk")!!.lowercase().replace("_", "-")) {
                    "open", "open-mic" -> MicMode.OPEN
                    "off", "receive-only" -> MicMode.OFF
                    else -> MicMode.PUSH_TO_TALK
                },
                portableRadioActionBar = c.getBoolean("portable-radio.action-bar", true),

                maxTowerHeight = c.getInt("antenna.max-height", 96).coerceIn(4, 384),
                yagiMinElements = c.getInt("antenna.yagi-min-elements", 3).coerceIn(3, 32),
                yagiMaxElements = c.getInt("antenna.yagi-max-elements", 10).coerceIn(3, 32),
                yagiMaxBoom = c.getInt("antenna.yagi-max-boom", 16).coerceIn(2, 64),

                cableMaxLength = c.getDouble("cable.max-length", 40.0).coerceIn(2.0, 128.0),
                cableLossPerBlock = c.getDouble("cable.loss-per-block", 0.003).coerceIn(0.0, 0.05),

                updateSeconds = c.getInt("propagation.update-seconds", 5).coerceIn(1, 120),
                horizonFactor = c.getDouble("propagation.horizon-factor", 55.2).coerceAtLeast(1.0),
                elevationWeight = c.getDouble("propagation.elevation-weight", 0.25).coerceIn(0.0, 4.0),
                noAntennaReach = c.getDouble("propagation.no-antenna-reach", 8.0).coerceAtLeast(0.0),
                obstructionLossPerBlock = c.getDouble("propagation.obstruction-loss-per-block", 0.03).coerceIn(0.0, 1.0),
                foliageLossPerBlock = c.getDouble("propagation.foliage-loss-per-block", 0.008).coerceIn(0.0, 1.0),
                rainLoss = c.getDouble("propagation.rain-loss", 0.02).coerceIn(0.0, 1.0),
                yagiGainPerElement = c.getDouble("propagation.yagi.gain-per-element", 0.25).coerceIn(0.0, 2.0),
                yagiBackGain = c.getDouble("propagation.yagi.back-gain", 0.35).coerceIn(0.0, 1.0),
                yagiTaperBonus = c.getDouble("propagation.yagi.taper-bonus", 0.15).coerceIn(0.0, 2.0),
                yagiNoDirectorGain = c.getDouble("propagation.yagi.no-director-gain", 0.8).coerceIn(0.0, 2.0),
                maxChunkLoadsPerUpdate = c.getInt("propagation.max-chunk-loads-per-update", 24).coerceIn(0, 1024),

                radioFilter = c.getBoolean("audio.radio-filter", true),
                staticNoise = c.getBoolean("audio.static", true),
                squelchTail = c.getBoolean("audio.squelch-tail", true),
                mediaGain = c.getDouble("audio.media-gain", 0.8).toFloat().coerceIn(0f, 4f),
                voiceGain = c.getDouble("audio.voice-gain", 1.4).toFloat().coerceIn(0f, 8f),

                maxQueue = c.getInt("media.max-queue", 200).coerceIn(1, 5000),
                otherSources = c.getBoolean("media.other-sources", true),
                youtubeEnabled = c.getBoolean("media.youtube.enabled", true),
                youtubeClients = c.getStringList("media.youtube.clients").map { it.trim().uppercase() }.filter { it.isNotEmpty() }
                    .ifEmpty { DEFAULT_YOUTUBE_CLIENTS },
                youtubeSearchPrefix = c.getString("media.youtube.search-prefix", "ytmsearch:")!!.trim().ifBlank { "ytsearch:" },
                youtubeOauth = c.getBoolean("media.youtube.oauth.enabled", false),
                youtubeRefreshToken = c.getString("media.youtube.oauth.refresh-token", "")!!.trim(),
                youtubePoToken = c.getString("media.youtube.po-token", "")!!.trim(),
                youtubeVisitorData = c.getString("media.youtube.visitor-data", "")!!.trim(),
                youtubeCipherUrl = c.getString("media.youtube.remote-cipher.url", "")!!.trim()
                    .takeUnless { it.equals("off", true) || it.equals("none", true) } ?: "",
                youtubeCipherPassword = c.getString("media.youtube.remote-cipher.password", "")!!.trim(),
                spotifyEnabled = c.getBoolean("media.spotify.enabled", true),
                spotifyClientId = c.getString("media.spotify.client-id", "")!!.trim(),
                spotifyClientSecret = c.getString("media.spotify.client-secret", "")!!.trim(),
                spotifyMaxTracks = c.getInt("media.spotify.max-tracks", 200).coerceIn(1, 2000),
            )
        }

        fun mhzToKhz(mhz: Double): Int = (mhz * 1000.0).roundToInt()

        fun formatMhz(khz: Int): String {
            val whole = khz / 1000
            val frac = khz % 1000
            return when {
                frac % 100 == 0 -> "$whole.${frac / 100}"
                frac % 10 == 0 -> "$whole.${(frac / 10).toString().padStart(2, '0')}"
                else -> "$whole.${frac.toString().padStart(3, '0')}"
            } + " MHz"
        }

        /**
         * Tested November 2026 on the youtube-source snapshot in gradle.properties, without sign-in or a cipher server:
         * MUSIC answers ytmsearch:, WEB answers ytsearch: and loads videos, IOS plays (including major-label music,
         * which MWEB gets a 403 for), ANDROID_VR loads playlists. youtube-source's own defaults play nothing any more.
         */
        val DEFAULT_YOUTUBE_CLIENTS = listOf("MUSIC", "WEB", "IOS", "ANDROID_VR")

        /** A handheld radio head from the public-domain TheSilentPro/heads database. */
        const val PORTABLE_RADIO_TEXTURE = "7243bebf61cc5c4ae45387521fc37fead106cd0be780115b8ae790af8db8b3c0"

        /** "Old Radio" from the public-domain TheSilentPro/heads database. */
        const val DEFAULT_TEXTURE = "845f47923ca8d757aa555e15b32961210f4d402d82783181bb1138a26d140ddc"
    }
}
