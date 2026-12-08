package io.github.ysogg.radiotowers.audio

import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.data.Radio
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * The 50 Hz audio clock. Every 20 ms it:
 *  1. builds each radio's outgoing frame from the voices its microphone picked up plus its media player,
 *  2. mixes, for each radio someone is standing near, everything it hears on its frequency (per the
 *     propagation table, which already includes paths through relays), adds static for weak links, and plays it
 *     through that radio's speaker.
 *
 * Runs on its own thread rather than the server tick, because ticks are 50 ms and audio needs 20 ms frames.
 */
class AudioEngine(private val plugin: RadioTowersPlugin) {
    data class PlayerPos(val worldId: UUID, val x: Double, val y: Double, val z: Double)

    private class VoiceBuffer {
        val frames = ArrayBlockingQueue<ShortArray>(MAX_VOICE_FRAMES)
        @Volatile var gain = 1f
        /** Waits for a couple of frames before playing, to ride out network jitter. */
        var started = false
    }

    private class StationAudio(val radioId: String, val portable: Boolean = false) {
        val voices = ConcurrentHashMap<UUID, VoiceBuffer>()
        @Volatile var speaker: Speaker? = null
        @Volatile var audible = false
        @Volatile var lastTxAt = 0L
        @Volatile var lastRxAt = 0L
        @Volatile var lastRxFrom: String? = null
        @Volatile var lastRxStrength = 0.0
        // Audio thread only:
        var txFrame: ShortArray? = null
        var mediaFrame: ShortArray? = null
        var sending = false
        var receiving = false
        var lastSample = 0
        var releaseFrames = 0
        val dsp = ReceiverDsp()
    }

    val positions = ConcurrentHashMap<UUID, PlayerPos>()
    private val stations = ConcurrentHashMap<String, StationAudio>()
    @Volatile private var thread: Thread? = null
    @Volatile private var running = false
    private var lastErrorLog = 0L

    var voice: VoiceBackend? = null

    fun start() {
        running = true
        thread = Thread(::loop, "RadioTowers-Audio").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    fun stop() {
        running = false
        thread?.let { LockSupport.unpark(it); it.join(500) }
        thread = null
        stations.values.forEach { s -> s.speaker?.let { runCatching { it.flush() } } }
        stations.clear()
    }

    /** True if the radio or portable radio put anything on the air in the last few seconds. */
    fun isOnAir(id: String): Boolean = (stations[id]?.lastTxAt ?: 0L) > System.currentTimeMillis() - ON_AIR_MS

    /** Who this station is hearing right now (strongest source) and how well, or null if it's quiet. */
    fun receiving(id: String): Pair<String, Double>? {
        val sa = stations[id] ?: return null
        if (sa.lastRxAt < System.currentTimeMillis() - 400) return null
        return (sa.lastRxFrom ?: return null) to sa.lastRxStrength
    }

    // ---- main thread ----

    /** Keeps the per-radio audio state in step with the store, and works out which radios anyone can hear. */
    fun syncFromMain() {
        val radios = plugin.store.radios()
        val ids = HashSet<String>(radios.size * 2)
        val range = plugin.settings.speakerRange + 8.0
        val voice = voice?.takeIf { it.ready }
        for (radio in radios) {
            ids += radio.id
            val sa = stations.getOrPut(radio.id) { StationAudio(radio.id) }
            sa.audible = positions.values.any { p ->
                p.worldId == radio.worldId && dist2(p, radio) <= range * range
            }
            if (sa.speaker == null && voice != null && sa.audible) {
                sa.speaker = runCatching { voice.createSpeaker(radio, plugin.settings.speakerRange) }
                    .onFailure { plugin.logger.warning("Could not create a speaker for radio ${radio.id}: ${it.message}") }
                    .getOrNull()
            }
        }
        for (portableRadio in plugin.portableRadios.active()) {
            ids += portableRadio.id
            val sa = stations.getOrPut(portableRadio.id) { StationAudio(portableRadio.id, portable = true) }
            sa.audible = true
            if (sa.speaker == null && voice != null) {
                sa.speaker = runCatching { voice.createHandheldSpeaker(portableRadio.holder, plugin.settings.portableRadioSpeakerRange) }
                    .onFailure { plugin.logger.warning("Could not create a speaker for ${portableRadio.holderName}'s portable radio: ${it.message}") }
                    .getOrNull()
            }
        }
        stations.keys.removeIf { it !in ids }
    }

    /** Voice chat lost or restarted: speakers must be rebuilt on the new server. */
    fun dropSpeakers() {
        stations.values.forEach { it.speaker = null }
    }

    /** A radio was moved, removed or its speaker range changed. */
    fun forget(radioId: String) {
        stations.remove(radioId)?.speaker?.let { runCatching { it.flush() } }
    }

    // ---- microphone (voice chat thread) ----

    /** Radios with an open microphone close enough to hear this player, with the gain for each. */
    fun micTargets(player: UUID): List<Pair<String, Float>> {
        val pos = positions[player] ?: return emptyList()
        val range = plugin.settings.micRange
        var out: MutableList<Pair<String, Float>>? = null
        for (radio in plugin.store.radios()) {
            if (!radio.micOn || radio.worldId != pos.worldId) continue
            val d = sqrt(dist2(pos, radio))
            if (d > range) continue
            if (out == null) out = ArrayList(2)
            out += radio.id to (1.0 - 0.5 * d / range).toFloat()
        }
        // The player's own portable radio, while they're keying it.
        plugin.portableRadios.active().firstOrNull { it.holder == player && it.transmitting }?.let {
            if (out == null) out = ArrayList(1)
            out += it.id to 1f
        }
        return out ?: emptyList()
    }

    fun pushVoice(player: UUID, pcm: ShortArray, targets: List<Pair<String, Float>>) {
        for ((radioId, gain) in targets) {
            val sa = stations[radioId] ?: continue
            val buf = sa.voices.getOrPut(player) { VoiceBuffer() }
            buf.gain = gain
            while (!buf.frames.offer(pcm)) buf.frames.poll()
        }
    }

    fun playerGone(player: UUID) {
        positions.remove(player)
        stations.values.forEach { it.voices.remove(player) }
    }

    // ---- audio thread ----

    private fun loop() {
        var next = System.nanoTime()
        while (running) {
            try {
                tick()
            } catch (t: Throwable) {
                val now = System.currentTimeMillis()
                if (now - lastErrorLog > 10_000) {
                    lastErrorLog = now
                    plugin.logger.warning("Audio tick failed: $t")
                }
            }
            next += FRAME_NANOS
            val wait = next - System.nanoTime()
            if (wait > 0) LockSupport.parkNanos(wait)
            else if (wait < -200_000_000L) next = System.nanoTime() // fell far behind (e.g. a GC pause): don't race to catch up
        }
    }

    private fun tick() {
        val settings = plugin.settings
        val media = plugin.media
        val now = System.currentTimeMillis()

        // 1. What each radio transmits.
        for (sa in stations.values) {
            val mediaFrame = media.provide(sa.radioId)
            sa.mediaFrame = mediaFrame
            var mix: IntArray? = null
            for (buf in sa.voices.values) {
                if (!buf.started) {
                    if (buf.frames.size < PREBUFFER_FRAMES) continue
                    buf.started = true
                }
                val frame = buf.frames.poll()
                if (frame == null) { buf.started = false; continue }
                if (mix == null) mix = IntArray(FRAME_SAMPLES)
                val g = buf.gain * settings.voiceGain
                for (i in 0 until minOf(FRAME_SAMPLES, frame.size)) mix[i] += (frame[i] * g).toInt()
            }
            if (mediaFrame != null) {
                if (mix == null) mix = IntArray(FRAME_SAMPLES)
                val g = settings.mediaGain
                for (i in 0 until FRAME_SAMPLES) mix[i] += (mediaFrame[i] * g).toInt()
            }
            sa.txFrame = mix?.let { clip(it) }
            if (mix != null) sa.lastTxAt = now
        }

        // 2. What each radio plays.
        val routes = plugin.propagation.routes
        for (sa in stations.values) {
            if (plugin.store.radio(sa.radioId)?.relay == true && routes[sa.radioId]?.any { stations[it.fromId]?.txFrame != null } == true) {
                sa.lastTxAt = now
            }
            val speaker = sa.speaker
            if (speaker == null || !sa.audible) {
                if (sa.sending) { sa.sending = false; sa.receiving = false; sa.dsp.reset() }
                continue
            }
            val station = plugin.transceiver(sa.radioId) ?: continue
            var rx: IntArray? = null
            var best = 0.0
            var bestFrom: String? = null
            routes[sa.radioId]?.forEach { link ->
                val frame = stations[link.fromId]?.txFrame ?: return@forEach
                val r = rx ?: IntArray(FRAME_SAMPLES).also { rx = it }
                for (i in 0 until FRAME_SAMPLES) r[i] += frame[i].toInt()
                if (link.strength > best) { best = link.strength; bestFrom = link.fromId }
            }
            if (bestFrom != null) { sa.lastRxAt = now; sa.lastRxFrom = bestFrom; sa.lastRxStrength = best }
            var out: IntArray? = null
            val received = rx
            if (received != null) {
                sa.dsp.receive(received, best, settings.radioFilter, settings.staticNoise)
                sa.receiving = true
                out = received
            } else if (sa.receiving) {
                sa.receiving = false
                sa.dsp.signalEnded()
                if (settings.staticNoise && settings.squelchTail) sa.dsp.startTail()
            }
            if (out == null && sa.dsp.hasTail()) {
                out = IntArray(FRAME_SAMPLES)
                sa.dsp.tail(out, settings.radioFilter, if (sa.portable) PORTABLE_TAIL_GAIN else 1.0)
            }
            // Its own programme, straight from the source (people standing by the studio radio hear it clean).
            sa.mediaFrame?.let { m ->
                val o = out ?: IntArray(FRAME_SAMPLES).also { out = it }
                val g = settings.mediaGain
                for (i in 0 until FRAME_SAMPLES) o[i] += (m[i] * g).toInt()
            }
            val o = out
            if (o != null) {
                val vol = station.volume / 100f
                if (vol != 1f) for (i in o.indices) o[i] = (o[i] * vol).toInt()
                val pcm = clip(o)
                speaker.send(pcm)
                sa.lastSample = pcm.last().toInt()
                sa.releaseFrames = RELEASE_FRAMES
                sa.sending = true
            } else if (sa.sending) {
                if (sa.releaseFrames > 0) {
                    speaker.send(release(sa))
                    sa.releaseFrames--
                } else {
                    speaker.flush()
                    sa.sending = false
                }
            }
        }
    }

    /**
     * Eases the speaker from its last sample to silence, then sends silence so the Opus encoder's lookahead drains
     * before the stream is flushed. Stopping mid-waveform otherwise clicks.
     */
    private fun release(sa: StationAudio): ShortArray {
        val out = ShortArray(FRAME_SAMPLES)
        val from = sa.lastSample
        if (from != 0) {
            for (i in 0 until RELEASE_RAMP_SAMPLES) {
                out[i] = (from * (1.0 + cos(PI * (i + 1) / RELEASE_RAMP_SAMPLES)) / 2.0).toInt().toShort()
            }
            sa.lastSample = 0
        }
        return out
    }

    private fun clip(mix: IntArray): ShortArray {
        val out = ShortArray(mix.size)
        for (i in mix.indices) {
            val v = mix[i]
            out[i] = when {
                v > Short.MAX_VALUE -> Short.MAX_VALUE
                v < Short.MIN_VALUE -> Short.MIN_VALUE
                else -> v.toShort()
            }
        }
        return out
    }

    private fun dist2(p: PlayerPos, r: Radio): Double {
        val dx = p.x - (r.pos.x + 0.5); val dy = p.y - (r.pos.y + 0.5); val dz = p.z - (r.pos.z + 0.5)
        return dx * dx + dy * dy + dz * dz
    }

    companion object {
        private const val FRAME_NANOS = 20_000_000L
        private const val MAX_VOICE_FRAMES = 10
        private const val PREBUFFER_FRAMES = 2
        private const val RELEASE_FRAMES = 3
        private const val RELEASE_RAMP_SAMPLES = 240
        private const val PORTABLE_TAIL_GAIN = 0.3
        /** How long after its last transmission a station still shows up in scans as on the air. */
        private const val ON_AIR_MS = 15_000L
    }
}
