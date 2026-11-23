package io.github.ysogg.radiotowers.portable

import io.github.ysogg.radiotowers.data.Transceiver
import java.util.UUID

enum class MicMode(val label: String) {
    PUSH_TO_TALK("Push to talk (sneak)"),
    OPEN("Open mic"),
    OFF("Receive only");

    fun next(): MicMode = entries[(ordinal + 1) % entries.size]
}

/**
 * A portable radio in someone's hand. It exists only while held; its settings live on the item, so it keeps them
 * when dropped, traded or stored. Position and the transmit flag are refreshed every couple of ticks on the main
 * thread and read by the audio and propagation code.
 */
class PortableRadio(
    override val id: String,
    val holder: UUID,
    @Volatile var holderName: String,
    worldId: UUID,
    frequencyKhz: Int,
    volume: Int,
    mode: MicMode,
    name: String,
) : Transceiver {
    @Volatile override var worldId: UUID = worldId
    @Volatile override var frequencyKhz: Int = frequencyKhz
    @Volatile override var volume: Int = volume
    @Volatile var mode: MicMode = mode
    @Volatile var name: String = name
    /** Eye position of the holder: where the signal leaves from. */
    @Volatile var x = 0.0
    @Volatile var y = 0.0
    @Volatile var z = 0.0
    /** True while the holder's voice goes out (sneaking in push-to-talk, always in open mic). */
    @Volatile var transmitting = false

    override val label: String get() = if (name == DEFAULT_NAME) "$holderName's portable radio" else name

    companion object {
        const val DEFAULT_NAME = "Portable Radio"
        const val ID_PREFIX = "p-"
    }
}
