package io.github.ysogg.radiotowers.antenna

import io.github.ysogg.radiotowers.Settings
import io.github.ysogg.radiotowers.data.BlockPos
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Directional
import kotlin.math.abs

enum class AntennaType(val label: String) {
    DIPOLE("Vertical dipole"),
    YAGI("Yagi"),
}

/** How a yagi's boom sits on the mast: hanging off one side (`#====`) or with the mast through it (`==#==`). */
enum class YagiMount(val label: String) {
    END("end-mounted"),
    CENTER("center-mounted"),
}

/**
 * [height] is the mast up to the antenna; [radiatorX/Y/Z] is where the signal is considered to leave from
 */
data class Antenna(
    val type: AntennaType,
    val base: BlockPos,
    val height: Int,
    val radiatorX: Double,
    val radiatorY: Double,
    val radiatorZ: Double,
    /** Which way a yagi beams; for a yagi without directors, one end of the line it hears along. Null for a dipole. */
    val facing: BlockFace?,
    /** Crosswise elements on a yagi's boom (reflector, driven element and directors). */
    val elements: Int,
    val directors: Int = 0,
    /** Elements get steadily shorter toward the front, as on a real yagi. */
    val tapered: Boolean = false,
    /** Blocks of boom the elements span (the whole boom when there are no elements). */
    val boomLength: Int = 0,
    val mount: YagiMount? = null,
) {
    /** A yagi with directors beams forward; one without only hears along its boom, front and back alike. */
    val beams: Boolean get() = type == AntennaType.YAGI && directors > 0

    fun describe(): String = when {
        type == AntennaType.DIPOLE -> "${type.label}, $height blocks tall"
        beams -> "${type.label} ($elements elements, ${mount?.label}${if (tapered) "" else ", untapered"}) " +
            "facing ${facing?.name?.lowercase() ?: "?"}, $height blocks tall"
        else -> "${type.label} without directors (${axisLabel()} only), $height blocks tall"
    }

    fun axisLabel(): String = when (facing) {
        BlockFace.NORTH, BlockFace.SOUTH -> "north-south"
        else -> "east-west"
    }
}

sealed interface ScanResult {
    data class Found(val antenna: Antenna) : ScanResult
    data class Problem(val message: String) : ScanResult
}

/**
 * Recognises towers built from ordinary blocks:
 *  - the mast is a vertical column of bars or chains (iron or copper, any oxidation), walls or fences,
 *  - a vertical dipole is two upright lightning rods on top of the mast,
 *  - a yagi is a horizontal boom of mast blocks on the mast, either hanging off one side (`#=====`) or with the
 *    mast through it (`==#==`), carrying crosswise lightning-rod elements (flat or upright, the same number of rods
 *    each side of the boom). The widest element is the reflector at the back; the rest get shorter toward the
 *    front, and it beams toward the short end. Fewer than [Settings.yagiMinElements] elements means no
 *    directors: it gains nothing forward and only hears along its boom, front and back.
 */
object AntennaScanner {
    private val AXES = listOf(BlockFace.EAST, BlockFace.SOUTH)
    /** Widest a yagi element is counted, in rods each side of the boom (also how far upright elements reach). */
    const val MAX_HALF_WIDTH = 8

    fun isMast(type: Material): Boolean {
        val n = type.name
        return type.isBlock && (n.endsWith("_BARS") || n == "CHAIN" || n.endsWith("_CHAIN") || Tag.WALLS.isTagged(type) || Tag.FENCES.isTagged(type))
    }

    fun isRod(type: Material): Boolean = type.isBlock && type.name.endsWith("LIGHTNING_ROD")

    /** Blocks a coax cable may be clipped onto. */
    fun isAttachable(block: Block): Boolean = isMast(block.type) || isVerticalRod(block)

    private fun rodFacing(block: Block): BlockFace? =
        if (isRod(block.type)) (block.blockData as? Directional)?.facing else null

    private fun isVerticalRod(block: Block): Boolean {
        val f = rodFacing(block) ?: return false
        return f == BlockFace.UP || f == BlockFace.DOWN
    }

    private fun isColumnBlock(block: Block) = isMast(block.type) || isVerticalRod(block)

    private fun rodAlong(block: Block, axis: BlockFace): Boolean {
        val f = rodFacing(block) ?: return false
        return f == axis || f == axis.oppositeFace
    }

    /** Boom blocks: mast blocks, or a lightning rod lying along the boom. */
    private fun isBoomBlock(block: Block, axis: BlockFace) = isMast(block.type) || rodAlong(block, axis)

    private class Element(val offset: Int, val half: Int)

    /** A yagi candidate found at one mast level along one axis; [problem] set if it was built wrong. */
    private class Candidate(val antenna: Antenna?, val problem: String?, val elements: Int)

    fun scan(world: World, attach: BlockPos, settings: Settings): ScanResult {
        val start = world.getBlockAt(attach.x, attach.y, attach.z)
        if (!isColumnBlock(start)) return ScanResult.Problem("The cable's end is no longer on a mast.")

        val minY = world.minHeight
        val maxY = world.maxHeight - 1
        var bottom = attach.y
        while (bottom - 1 >= minY && attach.y - bottom < settings.maxTowerHeight && isColumnBlock(world.getBlockAt(attach.x, bottom - 1, attach.z))) bottom--
        var top = attach.y
        while (top + 1 <= maxY && top - bottom < settings.maxTowerHeight && isColumnBlock(world.getBlockAt(attach.x, top + 1, attach.z))) top++

        // Upright rods stacked on the top of the column.
        var rodsOnTop = 0
        while (top - rodsOnTop >= bottom && isVerticalRod(world.getBlockAt(attach.x, top - rodsOnTop, attach.z))) rodsOnTop++
        val mastTop = top - rodsOnTop
        if (mastTop < bottom) return ScanResult.Problem("There is no mast: build a column of bars, chains, walls or fences first.")

        val base = BlockPos(attach.x, bottom, attach.z)

        // Look for a yagi boom at every mast level, highest first. A boom carrying elements can sit anywhere on the
        // mast (the mast may carry on above it); a bare boom only counts on the top block.
        var directional: Candidate? = null
        var problem: String? = null
        var plain: Candidate? = null
        for (level in mastTop downTo bottom) {
            for (axis in AXES) {
                val c = boom(world, attach, level, axis, level == mastTop, bottom, base, settings) ?: continue
                when {
                    c.problem != null -> if (problem == null) problem = c.problem
                    c.antenna!!.beams -> if (directional == null || c.elements > directional.elements) directional = c
                    else -> if (plain == null || c.elements > plain.elements) plain = c
                }
            }
            if (directional != null) break
        }

        directional?.antenna?.let { return ScanResult.Found(it) }
        if (rodsOnTop >= 2) {
            return ScanResult.Found(
                Antenna(
                    type = AntennaType.DIPOLE,
                    base = base,
                    height = top - bottom + 1,
                    radiatorX = attach.x + 0.5,
                    radiatorY = top + 0.5,
                    radiatorZ = attach.z + 0.5,
                    facing = null,
                    elements = 2,
                )
            )
        }
        problem?.let { return ScanResult.Problem(it) }
        plain?.antenna?.let { return ScanResult.Found(it) }
        if (rodsOnTop == 1) return ScanResult.Problem("Half a dipole: put a second lightning rod on top of the first.")
        return ScanResult.Problem(
            "The mast has no antenna: put two lightning rods on top (dipole), or a boom of mast blocks across the mast " +
                "with ${settings.yagiMinElements}+ crosswise lightning-rod elements, shortest at the front (yagi)."
        )
    }

    private fun boom(
        world: World, attach: BlockPos, level: Int, axis: BlockFace, isTop: Boolean,
        bottom: Int, base: BlockPos, settings: Settings,
    ): Candidate? {
        fun at(offset: Int, dx: Int = 0, dy: Int = 0, dz: Int = 0) =
            world.getBlockAt(attach.x + axis.modX * offset + dx, level + dy, attach.z + axis.modZ * offset + dz)

        var pos = 0
        while (pos < settings.yagiMaxBoom && isBoomBlock(at(pos + 1), axis)) pos++
        var neg = 0
        while (neg < settings.yagiMaxBoom && isBoomBlock(at(-(neg + 1)), axis)) neg++
        if (pos + neg == 0) return null

        // Crosswise elements along the boom (including on the mast itself, for a center mount).
        val perp = if (axis == BlockFace.EAST) BlockFace.SOUTH else BlockFace.EAST
        val elements = ArrayList<Element>()
        for (o in -neg..pos) {
            fun count(step: (Int) -> Block, ok: (Block) -> Boolean): Int {
                var k = 0
                while (k < MAX_HALF_WIDTH && ok(step(k + 1))) k++
                return k
            }
            var a = count({ at(o, perp.modX * it, 0, perp.modZ * it) }) { rodAlong(it, perp) }
            var b = count({ at(o, -perp.modX * it, 0, -perp.modZ * it) }) { rodAlong(it, perp) }
            if (a + b == 0 && o != 0) {
                // Upright elements: rods standing above and hanging below the boom.
                a = count({ at(o, 0, it, 0) }) { isVerticalRod(it) }
                b = count({ at(o, 0, -it, 0) }) { isVerticalRod(it) }
            }
            if (a + b == 0) continue
            if (a != b) {
                val where = if (o == 0) "on the mast" else "${abs(o)} block${if (abs(o) == 1) "" else "s"} ${(if (o > 0) axis else axis.oppositeFace).name.lowercase()} of the mast"
                return Candidate(null, "The yagi element $where is lopsided ($a rods one side, $b the other): give it the same on both sides of the boom.", 0)
            }
            elements += Element(o, a)
        }
        if (elements.isEmpty() && !isTop) return null

        val mount = if (pos > 0 && neg > 0) YagiMount.CENTER else YagiMount.END
        val n = elements.size.coerceAtMost(settings.yagiMaxElements)
        val first = elements.firstOrNull()?.offset ?: -neg
        val last = elements.lastOrNull()?.offset ?: pos
        val mid = (first + last) / 2.0
        fun antenna(facing: BlockFace, directors: Int, tapered: Boolean) = Antenna(
            type = AntennaType.YAGI,
            base = base,
            height = level - bottom + 1,
            radiatorX = attach.x + 0.5 + axis.modX * mid,
            radiatorY = level + 0.5,
            radiatorZ = attach.z + 0.5 + axis.modZ * mid,
            facing = facing,
            elements = n,
            directors = directors,
            tapered = tapered,
            boomLength = last - first + 1,
            mount = mount,
        )

        if (elements.size < settings.yagiMinElements) return Candidate(antenna(axis, 0, false), null, elements.size)

        // Elements listed from the boom's west/north end to its east/south end.
        val halves = elements.map { it.half }
        val shrinking = halves.zipWithNext().all { (x, y) -> y <= x }
        val growing = halves.zipWithNext().all { (x, y) -> y >= x }
        val directors = n - 2
        return when {
            shrinking && growing -> when {
                mount == YagiMount.END -> Candidate(antenna(if (pos > 0) axis else axis.oppositeFace, directors, false), null, n)
                else -> Candidate(null, "Every element on this center-mounted yagi is the same width, so it can't tell which way to point: make them get shorter toward the front, with the widest (the reflector) at the back.", 0)
            }
            shrinking -> Candidate(antenna(axis, directors, true), null, n)
            growing -> Candidate(antenna(axis.oppositeFace, directors, true), null, n)
            else -> Candidate(
                null,
                "The yagi's elements should get steadily shorter from the back to the front. From " +
                    "${axis.oppositeFace.name.lowercase()} to ${axis.name.lowercase()} they are ${halves.joinToString(", ") { (it * 2).toString() }} rods wide.",
                0,
            )
        }
    }
}
