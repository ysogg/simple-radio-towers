package io.github.ysogg.radiotowers.propagation

import org.bukkit.HeightMap
import org.bukkit.World
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** The tops of solid ground and of foliage for each column of one chunk. */
class ChunkHeights(val solid: IntArray, val foliage: IntArray, val madeAt: Long, val wasLoaded: Boolean)

/**
 * Heightmaps of the chunks radio paths cross, so line-of-sight checks never touch blocks and can run
 * for chunks nobody is near. Chunks that aren't loaded are read once (loaded in the background,
 * without generating new terrain) and kept until they load again, since nothing can change them meanwhile.
 */
class TerrainCache(private val plugin: JavaPlugin) {
    private val worlds = ConcurrentHashMap<UUID, ConcurrentHashMap<Long, ChunkHeights>>()
    private val loading = ConcurrentHashMap.newKeySet<String>()

    fun get(worldId: UUID, cx: Int, cz: Int): ChunkHeights? = worlds[worldId]?.get(key(cx, cz))

    /**
     * Makes sure the chunk's heights are fresh. Main thread only. Returns false when a background load had
     * to be started (or the budget for those ran out), so the caller knows the answer is provisional.
     */
    fun ensure(world: World, cx: Int, cz: Int, budget: IntArray): Boolean {
        val map = worlds.getOrPut(world.uid) { ConcurrentHashMap() }
        val k = key(cx, cz)
        val existing = map[k]
        val now = System.currentTimeMillis()
        if (world.isChunkLoaded(cx, cz)) {
            if (existing == null || now - existing.madeAt > REFRESH_MS || !existing.wasLoaded) {
                map[k] = read(world, cx, cz, now)
            }
            return true
        }
        if (existing != null) return true
        if (budget[0] <= 0) return false
        val loadKey = "${world.uid}:$k"
        if (!loading.add(loadKey)) return false
        budget[0]--
        world.getChunkAtAsync(cx, cz, false).whenComplete { chunk, _ ->
            loading.remove(loadKey)
            if (!plugin.isEnabled) return@whenComplete
            map[k] = if (chunk != null) read(world, cx, cz, System.currentTimeMillis()).let {
                ChunkHeights(it.solid, it.foliage, it.madeAt, wasLoaded = false)
            } else {
                // Never generated: open air as far as radio is concerned.
                val empty = IntArray(256) { world.minHeight - 1 }
                ChunkHeights(empty, empty, System.currentTimeMillis(), wasLoaded = false)
            }
        }
        trim(map)
        return false
    }

    private fun read(world: World, cx: Int, cz: Int, now: Long): ChunkHeights {
        val solid = IntArray(256)
        val foliage = IntArray(256)
        val bx = cx shl 4
        val bz = cz shl 4
        for (x in 0 until 16) for (z in 0 until 16) {
            val i = (x shl 4) or z
            solid[i] = world.getHighestBlockYAt(bx + x, bz + z, HeightMap.MOTION_BLOCKING_NO_LEAVES)
            foliage[i] = world.getHighestBlockYAt(bx + x, bz + z, HeightMap.MOTION_BLOCKING)
        }
        return ChunkHeights(solid, foliage, now, wasLoaded = true)
    }

    private fun trim(map: ConcurrentHashMap<Long, ChunkHeights>) {
        if (map.size <= MAX_CHUNKS_PER_WORLD) return
        map.entries.sortedBy { it.value.madeAt }.take(map.size - MAX_CHUNKS_PER_WORLD * 3 / 4).forEach { map.remove(it.key) }
    }

    fun clear() { worlds.clear() }

    companion object {
        private const val REFRESH_MS = 60_000L
        private const val MAX_CHUNKS_PER_WORLD = 20_000

        fun key(cx: Int, cz: Int): Long = (cx.toLong() shl 32) or (cz.toLong() and 0xffffffffL)
    }
}
