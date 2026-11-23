package io.github.ysogg.radiotowers.antenna

import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.data.Radio
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.world.ChunkLoadEvent
import java.util.UUID
import kotlin.math.abs

/**
 * Re-reads a tower only when something may have changed it: a block placed, broken, blown up, pushed or changed
 * by an entity anywhere a tower could reach (its mast height, boom length and element width), or its chunk
 * loading. Scans run on the next tick, once the change has actually happened, and each tower is scanned at most
 * once per tick however many blocks changed around it.
 */
class TowerWatcher(private val plugin: RadioTowersPlugin) : Listener {
    private val dirty = HashSet<String>()
    private var flushQueued = false
    private val pendingLoads = HashSet<String>()

    /** Every wired tower, e.g. at startup and after a reload (antennas aren't saved, only re-read). */
    fun markAll() {
        for (radio in plugin.store.radios()) if (radio.cable != null) dirty += radio.id
        queueFlush()
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlace(event: BlockPlaceEvent) = changed(event.block.world, listOf(event.block))

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBreak(event: BlockBreakEvent) = changed(event.block.world, listOf(event.block))

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onEntityExplode(event: EntityExplodeEvent) = changed(event.entity.world, event.blockList())

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBlockExplode(event: BlockExplodeEvent) = changed(event.block.world, event.blockList())

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPistonExtend(event: BlockPistonExtendEvent) =
        changed(event.block.world, event.blocks + event.blocks.map { it.getRelative(event.direction) } + event.block)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPistonRetract(event: BlockPistonRetractEvent) =
        changed(event.block.world, event.blocks + event.blocks.map { it.getRelative(event.direction) } + event.block)

    /** Endermen, falling blocks, withers and the like. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onEntityChangeBlock(event: EntityChangeBlockEvent) = changed(event.block.world, listOf(event.block))

    /** A chunk coming back is the one time edits made without events (other plugins, world editors) get caught. */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onChunkLoad(event: ChunkLoadEvent) {
        val worldId = event.world.uid
        val cx = event.chunk.x; val cz = event.chunk.z
        var any = false
        for (radio in plugin.store.radios()) {
            val attach = radio.cable?.attach ?: continue
            if (radio.worldId == worldId && attach.x shr 4 == cx && attach.z shr 4 == cz && dirty.add(radio.id)) any = true
        }
        if (any) queueFlush()
    }

    private fun changed(world: World, blocks: Collection<Block>) {
        if (blocks.isEmpty()) return
        val worldId: UUID = world.uid
        val s = plugin.settings
        val across = s.yagiMaxBoom + AntennaScanner.MAX_HALF_WIDTH + 1
        val vertical = s.maxTowerHeight + AntennaScanner.MAX_HALF_WIDTH + 1
        var any = false
        for (radio in plugin.store.radios()) {
            val a = radio.cable?.attach ?: continue
            if (radio.worldId != worldId || radio.id in dirty) continue
            if (blocks.any { abs(it.x - a.x) <= across && abs(it.z - a.z) <= across && abs(it.y - a.y) <= vertical }) {
                dirty += radio.id
                any = true
            }
        }
        if (any) queueFlush()
    }

    private fun queueFlush() {
        if (flushQueued || dirty.isEmpty()) return
        flushQueued = true
        plugin.server.scheduler.runTask(plugin, Runnable { flush() })
    }

    private fun flush() {
        flushQueued = false
        if (!plugin.isEnabled) return
        val ids = dirty.toList()
        dirty.clear()
        var changed = false
        for (id in ids) {
            val radio = plugin.store.radio(id) ?: continue
            val attach = radio.cable?.attach ?: continue
            val world = radio.world() ?: continue
            val cx = attach.x shr 4; val cz = attach.z shr 4
            if (world.isChunkLoaded(cx, cz)) {
                if (rescan(radio, world)) changed = true
            } else if (pendingLoads.add(id)) {
                // Not loaded (e.g. at startup): load it once in the background to read the tower.
                world.getChunkAtAsync(cx, cz, false).whenComplete { chunk, _ ->
                    pendingLoads.remove(id)
                    if (chunk != null && plugin.isEnabled && rescan(radio, world)) plugin.requestPropagationUpdate()
                }
            }
        }
        if (changed) plugin.requestPropagationUpdate()
    }

    /** True if what we know about the antenna changed. */
    private fun rescan(radio: Radio, world: World): Boolean {
        val attach = radio.cable?.attach ?: return false
        val before = radio.antenna to radio.antennaProblem
        plugin.propagation.apply(radio, AntennaScanner.scan(world, attach, plugin.settings))
        return (radio.antenna to radio.antennaProblem) != before
    }
}
