package io.github.ysogg.radiotowers.audio

import io.github.ysogg.radiotowers.data.Radio
import java.util.UUID

/**
 * What the audio engine needs from a voice chat mod. Kept free of Simple Voice Chat types so the plugin
 * still loads (silently) when voice chat isn't installed.
 */
interface VoiceBackend {
    /** True once the voice chat server is up and speakers can be made. */
    val ready: Boolean

    /** A positional sound source at the radio, heard within [range] blocks. */
    fun createSpeaker(radio: Radio, range: Float): Speaker?

    /**
     * A portable radio's speaker: straight into the holder's ears, plus heard by players within [range] blocks of
     * them (0 = holder only). Null if the holder isn't connected to voice chat yet.
     */
    fun createHandheldSpeaker(holder: UUID, range: Float): Speaker?

    fun shutdown()
}

/** One radio's loudspeaker: 20 ms frames of 48 kHz mono PCM in, Opus out to nearby players. */
interface Speaker {
    fun send(pcm: ShortArray)

    /** Tells clients the stream ended, so they don't wait for more. */
    fun flush()
}

const val SAMPLE_RATE = 48_000
const val FRAME_SAMPLES = 960
