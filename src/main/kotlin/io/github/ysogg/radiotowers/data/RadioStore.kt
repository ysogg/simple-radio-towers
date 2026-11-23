package io.github.ysogg.radiotowers.data

import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Radios, kept in memory and written to radios.yml. Mutations happen on the main thread; the audio thread only reads.
 * Media queues are saved too (the media service supplies them at save time) so stations resume after a restart.
 */
class RadioStore(private val plugin: JavaPlugin) {
    private val file = File(plugin.dataFolder, "radios.yml")
    private val radios = ConcurrentHashMap<String, Radio>()
    private val byBlock = ConcurrentHashMap<String, String>()
    private val byAttach = ConcurrentHashMap<String, String>()
    private val saveQueued = AtomicBoolean(false)

    /** Filled by the media service: the queue (current item first) of a radio, for saving. */
    var queueSnapshot: (Radio) -> List<QueuedMedia> = { emptyList() }
    /** Queues read from disk, picked up by the media service once it's running. */
    val loadedQueues = HashMap<String, List<QueuedMedia>>()

    fun radio(id: String): Radio? = radios[id]

    fun radios(): Collection<Radio> = radios.values

    fun radioAt(worldId: UUID, x: Int, y: Int, z: Int): Radio? = byBlock[key(worldId, x, y, z)]?.let { radios[it] }

    /** The radio whose cable is clipped onto this block, if any. */
    fun radioAttachedAt(worldId: UUID, x: Int, y: Int, z: Int): Radio? = byAttach[key(worldId, x, y, z)]?.let { radios[it] }

    fun ownedBy(owner: UUID): List<Radio> = radios.values.filter { it.owner == owner }

    fun add(radio: Radio) {
        radios[radio.id] = radio
        byBlock[key(radio.worldId, radio.pos)] = radio.id
        radio.cable?.let { byAttach[key(radio.worldId, it.attach)] = radio.id }
        markDirty()
    }

    fun remove(id: String): Radio? {
        val radio = radios.remove(id) ?: return null
        byBlock.remove(key(radio.worldId, radio.pos))
        radio.cable?.let { byAttach.remove(key(radio.worldId, it.attach)) }
        markDirty()
        return radio
    }

    fun setCable(radio: Radio, cable: Cable?) {
        radio.cable?.let { byAttach.remove(key(radio.worldId, it.attach)) }
        radio.cable = cable
        cable?.let { byAttach[key(radio.worldId, it.attach)] = radio.id }
        if (cable == null) { radio.antenna = null; radio.antennaProblem = null }
        markDirty()
    }

    fun newId(): String {
        while (true) {
            val id = buildString { repeat(6) { append(ID_ALPHABET[random.nextInt(ID_ALPHABET.length)]) } }
            if (!radios.containsKey(id)) return id
        }
    }

    fun load(defaultFrequency: Int, clampFrequency: (Int) -> Int) {
        radios.clear(); byBlock.clear(); byAttach.clear(); loadedQueues.clear()
        if (!file.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(file)
        val section = yaml.getConfigurationSection("radios") ?: return
        for (id in section.getKeys(false)) {
            val s = section.getConfigurationSection(id) ?: continue
            runCatching {
                val radio = Radio(
                    id = id,
                    worldId = UUID.fromString(s.getString("world")),
                    pos = BlockPos(s.getInt("x"), s.getInt("y"), s.getInt("z")),
                    owner = UUID.fromString(s.getString("owner")),
                    ownerName = s.getString("owner-name", "?")!!,
                    name = s.getString("name", "Radio")!!,
                    frequencyKhz = clampFrequency(s.getInt("frequency-khz", defaultFrequency)),
                    micOn = s.getBoolean("mic"),
                    volume = s.getInt("volume", 100).coerceIn(0, 200),
                    createdAt = s.getLong("created"),
                )
                radio.loopMedia = s.getBoolean("loop")
                radio.relay = s.getBoolean("relay")
                s.getConfigurationSection("cable")?.let { c -> radio.cable = Cable(BlockPos(c.getInt("x"), c.getInt("y"), c.getInt("z"))) }
                val queue = s.getMapList("queue").mapNotNull { m ->
                    val q = m["query"] as? String ?: return@mapNotNull null
                    QueuedMedia(q, m["title"] as? String ?: q, m["fallback"] as? String)
                }
                if (queue.isNotEmpty()) loadedQueues[id] = queue
                radio
            }.onSuccess { add(it) }
                .onFailure { plugin.logger.warning("Skipping broken radio entry '$id': ${it.message}") }
        }
        saveQueued.set(false)
    }

    /** Queues a save for the next tick so a burst of changes writes once. */
    fun markDirty() {
        if (!plugin.isEnabled) return
        if (saveQueued.compareAndSet(false, true)) {
            Bukkit.getScheduler().runTask(plugin, Runnable { saveNow(async = true) })
        }
    }

    fun saveNow(async: Boolean) {
        saveQueued.set(false)
        val yaml = YamlConfiguration()
        radios.values.sortedBy { it.createdAt }.forEach { r ->
            val p = "radios.${r.id}"
            yaml.set("$p.name", r.name)
            yaml.set("$p.owner", r.owner.toString())
            yaml.set("$p.owner-name", r.ownerName)
            yaml.set("$p.world", r.worldId.toString())
            yaml.set("$p.x", r.pos.x); yaml.set("$p.y", r.pos.y); yaml.set("$p.z", r.pos.z)
            yaml.set("$p.frequency-khz", r.frequencyKhz)
            yaml.set("$p.mic", r.micOn)
            yaml.set("$p.volume", r.volume)
            yaml.set("$p.loop", r.loopMedia)
            yaml.set("$p.relay", r.relay)
            yaml.set("$p.created", r.createdAt)
            r.cable?.let { c ->
                yaml.set("$p.cable.x", c.attach.x); yaml.set("$p.cable.y", c.attach.y); yaml.set("$p.cable.z", c.attach.z)
            }
            val queue = runCatching { queueSnapshot(r) }.getOrDefault(emptyList())
            if (queue.isNotEmpty()) {
                yaml.set("$p.queue", queue.map { q ->
                    buildMap { put("query", q.query); put("title", q.title); q.fallback?.let { put("fallback", it) } }
                })
            }
        }
        val text = yaml.saveToString()
        val write = Runnable { synchronized(this) { writeAtomically(text) } }
        if (async && plugin.isEnabled) Bukkit.getScheduler().runTaskAsynchronously(plugin, write) else write.run()
    }

    private fun writeAtomically(text: String) {
        try {
            file.parentFile.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            runCatching { file.writeText(text) }
                .onFailure { plugin.logger.severe("Could not save ${file.name}: ${it.message}") }
        }
    }

    companion object {
        private val random = SecureRandom()
        private const val ID_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"

        fun key(world: UUID, x: Int, y: Int, z: Int) = "$world:$x:$y:$z"
        fun key(world: UUID, p: BlockPos) = key(world, p.x, p.y, p.z)
    }
}
