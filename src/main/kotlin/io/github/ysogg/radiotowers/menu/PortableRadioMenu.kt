package io.github.ysogg.radiotowers.menu

import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.Settings
import io.github.ysogg.radiotowers.Text
import io.github.ysogg.radiotowers.portable.MicMode
import io.github.ysogg.radiotowers.portable.PortableRadio
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import kotlin.math.max
import kotlin.math.sqrt

/** The portable radio's panel: tuning, mic mode, volume, range, and the same Signal readout and band scan as a radio. */
class PortableRadioMenu(private val plugin: RadioTowersPlugin) : Listener {
    private class Holder(val portableRadioId: String) : InventoryHolder {
        lateinit var inv: Inventory
        override fun getInventory(): Inventory = inv
    }

    fun open(p: Player, portableRadio: PortableRadio) {
        val holder = Holder(portableRadio.id)
        // String title: Cardboard returns null for the Component overload.
        @Suppress("DEPRECATION")
        val inv = Bukkit.createInventory(holder, 27, "${portableRadio.name} - ${Settings.formatMhz(portableRadio.frequencyKhz)}")
        holder.inv = inv
        render(inv, portableRadio)
        p.openInventory(inv)
    }

    /** Keeps open panels live. Main thread, about once a second. */
    fun refreshOpen() {
        for (p in Bukkit.getOnlinePlayers()) {
            val holder = p.openInventory.topInventory.holder as? Holder ?: continue
            val portableRadio = plugin.portableRadios.held(p)?.takeIf { it.id == holder.portableRadioId }
            if (portableRadio == null) { p.closeInventory(); continue }
            render(holder.inv, portableRadio)
        }
    }

    private fun render(inv: Inventory, w: PortableRadio) {
        val s = plugin.settings
        inv.clear()
        val filler = icon(Material.GRAY_STAINED_GLASS_PANE, " ")
        for (i in 0 until inv.size) inv.setItem(i, filler)

        inv.setItem(SLOT_INFO, plugin.items.portableRadio().apply {
            editMeta {
                it.displayName(Text.item(w.label, NamedTextColor.GREEN))
                it.lore(listOf(
                    Text.item("Works while held in either hand.", NamedTextColor.GRAY),
                    Text.item("Rename it in an anvil to change its call sign.", NamedTextColor.DARK_GRAY),
                ))
            }
        })
        inv.setItem(SLOT_DOWN_BIG, icon(Material.RED_STAINED_GLASS_PANE, "-1 MHz"))
        inv.setItem(SLOT_DOWN, icon(Material.ORANGE_STAINED_GLASS_PANE, "-${Settings.formatMhz(s.bandStepKhz)}"))
        inv.setItem(SLOT_FREQ, icon(
            Material.CLOCK, Settings.formatMhz(w.frequencyKhz), NamedTextColor.YELLOW,
            "Band: ${Settings.formatMhz(s.bandMinKhz)} - ${Settings.formatMhz(s.bandMaxKhz)}" to NamedTextColor.GRAY,
            "Click to type a frequency" to NamedTextColor.DARK_GRAY,
        ))
        inv.setItem(SLOT_UP, icon(Material.LIME_STAINED_GLASS_PANE, "+${Settings.formatMhz(s.bandStepKhz)}"))
        inv.setItem(SLOT_UP_BIG, icon(Material.GREEN_STAINED_GLASS_PANE, "+1 MHz"))

        inv.setItem(SLOT_MODE, when (w.mode) {
            MicMode.PUSH_TO_TALK -> icon(Material.LEVER, "Mic: ${w.mode.label}", NamedTextColor.GOLD,
                "Hold sneak to transmit your voice." to NamedTextColor.GRAY, "Click to change" to NamedTextColor.DARK_GRAY)
            MicMode.OPEN -> icon(Material.SCULK_SENSOR, "Mic: ${w.mode.label}", NamedTextColor.GREEN,
                "Everything you say goes out." to NamedTextColor.GRAY, "Click to change" to NamedTextColor.DARK_GRAY)
            MicMode.OFF -> icon(Material.GRAY_DYE, "Mic: ${w.mode.label}", NamedTextColor.RED,
                "Listen only; never transmits." to NamedTextColor.GRAY, "Click to change" to NamedTextColor.DARK_GRAY)
        })
        inv.setItem(SLOT_VOLUME, icon(
            Material.NOTE_BLOCK, "Volume: ${w.volume}%", NamedTextColor.AQUA,
            "Left-click: +10   Right-click: -10" to NamedTextColor.GRAY,
            "Shift-click: mute / 100%" to NamedTextColor.DARK_GRAY,
        ))
        inv.setItem(SLOT_SIGNAL, plugin.signal.icon(w))
        inv.setItem(SLOT_RANGE, rangeIcon(w))
    }

    private fun rangeIcon(w: PortableRadio): ItemStack {
        val s = plugin.settings
        val world = plugin.server.getWorld(w.worldId)
        val elevation = max(0.0, w.y - (world?.seaLevel ?: 63)) * s.elevationWeight
        val share = s.horizonFactor * sqrt(s.portableRadioAntennaHeight + elevation)
        val toPortableRadio = (share + s.horizonFactor * sqrt(s.portableRadioAntennaHeight)).toInt()
        return icon(
            Material.COMPASS, "Range", NamedTextColor.AQUA,
            "To another portable radio on flat ground: ~$toPortableRadio blocks" to NamedTextColor.WHITE,
            "To a tower: more, the taller it is" to NamedTextColor.GRAY,
            (if (elevation > 0.5) "Height bonus here: +${"%.1f".format(elevation)}" else "Climb higher to reach further") to NamedTextColor.GRAY,
            "Hills, buildings and being indoors cut it" to NamedTextColor.DARK_GRAY,
        )
    }

    @EventHandler
    fun onDrag(event: InventoryDragEvent) {
        if (event.inventory.holder is Holder) event.isCancelled = true
    }

    @EventHandler
    fun onClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? Holder ?: return
        event.isCancelled = true
        if (event.rawSlot >= event.view.topInventory.size) return
        val p = event.whoClicked as? Player ?: return
        val w = plugin.portableRadios.held(p)?.takeIf { it.id == holder.portableRadioId } ?: return p.closeInventory()
        val service = plugin.portableRadios
        val step = plugin.settings.bandStepKhz
        when (event.rawSlot) {
            SLOT_DOWN_BIG -> service.setFrequency(p, w, w.frequencyKhz - 1000)
            SLOT_DOWN -> service.setFrequency(p, w, w.frequencyKhz - step)
            SLOT_UP -> service.setFrequency(p, w, w.frequencyKhz + step)
            SLOT_UP_BIG -> service.setFrequency(p, w, w.frequencyKhz + 1000)
            SLOT_FREQ -> {
                p.closeInventory()
                plugin.prompts.ask(p, "Which frequency? (e.g. 101.5)") { answer -> plugin.portableRadioCommand.tune(p, answer) }
                return
            }
            SLOT_MODE -> service.setMode(p, w, w.mode.next())
            SLOT_VOLUME -> service.setVolume(p, w, when {
                event.isShiftClick -> if (w.volume == 0) 100 else 0
                event.click == ClickType.RIGHT -> w.volume - 10
                else -> w.volume + 10
            })
            SLOT_SIGNAL -> { p.closeInventory(); plugin.signal.scan(p, w) { "/portable freq $it" }; return }
            else -> return
        }
        // The title shows the frequency, so reopen when it changes.
        if (event.rawSlot in setOf(SLOT_DOWN_BIG, SLOT_DOWN, SLOT_UP, SLOT_UP_BIG)) open(p, w) else render(holder.inv, w)
    }

    companion object {
        private const val SLOT_INFO = 4
        private const val SLOT_DOWN_BIG = 10
        private const val SLOT_DOWN = 11
        private const val SLOT_FREQ = 13
        private const val SLOT_UP = 15
        private const val SLOT_UP_BIG = 16
        private const val SLOT_MODE = 19
        private const val SLOT_VOLUME = 21
        private const val SLOT_SIGNAL = 23
        private const val SLOT_RANGE = 25
    }
}
