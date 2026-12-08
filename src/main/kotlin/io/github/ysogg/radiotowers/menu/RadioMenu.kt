package io.github.ysogg.radiotowers.menu

import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.Settings
import io.github.ysogg.radiotowers.Text
import io.github.ysogg.radiotowers.antenna.AntennaType
import io.github.ysogg.radiotowers.data.Radio
import net.kyori.adventure.text.Component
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

/** The radio's front panel: tuning, microphone, volume, antenna and signal readouts, and the media player. */
class RadioMenu(private val plugin: RadioTowersPlugin) : Listener {
    private class Holder(val radioId: String) : InventoryHolder {
        lateinit var inv: Inventory
        override fun getInventory(): Inventory = inv
    }

    fun open(p: Player, radio: Radio) {
        val holder = Holder(radio.id)
        // String title: Cardboard returns null for the Component overload.
        @Suppress("DEPRECATION")
        val inv = Bukkit.createInventory(holder, 45, "${radio.name} - ${Settings.formatMhz(radio.frequencyKhz)}")
        holder.inv = inv
        render(inv, radio)
        p.openInventory(inv)
    }

    /** Keeps open panels live (signal, now playing). Main thread, about once a second. */
    fun refreshOpen() {
        for (p in Bukkit.getOnlinePlayers()) {
            val holder = p.openInventory.topInventory.holder as? Holder ?: continue
            val radio = plugin.store.radio(holder.radioId)
            if (radio == null) { p.closeInventory(); continue }
            render(holder.inv, radio)
        }
    }

    private fun render(inv: Inventory, radio: Radio) {
        val s = plugin.settings
        inv.clear()
        val filler = icon(Material.GRAY_STAINED_GLASS_PANE, " ")
        for (i in 0 until 27) inv.setItem(i, filler)

        inv.setItem(SLOT_INFO, plugin.items.radio(1).apply {
            editMeta {
                it.displayName(Text.item(radio.name, Text.ACCENT))
                it.lore(loreLines(
                    "Owner: ${radio.ownerName}" to NamedTextColor.GRAY,
                    "Id: ${radio.id}  at ${radio.coords()}" to NamedTextColor.DARK_GRAY,
                    "Rename the item in an anvil to rename the radio." to NamedTextColor.DARK_GRAY,
                ))
            }
        })

        val step = s.bandStepKhz
        inv.setItem(SLOT_DOWN_BIG, icon(Material.RED_STAINED_GLASS_PANE, "-1 MHz", "Tune down" to NamedTextColor.GRAY))
        inv.setItem(SLOT_DOWN, icon(Material.ORANGE_STAINED_GLASS_PANE, "-${Settings.formatMhz(step)}", "Tune down" to NamedTextColor.GRAY))
        inv.setItem(SLOT_UP, icon(Material.LIME_STAINED_GLASS_PANE, "+${Settings.formatMhz(step)}", "Tune up" to NamedTextColor.GRAY))
        inv.setItem(SLOT_UP_BIG, icon(Material.GREEN_STAINED_GLASS_PANE, "+1 MHz", "Tune up" to NamedTextColor.GRAY))
        inv.setItem(SLOT_FREQ, icon(
            Material.CLOCK, Settings.formatMhz(radio.frequencyKhz), NamedTextColor.YELLOW,
            "Band: ${Settings.formatMhz(s.bandMinKhz)} - ${Settings.formatMhz(s.bandMaxKhz)}" to NamedTextColor.GRAY,
            "Click to type a frequency" to NamedTextColor.DARK_GRAY,
        ))

        inv.setItem(SLOT_ANTENNA, antennaIcon(radio))
        inv.setItem(SLOT_MIC, if (radio.micOn) icon(
            Material.SCULK_SENSOR, "Microphone: ON", NamedTextColor.GREEN,
            "Players within ${"%.0f".format(s.micRange)} blocks are broadcast" to NamedTextColor.GRAY,
            "on ${Settings.formatMhz(radio.frequencyKhz)}. Click to turn off." to NamedTextColor.GRAY,
        ) else icon(
            Material.GRAY_DYE, "Microphone: OFF", NamedTextColor.RED,
            "Turn on to talk over the radio: anyone within" to NamedTextColor.GRAY,
            "${"%.0f".format(s.micRange)} blocks is picked up (needs Simple Voice Chat)." to NamedTextColor.GRAY,
        ))
        inv.setItem(SLOT_RELAY, if (radio.relay) icon(
            Material.REPEATER, "Relay: ON", NamedTextColor.GREEN,
            "Re-sends everything it hears on" to NamedTextColor.GRAY,
            "${Settings.formatMhz(radio.frequencyKhz)}, extending its range. Click to turn off." to NamedTextColor.GRAY,
        ) else icon(
            Material.REPEATER, "Relay: OFF", NamedTextColor.RED,
            "Turn on to re-send everything this radio" to NamedTextColor.GRAY,
            "hears on its frequency, like a repeater tower." to NamedTextColor.GRAY,
        ))
        inv.setItem(SLOT_VOLUME, icon(
            Material.NOTE_BLOCK, "Speaker volume: ${radio.volume}%", NamedTextColor.AQUA,
            "Left-click: +10   Right-click: -10" to NamedTextColor.GRAY,
            "Shift-click: mute / 100%" to NamedTextColor.DARK_GRAY,
        ))
        inv.setItem(SLOT_SIGNAL, plugin.signal.icon(radio))

        // Media row.
        val now = plugin.media.nowPlaying(radio)
        val upcoming = plugin.media.upcoming(radio)
        val error = plugin.media.lastError(radio)
        inv.setItem(SLOT_NOW, if (now != null) icon(
            Material.JUKEBOX, if (now.paused) "Paused" else "On air", if (now.paused) NamedTextColor.GOLD else NamedTextColor.GREEN,
            now.title to NamedTextColor.WHITE,
            "${Text.duration(now.positionMs)} / ${Text.duration(now.lengthMs)}" to NamedTextColor.GRAY,
            "${upcoming.size} more in the queue" to NamedTextColor.DARK_GRAY,
        ) else icon(
            Material.JUKEBOX, "Nothing playing", NamedTextColor.GRAY,
            *listOfNotNull(
                "Add a YouTube, Spotify or SoundCloud link" to NamedTextColor.GRAY,
                "to broadcast it on this frequency." to NamedTextColor.GRAY,
                error?.let { "Last problem: $it" to NamedTextColor.RED },
            ).toTypedArray(),
        ))
        inv.setItem(SLOT_ADD, icon(
            Material.WRITABLE_BOOK, "Add music", NamedTextColor.AQUA,
            "Paste a YouTube video/playlist, Spotify" to NamedTextColor.GRAY,
            "track/album/playlist, SoundCloud or stream" to NamedTextColor.GRAY,
            "link - or type words to search YouTube." to NamedTextColor.GRAY,
        ))
        inv.setItem(SLOT_PAUSE, if (now?.paused == true) icon(Material.LIME_DYE, "Resume", NamedTextColor.GREEN) else icon(Material.ORANGE_DYE, "Pause", NamedTextColor.GOLD))
        inv.setItem(SLOT_SKIP, icon(Material.ARROW, "Skip", NamedTextColor.WHITE))
        inv.setItem(SLOT_LOOP, icon(
            if (radio.loopMedia) Material.ENDER_EYE else Material.ENDER_PEARL,
            "Loop queue: ${if (radio.loopMedia) "ON" else "OFF"}", if (radio.loopMedia) NamedTextColor.GREEN else NamedTextColor.GRAY,
        ))
        inv.setItem(SLOT_CLEAR, icon(Material.BARRIER, "Stop and clear the queue", NamedTextColor.RED))
        inv.setItem(SLOT_QUEUE, icon(Material.BOOK, "Show the whole queue in chat", NamedTextColor.WHITE, "${upcoming.size} queued" to NamedTextColor.GRAY))

        upcoming.take(QUEUE_PREVIEW.size).forEachIndexed { i, q ->
            inv.setItem(QUEUE_PREVIEW[i], icon(Material.PAPER, "${i + 1}. ${q.title}", NamedTextColor.WHITE))
        }
    }

    private fun antennaIcon(radio: Radio) = run {
        val a = radio.antenna
        when {
            radio.cable == null -> icon(
                Material.LIGHTNING_ROD, "No antenna", NamedTextColor.RED,
                "Hears only radios a few blocks away." to NamedTextColor.GRAY,
                "Build a tower and wire it with a Coax Cable:" to NamedTextColor.GRAY,
                " - mast: a column of bars, chains, walls or fences" to NamedTextColor.DARK_GRAY,
                " - dipole: two lightning rods on top" to NamedTextColor.DARK_GRAY,
                " - yagi: a boom of mast blocks with ${plugin.settings.yagiMinElements}+ crosswise rod" to NamedTextColor.DARK_GRAY,
                "   elements, getting shorter toward the front" to NamedTextColor.DARK_GRAY,
            )
            a == null -> icon(
                Material.LIGHTNING_ROD, "Antenna not working", NamedTextColor.RED,
                (radio.antennaProblem ?: "Checking the tower...") to NamedTextColor.GRAY,
                "Coax: ${"%.0f".format(radio.cableLength())} blocks to ${radio.cable?.attach}" to NamedTextColor.DARK_GRAY,
                "Shift-click to unplug the coax" to NamedTextColor.DARK_GRAY,
            )
            else -> {
                val station = plugin.propagation.station(radio)
                icon(
                    Material.LIGHTNING_ROD, a.type.label, NamedTextColor.GREEN,
                    a.describe() to NamedTextColor.WHITE,
                    when {
                        a.beams -> "Strongest toward the ${a.facing?.name?.lowercase()}, weak behind"
                        a.type == AntennaType.YAGI -> "No directors: weak, hears only ${a.axisLabel()}"
                        else -> "Same strength in every direction"
                    } to NamedTextColor.GRAY,
                    "Coax: ${"%.0f".format(radio.cableLength())} blocks" to NamedTextColor.GRAY,
                    "Reach share: ~${station?.term?.toInt() ?: 0} blocks (before obstacles)" to NamedTextColor.GRAY,
                    "Shift-click to unplug the coax" to NamedTextColor.DARK_GRAY,
                )
            }
        }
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
        val radio = plugin.store.radio(holder.radioId) ?: return p.closeInventory()
        val service = plugin.service
        val slot = event.rawSlot
        val readOnly = slot == SLOT_SIGNAL || slot == SLOT_QUEUE || slot == SLOT_INFO || slot == SLOT_NOW || slot in QUEUE_PREVIEW
        if (!readOnly && !service.canConfigure(p, radio)) {
            Text.error(p, "Only ${radio.ownerName} can change this radio.")
            return
        }
        val step = plugin.settings.bandStepKhz
        when (slot) {
            SLOT_DOWN_BIG -> service.setFrequency(radio, radio.frequencyKhz - 1000)
            SLOT_DOWN -> service.setFrequency(radio, radio.frequencyKhz - step)
            SLOT_UP -> service.setFrequency(radio, radio.frequencyKhz + step)
            SLOT_UP_BIG -> service.setFrequency(radio, radio.frequencyKhz + 1000)
            SLOT_FREQ -> {
                p.closeInventory()
                plugin.prompts.ask(p, "Which frequency? (e.g. 101.5)") { answer -> plugin.command.tune(p, radio, answer) }
                return
            }
            SLOT_ANTENNA -> if (event.isShiftClick) {
                service.disconnect(radio)?.let { service.give(p, it); Text.info(p, "Unplugged the coax.") }
            }
            SLOT_MIC -> service.setMic(radio, !radio.micOn)
            SLOT_RELAY -> service.setRelay(radio, !radio.relay)
            SLOT_VOLUME -> service.setVolume(radio, when {
                event.isShiftClick -> if (radio.volume == 0) 100 else 0
                event.click == ClickType.RIGHT -> radio.volume - 10
                else -> radio.volume + 10
            })
            SLOT_SIGNAL -> { p.closeInventory(); plugin.signal.scan(p, radio) { "/radio freq $it" }; return }
            SLOT_ADD -> {
                p.closeInventory()
                plugin.prompts.ask(p, "Paste a link (YouTube, Spotify, SoundCloud, a stream...) or type something to search for.", 120) { answer ->
                    plugin.media.enqueue(radio, answer, p)
                }
                return
            }
            SLOT_PAUSE -> plugin.media.togglePause(radio)
            SLOT_SKIP -> plugin.media.skip(radio)
            SLOT_LOOP -> { radio.loopMedia = !radio.loopMedia; plugin.store.markDirty() }
            SLOT_CLEAR -> plugin.media.stop(radio)
            SLOT_QUEUE -> { p.closeInventory(); showQueue(p, radio); return }
            else -> return
        }
        // Rename the window to the new frequency only when it changed, since that means reopening.
        if (slot in setOf(SLOT_DOWN_BIG, SLOT_DOWN, SLOT_UP, SLOT_UP_BIG)) open(p, radio) else render(holder.inv, radio)
    }

    fun showQueue(p: Player, radio: Radio) {
        val now = plugin.media.nowPlaying(radio)
        val queue = plugin.media.upcoming(radio)
        Text.info(p, "\"${radio.name}\" on ${Settings.formatMhz(radio.frequencyKhz)}${if (radio.loopMedia) " (looping)" else ""}:")
        if (now == null && queue.isEmpty()) return Text.info(p, "Nothing queued.")
        now?.let { p.sendMessage(Component.text(" ▶ ${it.title}  ${Text.duration(it.positionMs)} / ${Text.duration(it.lengthMs)}", NamedTextColor.GREEN)) }
        queue.take(15).forEachIndexed { i, q -> p.sendMessage(Component.text(" ${i + 1}. ${q.title}", NamedTextColor.GRAY)) }
        if (queue.size > 15) p.sendMessage(Component.text(" ...and ${queue.size - 15} more", NamedTextColor.DARK_GRAY))
    }

    companion object {
        private const val SLOT_INFO = 4
        private const val SLOT_DOWN_BIG = 10
        private const val SLOT_DOWN = 11
        private const val SLOT_FREQ = 13
        private const val SLOT_UP = 15
        private const val SLOT_UP_BIG = 16
        private const val SLOT_ANTENNA = 18
        private const val SLOT_MIC = 20
        private const val SLOT_RELAY = 22
        private const val SLOT_VOLUME = 24
        private const val SLOT_SIGNAL = 26
        private val QUEUE_PREVIEW = listOf(28, 29, 30, 31, 32, 33, 34)
        private const val SLOT_NOW = 36
        private const val SLOT_ADD = 38
        private const val SLOT_PAUSE = 39
        private const val SLOT_SKIP = 40
        private const val SLOT_LOOP = 41
        private const val SLOT_CLEAR = 42
        private const val SLOT_QUEUE = 44
    }
}
