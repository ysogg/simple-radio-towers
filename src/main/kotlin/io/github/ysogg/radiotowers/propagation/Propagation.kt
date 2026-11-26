package io.github.ysogg.radiotowers.propagation

import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.antenna.Antenna
import io.github.ysogg.radiotowers.antenna.AntennaType
import io.github.ysogg.radiotowers.antenna.ScanResult
import io.github.ysogg.radiotowers.data.Radio
import io.github.ysogg.radiotowers.data.Transceiver
import io.github.ysogg.radiotowers.portable.PortableRadio
import org.bukkit.World
import java.util.PriorityQueue
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/** A radio as the propagation model sees it: where its signal leaves from and how far it carries. */
data class Station(
    val radioId: String,
    val worldId: UUID,
    val frequencyKhz: Int,
    val x: Double, val y: Double, val z: Double,
    /** This end's share of the link reach, in blocks, before gains and losses. */
    val term: Double,
    val antenna: Antenna?,
    val cableFactor: Double,
    /** Line-of-sight samples this close to the radiator are ignored (the tower itself is in the heightmap). */
    val skipRadius: Double,
)

/** One path a receiver hears: from [fromId] at [strength] (0..1), through the relay [via] when not heard directly. */
data class Link(val fromId: String, val strength: Double, val via: String? = null)

/** The breakdown shown to players. */
data class LinkReport(
    val strength: Double,
    val distance: Double,
    val reach: Double,
    val gainHere: Double,
    val gainThere: Double,
    val obstruction: Double,
    val provisional: Boolean,
)

/**
 * The link model, recomputed every few seconds on the main thread from each tower's last-scanned antenna:
 *
 * reach = (term(A) + term(B)) x gain(A toward B) x gain(B toward A) x cable(A) x cable(B) x obstruction x rain
 *
 * term = horizon-factor x sqrt(effective height), the radio-horizon rule; a mountain-top tower counts part of its
 * altitude above sea level. A dipole has gain 1 in every direction; a yagi has more gain ahead and less behind,
 * sharper with more elements. Obstruction is e^-(loss x blocks of ground/buildings/foliage on the straight path).
 * Rain is 1 - rain-loss while it's raining in the world, otherwise 1.
 * Signal strength is 1 - (distance / reach)^2, so links stay clean most of the way and fade near the edge.
 * Radios in relay mode pass on everything they hear; a relayed path's strength is the product of its hops.
 */
class Propagation(private val plugin: RadioTowersPlugin) {
    private val terrain = TerrainCache(plugin)
    private val settings get() = plugin.settings

    /** Receiver id -> what it hears. Swapped in whole so the audio thread always sees a consistent table. */
    @Volatile var routes: Map<String, List<Link>> = emptyMap()
        private set

    @Volatile var stations: Map<String, Station> = emptyMap()
        private set

    /** Works out every link from the antennas as last scanned (towers are re-read by [TowerWatcher] when they change). */
    fun update() {
        val radios = plugin.store.radios()
        val all = radios.mapNotNull { station(it) } + plugin.portableRadios.active().mapNotNull { station(it) }
        stations = all.associateBy { it.radioId }
        val relays = radios.filter { it.relay }.mapTo(HashSet()) { it.id }
        val budget = intArrayOf(settings.maxChunkLoadsPerUpdate)
        val table = HashMap<String, MutableList<Link>>()
        all.groupBy { it.worldId to it.frequencyKhz }.values.forEach { group ->
            if (group.size < 2) return@forEach
            val world = plugin.server.getWorld(group[0].worldId) ?: return@forEach
            val direct = HashMap<String, MutableList<Link>>()
            for (i in group.indices) for (j in i + 1 until group.size) {
                val a = group[i]; val b = group[j]
                val report = evaluate(world, a, b, budget) ?: continue
                if (report.strength <= 0.0) continue
                direct.getOrPut(b.radioId) { ArrayList() }.add(Link(a.radioId, report.strength))
                direct.getOrPut(a.radioId) { ArrayList() }.add(Link(b.radioId, report.strength))
            }
            if (group.none { it.radioId in relays }) table.putAll(direct)
            else group.forEach { relayRoutes(it.radioId, direct, relays, table) }
        }
        routes = table
    }

    /**
     * Adds to [table] the best path from [origin] to every station that hears it, directly or through relays.
     * Each hop multiplies the strength. Every receiver mixes each origin once, so relays on one frequency can't echo.
     */
    private fun relayRoutes(origin: String, direct: Map<String, List<Link>>, relays: Set<String>, table: HashMap<String, MutableList<Link>>) {
        val strength = hashMapOf(origin to 1.0)
        val via = HashMap<String, String>()
        val settled = HashSet<String>()
        val queue = PriorityQueue<Pair<String, Double>>(compareByDescending { it.second })
        queue += origin to 1.0
        while (true) {
            val (node, s) = queue.poll() ?: break
            if (!settled.add(node)) continue
            if (node != origin) {
                table.getOrPut(node) { ArrayList() }.add(Link(origin, s, via[node]))
                if (node !in relays) continue
            }
            for (link in direct[node].orEmpty()) {
                val next = link.fromId
                val ns = s * link.strength
                if (next in settled || ns <= (strength[next] ?: 0.0)) continue
                strength[next] = ns
                if (node == origin) via.remove(next) else via[next] = node
                queue += next to ns
            }
        }
    }

    fun clear() {
        terrain.clear()
        routes = emptyMap()
        stations = emptyMap()
    }

    /** The link between two radios or portable radios regardless of what they're tuned to (for the menus and for scanning). */
    fun report(here: Transceiver, there: Transceiver): LinkReport? {
        if (here.worldId != there.worldId || here.id == there.id) return null
        val world = plugin.server.getWorld(here.worldId) ?: return null
        val a = stationOf(here) ?: return null
        val b = stationOf(there) ?: return null
        return evaluate(world, b, a, intArrayOf(settings.maxChunkLoadsPerUpdate))
    }

    fun stationOf(t: Transceiver): Station? = when (t) {
        is Radio -> station(t)
        is PortableRadio -> station(t)
        else -> null
    }

    /** A portable radio: a short omnidirectional aerial at the holder's eyes, with the same hill-top bonus as towers. */
    fun station(portableRadio: PortableRadio): Station? {
        val world = plugin.server.getWorld(portableRadio.worldId) ?: return null
        val elevation = max(0.0, portableRadio.y - world.seaLevel) * settings.elevationWeight
        return Station(
            radioId = portableRadio.id, worldId = portableRadio.worldId, frequencyKhz = portableRadio.frequencyKhz,
            x = portableRadio.x, y = portableRadio.y, z = portableRadio.z,
            term = settings.horizonFactor * sqrt(settings.portableRadioAntennaHeight + elevation),
            antenna = null,
            cableFactor = 1.0,
            skipRadius = 1.0,
        )
    }

    fun station(radio: Radio): Station? {
        val antenna = radio.antenna
        val cableFactor = if (radio.cable != null) (1.0 - radio.cableLength() * settings.cableLossPerBlock).coerceIn(0.3, 1.0) else 1.0
        return if (antenna != null) {
            val world = radio.world() ?: return null
            val elevation = max(0, antenna.base.y - world.seaLevel) * settings.elevationWeight
            val effHeight = antenna.height + elevation
            Station(
                radioId = radio.id, worldId = radio.worldId, frequencyKhz = radio.frequencyKhz,
                x = antenna.radiatorX, y = antenna.radiatorY, z = antenna.radiatorZ,
                term = settings.horizonFactor * sqrt(effHeight),
                antenna = antenna,
                cableFactor = cableFactor,
                skipRadius = if (antenna.type == AntennaType.YAGI) antenna.boomLength / 2.0 + 2.0 else 2.0,
            )
        } else {
            Station(
                radioId = radio.id, worldId = radio.worldId, frequencyKhz = radio.frequencyKhz,
                x = radio.pos.x + 0.5, y = radio.pos.y + 0.5, z = radio.pos.z + 0.5,
                term = settings.noAntennaReach,
                antenna = null,
                cableFactor = 1.0,
                skipRadius = 1.5,
            )
        }
    }

    /** Link from [from] heard at [to]. Symmetric, but the gains are reported from [to]'s side. */
    private fun evaluate(world: World, from: Station, to: Station, budget: IntArray): LinkReport? {
        val dx = to.x - from.x; val dy = to.y - from.y; val dz = to.z - from.z
        val distance = sqrt(dx * dx + dy * dy + dz * dz)
        val gainFrom = gain(from.antenna, dx, dz)
        val gainTo = gain(to.antenna, -dx, -dz)
        val rain = if (world.hasStorm()) 1.0 - settings.rainLoss else 1.0
        val unobstructed = (from.term + to.term) * gainFrom * gainTo * from.cableFactor * to.cableFactor * rain
        if (unobstructed <= 0.0) return null
        if (distance >= unobstructed) return LinkReport(0.0, distance, unobstructed, gainTo, gainFrom, 1.0, false)
        val (obstruction, provisional) = lineOfSight(world, from, to, budget)
        val reach = unobstructed * obstruction
        val strength = if (distance >= reach) 0.0 else 1.0 - (distance / reach).pow(2)
        return LinkReport(strength, distance, reach, gainTo, gainFrom, obstruction, provisional)
    }

    /**
     * Antenna gain toward the horizontal direction (dx, dz). A yagi with directors beams forward, more sharply with
     * more elements and a longer boom; one without directors is a weak antenna that hears only along its boom.
     */
    fun gain(antenna: Antenna?, dx: Double, dz: Double): Double {
        if (antenna == null || antenna.type != AntennaType.YAGI) return 1.0
        val facing = antenna.facing ?: return 1.0
        if (dx * dx + dz * dz < 1e-6) return 1.0
        val off = atan2(dz, dx) - atan2(facing.modZ.toDouble(), facing.modX.toDouble())
        if (!antenna.beams) return settings.yagiNoDirectorGain * abs(cos(off)).pow(1.5)
        var front = 1.0 + settings.yagiGainPerElement * antenna.elements
        if (antenna.tapered) front *= 1.0 + settings.yagiTaperBonus
        val back = settings.yagiBackGain
        val sharpness = 1.5 + 0.5 * antenna.elements + 0.1 * antenna.boomLength
        val lobe = ((1.0 + cos(off)) / 2.0).pow(sharpness)
        return back + (front - back) * lobe
    }

    /** Walks the straight path one block at a time, counting ground, buildings and foliage it passes through. */
    private fun lineOfSight(world: World, a: Station, b: Station, budget: IntArray): Pair<Double, Boolean> {
        val dx = b.x - a.x; val dy = b.y - a.y; val dz = b.z - a.z
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        val steps = length.toInt()
        if (steps < 2) return 1.0 to false
        var solid = 0
        var foliage = 0
        var provisional = false
        var lastChunk = Long.MIN_VALUE
        var heights: ChunkHeights? = null
        for (s in 1 until steps) {
            val t = s / length
            val x = a.x + dx * t; val y = a.y + dy * t; val z = a.z + dz * t
            val hA = horizontal(x - a.x, z - a.z)
            val hB = horizontal(x - b.x, z - b.z)
            if (hA < a.skipRadius || hB < b.skipRadius) continue
            val bx = floor(x).toInt(); val bz = floor(z).toInt()
            val cx = bx shr 4; val cz = bz shr 4
            val ck = TerrainCache.key(cx, cz)
            if (ck != lastChunk) {
                lastChunk = ck
                if (!terrain.ensure(world, cx, cz, budget)) provisional = true
                heights = terrain.get(world.uid, cx, cz)
            }
            val h = heights ?: continue
            val i = ((bx and 15) shl 4) or (bz and 15)
            val by = floor(y).toInt()
            if (by <= h.solid[i]) solid++ else if (by <= h.foliage[i]) foliage++
        }
        val loss = solid * settings.obstructionLossPerBlock + foliage * settings.foliageLossPerBlock
        return exp(-loss) to provisional
    }

    private fun horizontal(dx: Double, dz: Double) = sqrt(dx * dx + dz * dz)

    fun apply(radio: Radio, result: ScanResult) {
        when (result) {
            is ScanResult.Found -> { radio.antenna = result.antenna; radio.antennaProblem = null }
            is ScanResult.Problem -> { radio.antenna = null; radio.antennaProblem = result.message }
        }
    }
}
