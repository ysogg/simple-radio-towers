package io.github.ysogg.radiotowers

import io.github.ysogg.radiotowers.antenna.AntennaScanner
import io.github.ysogg.radiotowers.antenna.ScanResult
import io.github.ysogg.radiotowers.data.BlockPos
import io.github.ysogg.radiotowers.data.Cable
import io.github.ysogg.radiotowers.data.Radio
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.util.BlockIterator
import java.util.UUID
import kotlin.math.roundToInt

/** Placing, removing, tuning and wiring radios: the rules, shared by the listener, the menu and the command. */
class RadioService(private val plugin: RadioTowersPlugin) {
    private val store get() = plugin.store
    private val settings get() = plugin.settings

    fun isAdmin(p: Player) = p.hasPermission(PERM_ADMIN)

    fun canConfigure(p: Player, radio: Radio) = !settings.onlyOwnerCanConfigure || radio.owner == p.uniqueId || isAdmin(p)

    fun canBreak(p: Player, radio: Radio) = !settings.onlyOwnerCanBreak || radio.owner == p.uniqueId || isAdmin(p)

    fun radioAt(block: Block): Radio? = store.radioAt(block.world.uid, block.x, block.y, block.z)

    /** The radio the player is looking at (within 6 blocks), else the last one they used. */
    fun target(p: Player): Radio? {
        lookedAt(p)?.let { lastUsed[p.uniqueId] = it.id; return it }
        return lastUsed[p.uniqueId]?.let { store.radio(it) }
    }

    // Walks blocks instead of ray tracing: Cardboard's block ray trace throws.
    private fun lookedAt(p: Player): Radio? {
        val blocks = BlockIterator(p, 6)
        while (blocks.hasNext()) {
            val b = blocks.next()
            radioAt(b)?.let { return it }
            if (b.type.isSolid) return null
        }
        return null
    }

    private val lastUsed = HashMap<UUID, String>()

    fun markUsed(p: Player, radio: Radio) { lastUsed[p.uniqueId] = radio.id }

    fun place(p: Player, block: Block, itemName: String, frequency: Int?): Radio? {
        if (settings.maxRadiosPerPlayer > 0 && !isAdmin(p) && store.ownedBy(p.uniqueId).size >= settings.maxRadiosPerPlayer) {
            Text.error(p, "You already have ${settings.maxRadiosPerPlayer} radios.")
            return null
        }
        val radio = Radio(
            id = store.newId(),
            worldId = block.world.uid,
            pos = BlockPos.of(block),
            owner = p.uniqueId,
            ownerName = p.name,
            name = itemName.ifBlank { "Radio" },
            frequencyKhz = settings.clampFrequency(frequency ?: settings.defaultFrequencyKhz),
            micOn = settings.micDefaultOn,
            volume = settings.defaultVolume,
            createdAt = System.currentTimeMillis(),
        )
        store.add(radio)
        markUsed(p, radio)
        return radio
    }

    /** Forgets a radio and everything attached to it. Returns the items it should drop. */
    fun remove(radio: Radio): List<ItemStack> {
        val drops = ArrayList<ItemStack>()
        drops += plugin.items.radio(radio.name, radio.frequencyKhz)
        if (radio.cable != null) drops += plugin.items.coax(1)
        plugin.cables.remove(radio.id)
        plugin.media.forget(radio.id)
        plugin.audio.forget(radio.id)
        store.remove(radio.id)
        return drops
    }

    fun setFrequency(radio: Radio, khz: Int) {
        radio.frequencyKhz = settings.clampFrequency(khz)
        store.markDirty()
        plugin.propagation.update()
    }

    fun setMic(radio: Radio, on: Boolean) { radio.micOn = on; store.markDirty() }

    fun setVolume(radio: Radio, volume: Int) { radio.volume = volume.coerceIn(0, 200); store.markDirty() }

    fun setRelay(radio: Radio, on: Boolean) {
        radio.relay = on
        store.markDirty()
        plugin.propagation.update()
    }

    // ---- coax ----

    /** What a player holding a coax cable has clicked first: a radio, or a mast block. */
    sealed interface Pending {
        val expires: Long
        data class FromRadio(val radioId: String, override val expires: Long) : Pending
        data class FromMast(val world: UUID, val pos: BlockPos, override val expires: Long) : Pending
    }

    private val pending = HashMap<UUID, Pending>()

    fun pendingFor(p: Player): Pending? = pending[p.uniqueId]?.takeIf { it.expires > System.currentTimeMillis() }

    fun clearPending(p: Player) { pending.remove(p.uniqueId) }

    fun startFromRadio(p: Player, radio: Radio) {
        pending[p.uniqueId] = Pending.FromRadio(radio.id, System.currentTimeMillis() + 60_000)
        Text.info(p, "Coax clipped to \"${radio.name}\". Now right-click the mast (bars, chain, wall, fence or a lightning rod of the tower).")
    }

    fun startFromMast(p: Player, block: Block) {
        pending[p.uniqueId] = Pending.FromMast(block.world.uid, BlockPos.of(block), System.currentTimeMillis() + 60_000)
        Text.info(p, "Coax clipped to the mast. Now right-click the radio.")
    }

    /** Runs the cable from [radio] to the mast block [mast]. Returns true when connected. */
    fun connect(p: Player, radio: Radio, mast: Block): Boolean {
        clearPending(p)
        if (!canConfigure(p, radio)) { Text.error(p, "Only ${radio.ownerName} can wire this radio."); return false }
        if (mast.world.uid != radio.worldId) { Text.error(p, "The radio and the tower are in different worlds."); return false }
        if (!AntennaScanner.isAttachable(mast)) { Text.error(p, "Clip the coax to the mast: bars, a chain, a wall, a fence or an upright lightning rod."); return false }
        val attach = BlockPos.of(mast)
        val length = radio.pos.distance(attach).roundToInt()
        if (length > settings.cableMaxLength) {
            Text.error(p, "That's $length blocks; a coax run can be at most ${"%.0f".format(settings.cableMaxLength)}. Move the radio closer to the tower.")
            return false
        }
        store.radioAttachedAt(radio.worldId, attach.x, attach.y, attach.z)?.takeIf { it.id != radio.id }?.let {
            Text.error(p, "\"${it.name}\" is already wired to that block; clip onto another block of the mast.")
            return false
        }
        val hadCable = radio.cable != null
        store.setCable(radio, Cable(attach))
        if (!hadCable && p.gameMode != GameMode.CREATIVE) {
            val hand = p.inventory.itemInMainHand
            if (plugin.items.isCoax(hand)) hand.amount -= 1
        }
        if (hadCable) Text.info(p, "Moved the cable (the old run was reused).")
        val scan = AntennaScanner.scan(mast.world, attach, settings)
        plugin.propagation.apply(radio, scan)
        plugin.cables.refresh(radio)
        plugin.propagation.update()
        when (scan) {
            is ScanResult.Found -> Text.ok(p, "Connected \"${radio.name}\" to a ${scan.antenna.describe()} (${"%.0f".format(length)} blocks of coax).")
            is ScanResult.Problem -> {
                Text.ok(p, "Cable connected (${"%.0f".format(length)} blocks).")
                Text.error(p, "But the tower isn't finished: ${scan.message}")
            }
        }
        markUsed(p, radio)
        return true
    }

    /** Unplugs the coax; returns the cable item to drop, if any. */
    fun disconnect(radio: Radio): ItemStack? {
        if (radio.cable == null) return null
        store.setCable(radio, null)
        plugin.cables.remove(radio.id)
        plugin.propagation.update()
        return plugin.items.coax(1)
    }

    fun give(p: Player, item: ItemStack) {
        p.inventory.addItem(item).values.forEach { p.world.dropItemNaturally(p.location, it) }
    }

    fun drop(at: Location, items: List<ItemStack>) {
        items.forEach { at.world.dropItemNaturally(at, it) }
    }

    companion object {
        const val PERM_USE = "radiotowers.use"
        const val PERM_ADMIN = "radiotowers.admin"
    }
}
