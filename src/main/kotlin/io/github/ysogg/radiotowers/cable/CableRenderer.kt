package io.github.ysogg.radiotowers.cable

import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.data.Radio
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.util.Transformation
import org.bukkit.util.Vector
import org.joml.AxisAngle4f
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.min

/**
 * Draws each coax run as a thin black line that sags between the radio and the mast, built from stretched
 * block displays. The lines are never saved and respawned on chunk load
 */
class CableRenderer(private val plugin: RadioTowersPlugin) {
    private class Segment(val from: Vector, val to: Vector, var entity: UUID? = null)

    private val cables = HashMap<String, List<Segment>>()

    /**
     * Main thread, every couple of seconds: respawn missing segments in loaded chunks, drop cables that are gone,
     * and remove stray segments (from an earlier session or a lost reference) in the chunks cables pass through.
     */
    fun tick() {
        val radios = plugin.store.radios().associateBy { it.id }
        cables.keys.filter { radios[it]?.cable == null }.forEach { remove(it) }
        val chunks = HashMap<World, HashSet<Long>>()
        for (radio in radios.values) {
            if (radio.cable == null) continue
            val world = radio.world() ?: continue
            val segments = cables.getOrPut(radio.id) { layout(radio) }
            for (seg in segments) {
                val cx = seg.from.blockX shr 4; val cz = seg.from.blockZ shr 4
                chunks.getOrPut(world) { HashSet() } += (cx.toLong() shl 32) or (cz.toLong() and 0xffffffffL)
                if (seg.entity?.let { world.getEntity(it) } != null) continue
                if (!world.isChunkLoaded(cx, cz)) continue
                seg.entity = spawn(world, seg)
            }
        }
        val live = cables.values.flatMapTo(HashSet()) { segs -> segs.mapNotNull { it.entity } }
        for ((world, keys) in chunks) {
            for (key in keys) {
                val cx = (key shr 32).toInt(); val cz = key.toInt()
                if (!world.isChunkLoaded(cx, cz)) continue
                world.getChunkAt(cx, cz).entities
                    .filter { it is BlockDisplay && TAG in it.scoreboardTags && it.uniqueId !in live }
                    .forEach { it.remove() }
            }
        }
    }

    /** Redraws one radio's cable now (after connecting it). */
    fun refresh(radio: Radio) {
        remove(radio.id)
        tick()
    }

    fun remove(radioId: String) {
        val segments = cables.remove(radioId) ?: return
        for (seg in segments) seg.entity?.let { plugin.server.getEntity(it)?.remove() }
    }

    fun removeAll() {
        cables.keys.toList().forEach { remove(it) }
    }

    /** Points along a sagging curve from the radio to the mast block. */
    private fun layout(radio: Radio): List<Segment> {
        val attach = radio.cable!!.attach
        val start = Vector(radio.pos.x + 0.5, radio.pos.y + 0.2, radio.pos.z + 0.5)
        val end = Vector(attach.x + 0.5, attach.y + 0.5, attach.z + 0.5)
        val span = end.clone().subtract(start)
        val horizontal = Vector(span.x, 0.0, span.z).length()
        val sag = min(0.15 + horizontal * 0.06, 2.5)
        val count = ceil(span.length() / SEGMENT_LENGTH).toInt().coerceIn(1, MAX_SEGMENTS)
        val points = (0..count).map { i ->
            val t = i.toDouble() / count
            start.clone().add(span.clone().multiply(t)).subtract(Vector(0.0, 4 * sag * t * (1 - t), 0.0))
        }
        return points.zipWithNext { a, b -> Segment(a, b) }
    }

    private fun spawn(world: World, seg: Segment): UUID? {
        val dir = seg.to.clone().subtract(seg.from)
        val length = dir.length().toFloat()
        if (length < 1e-3f) return null
        // Rotate the display's +Z axis onto the segment, stretch Z to the segment length, and centre the cross-section.
        val rotation = Quaternionf().rotationTo(Vector3f(0f, 0f, 1f), Vector3f(dir.x.toFloat(), dir.y.toFloat(), dir.z.toFloat()).normalize())
        val offset = Vector3f(-THICKNESS / 2, -THICKNESS / 2, 0f).rotate(rotation)
        val loc = Location(world, seg.from.x, seg.from.y, seg.from.z)
        val entity = world.spawn(loc, BlockDisplay::class.java) { d ->
            d.block = Material.BLACK_CONCRETE.createBlockData()
            d.transformation = Transformation(offset, rotation, Vector3f(THICKNESS, THICKNESS, length), Quaternionf(AxisAngle4f()))
            d.isPersistent = false
            d.viewRange = 0.6f
            d.brightness = Display.Brightness(4, 4)
            d.addScoreboardTag(TAG)
        }
        return entity.uniqueId
    }

    companion object {
        const val TAG = "srt_coax"
        private const val THICKNESS = 0.07f
        private const val SEGMENT_LENGTH = 1.0
        private const val MAX_SEGMENTS = 96
    }
}
