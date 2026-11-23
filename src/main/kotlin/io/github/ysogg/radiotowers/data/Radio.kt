package io.github.ysogg.radiotowers.data

import io.github.ysogg.radiotowers.antenna.Antenna
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.block.Block
import java.util.UUID
import kotlin.math.sqrt

data class BlockPos(val x: Int, val y: Int, val z: Int) {
    fun distance(o: BlockPos): Double {
        val dx = (x - o.x).toDouble(); val dy = (y - o.y).toDouble(); val dz = (z - o.z).toDouble()
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    override fun toString() = "$x, $y, $z"

    companion object {
        fun of(block: Block) = BlockPos(block.x, block.y, block.z)
    }
}

/** A coax run from a radio to one block of an antenna mast. */
data class Cable(val attach: BlockPos)

/**
 * Anything that sends and receives on a frequency: a placed [Radio] or a handheld portable radio.
 * Fields are read from the audio thread, so implementations keep them volatile.
 */
interface Transceiver {
    val id: String
    val worldId: UUID
    val frequencyKhz: Int
    /** Speaker volume in percent (0..200). */
    val volume: Int
    /** What other players see in signal lists and scans. */
    val label: String
}

/** One media entry a radio will play; [query] is what lavaplayer loads (a URL or a "ytsearch:" query). */
data class QueuedMedia(val query: String, val title: String, val fallback: String? = null)

/**
 * A placed radio. Fields the audio thread reads are volatile; every change happens on the main thread.
 */
class Radio(
    override val id: String,
    override val worldId: UUID,
    val pos: BlockPos,
    val owner: UUID,
    var ownerName: String,
    var name: String,
    frequencyKhz: Int,
    micOn: Boolean,
    volume: Int,
    val createdAt: Long,
) : Transceiver {
    @Volatile override var frequencyKhz: Int = frequencyKhz
    @Volatile var micOn: Boolean = micOn
    @Volatile override var volume: Int = volume
    override val label: String get() = name
    @Volatile var cable: Cable? = null
    /** The antenna the cable leads to, as last scanned; null when there is no cable or no valid antenna. */
    @Volatile var antenna: Antenna? = null
    /** Why the antenna is not usable, for the menu; null when it is fine or there is no cable. */
    @Volatile var antennaProblem: String? = null
    @Volatile var loopMedia: Boolean = false
    /** Retransmits everything it receives on its frequency. */
    @Volatile var relay: Boolean = false

    fun world(): World? = Bukkit.getWorld(worldId)

    fun block(): Block? = world()?.getBlockAt(pos.x, pos.y, pos.z)

    fun cableLength(): Double {
        val c = cable ?: return 0.0
        return pos.distance(c.attach)
    }

    fun coords() = pos.toString()
}
