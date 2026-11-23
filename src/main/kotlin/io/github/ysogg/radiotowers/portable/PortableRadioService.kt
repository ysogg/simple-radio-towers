package io.github.ysogg.radiotowers.portable

import io.github.ysogg.radiotowers.RadioService
import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.Settings
import io.github.ysogg.radiotowers.Text
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks which players are holding a portable radio (main hand first, then off hand). A held portable radio is a live
 * transceiver; putting it away switches it off. Settings are stored on the item itself.
 */
class PortableRadioService(private val plugin: RadioTowersPlugin) {
    private val active = ConcurrentHashMap<UUID, PortableRadio>()
    private val items get() = plugin.items
    private val settings get() = plugin.settings

    fun active(): Collection<PortableRadio> = active.values

    fun byId(id: String): PortableRadio? = if (id.startsWith(PortableRadio.ID_PREFIX)) active.values.firstOrNull { it.id == id } else null

    fun held(p: Player): PortableRadio? = active[p.uniqueId]

    /** Main thread, every couple of ticks: who's holding one, where they are, and whether they're talking. */
    fun tick(showStatus: Boolean) {
        val seen = HashSet<UUID>()
        for (p in plugin.server.onlinePlayers) {
            val (slot, item) = heldItem(p) ?: continue
            seen += p.uniqueId
            val id = idOf(item) ?: assignId(p, slot, item)
            var w = active[p.uniqueId]
            if (w == null || w.id != id || w.worldId != p.world.uid) {
                w?.let { plugin.audio.forget(it.id) }
                w = fromItem(item, id, p)
                active[p.uniqueId] = w
            }
            val eye = p.eyeLocation
            w.x = eye.x; w.y = eye.y; w.z = eye.z
            w.holderName = p.name
            w.transmitting = p.hasPermission(RadioService.PERM_USE) && when (w.mode) {
                MicMode.OPEN -> true
                MicMode.PUSH_TO_TALK -> p.isSneaking
                MicMode.OFF -> false
            }
            if (showStatus && settings.portableRadioActionBar) p.sendActionBar(status(w))
        }
        active.entries.removeIf { (uuid, w) ->
            (uuid !in seen).also { gone -> if (gone) plugin.audio.forget(w.id) }
        }
    }

    private fun status(w: PortableRadio): Component {
        val freq = Component.text(Settings.formatMhz(w.frequencyKhz), NamedTextColor.YELLOW)
        if (w.transmitting) return freq.append(Component.text("  ● TRANSMITTING", NamedTextColor.RED))
        val rx = plugin.audio.receiving(w.id)
        if (rx != null) {
            val from = plugin.transceiver(rx.first)?.label ?: "?"
            return freq.append(Component.text("  ◀ $from ${Text.bar(rx.second, 5)}", NamedTextColor.GREEN))
        }
        val hint = when (w.mode) {
            MicMode.PUSH_TO_TALK -> "sneak to talk"
            MicMode.OPEN -> "open mic"
            MicMode.OFF -> "receive only"
        }
        return freq.append(Component.text("  $hint", NamedTextColor.GRAY))
    }

    // ---- changing settings ----

    fun setFrequency(p: Player, w: PortableRadio, khz: Int) {
        w.frequencyKhz = settings.clampFrequency(khz)
        save(p, w)
        plugin.propagation.update()
    }

    fun setVolume(p: Player, w: PortableRadio, volume: Int) { w.volume = volume.coerceIn(0, 200); save(p, w) }

    fun setMode(p: Player, w: PortableRadio, mode: MicMode) { w.mode = mode; save(p, w) }

    /** Writes the portable radio's settings back onto the item the player is holding. */
    private fun save(p: Player, w: PortableRadio) {
        val slot = listOf(EquipmentSlot.HAND, EquipmentSlot.OFF_HAND).firstOrNull { idOf(p.inventory.getItem(it)) == w.id } ?: return
        val item = p.inventory.getItem(slot).clone()
        item.editMeta { meta ->
            val pdc = meta.persistentDataContainer
            pdc.set(items.frequencyKey, PersistentDataType.INTEGER, w.frequencyKhz)
            pdc.set(items.volumeKey, PersistentDataType.INTEGER, w.volume)
            pdc.set(items.modeKey, PersistentDataType.STRING, w.mode.name)
        }
        p.inventory.setItem(slot, item)
    }

    // ---- item state ----

    private fun heldItem(p: Player): Pair<EquipmentSlot, ItemStack>? = when {
        items.isPortableRadio(p.inventory.itemInMainHand) -> EquipmentSlot.HAND to p.inventory.itemInMainHand
        items.isPortableRadio(p.inventory.itemInOffHand) -> EquipmentSlot.OFF_HAND to p.inventory.itemInOffHand
        else -> null
    }

    private fun idOf(item: ItemStack?): String? =
        item?.takeIf { it.hasItemMeta() }?.itemMeta?.persistentDataContainer?.get(items.portableRadioIdKey, PersistentDataType.STRING)

    /** Crafted portable radios are identical copies, so each gets its own id the first time it's held. */
    private fun assignId(p: Player, slot: EquipmentSlot, held: ItemStack): String {
        val id = PortableRadio.ID_PREFIX + UUID.randomUUID().toString().take(8)
        val item = held.clone()
        item.editMeta { it.persistentDataContainer.set(items.portableRadioIdKey, PersistentDataType.STRING, id) }
        p.inventory.setItem(slot, item)
        return id
    }

    private fun fromItem(item: ItemStack, id: String, p: Player): PortableRadio {
        val pdc = item.itemMeta.persistentDataContainer
        val name = Text.toPlain(item.itemMeta.displayName()).ifBlank { PortableRadio.DEFAULT_NAME }
        return PortableRadio(
            id = id,
            holder = p.uniqueId,
            holderName = p.name,
            worldId = p.world.uid,
            frequencyKhz = settings.clampFrequency(pdc.get(items.frequencyKey, PersistentDataType.INTEGER) ?: settings.defaultFrequencyKhz),
            volume = (pdc.get(items.volumeKey, PersistentDataType.INTEGER) ?: settings.defaultVolume).coerceIn(0, 200),
            mode = pdc.get(items.modeKey, PersistentDataType.STRING)?.let { runCatching { MicMode.valueOf(it) }.getOrNull() }
                ?: settings.portableRadioDefaultMode,
            name = name,
        )
    }
}
