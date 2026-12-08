package io.github.ysogg.radiotowers.menu

import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.Settings
import io.github.ysogg.radiotowers.Text
import io.github.ysogg.radiotowers.data.Radio
import io.github.ysogg.radiotowers.data.Transceiver
import io.github.ysogg.radiotowers.portable.PortableRadio
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/**
 * The "Signal" button shared by the radio and portable radio panels: who you can hear on your frequency, and a
 * scan of the whole band for every station in reach (towers and portable radios alike).
 */
class SignalPanel(private val plugin: RadioTowersPlugin) {

    /** Everything that can transmit: placed radios and portable radios currently in someone's hand. */
    fun everyone(): List<Transceiver> = plugin.store.radios().toList() + plugin.portableRadios.active()

    fun icon(here: Transceiver): ItemStack {
        val heard = plugin.propagation.routes[here.id].orEmpty().sortedByDescending { it.strength }
        val lore = ArrayList<Pair<String, TextColor>>()
        if (heard.isEmpty()) lore += "Nothing in range on this frequency." to NamedTextColor.GRAY
        heard.take(8).forEach { link ->
            val other = plugin.transceiver(link.fromId) ?: return@forEach
            val onAir = plugin.audio.isOnAir(other.id)
            val via = link.via?.let { plugin.transceiver(it) }?.let { " via ${it.label}" } ?: ""
            lore += "${Text.bar(link.strength)} ${Text.percent(link.strength)} ${kindIcon(other)} ${other.label}$via${if (onAir) "  (on air)" else ""}" to
                (if (onAir) NamedTextColor.GREEN else NamedTextColor.GRAY)
        }
        lore += "Click to list every station in reach" to NamedTextColor.DARK_GRAY
        lore += "on any frequency" to NamedTextColor.DARK_GRAY
        return ItemStack(Material.SPYGLASS).apply {
            editMeta {
                it.displayName(Text.item("Signal", NamedTextColor.AQUA))
                it.lore(lore.map { (t, c) -> Text.item(t, c) })
            }
        }
    }

    /**
     * Lists in chat every radio and portable radio [here] could hear, on any frequency, without retuning.
     * [tuneCommand] is the command a result runs when clicked, given the frequency in MHz.
     */
    fun scan(p: Player, here: Transceiver, tuneCommand: (String) -> String) {
        val found = everyone()
            .filter { it.id != here.id && it.worldId == here.worldId }
            .mapNotNull { other -> plugin.propagation.report(here, other)?.takeIf { it.strength > 0 }?.let { other to it } }
            .sortedWith(compareBy({ it.first.frequencyKhz }, { -it.second.strength }))
        Text.info(p, "Scanning the band from ${here.label}...")
        if (found.isEmpty()) {
            return Text.info(p, "No stations within reach. Try higher ground, a taller tower, or a yagi pointed at the station.")
        }
        for ((other, report) in found) {
            val mhz = Settings.formatMhz(other.frequencyKhz)
            val status = if (plugin.audio.isOnAir(other.id)) Component.text("  on air", NamedTextColor.GREEN)
                else Component.text("  quiet", NamedTextColor.GRAY)
            val line = Component.text(" [$mhz] ", NamedTextColor.YELLOW)
                .append(Component.text("${kindIcon(other)} ${other.label}", NamedTextColor.WHITE))
                .append(Component.text("  ${Text.bar(report.strength)} ${Text.percent(report.strength)}", NamedTextColor.GREEN))
                .append(status)
                .append(Component.text("  ${report.distance.toInt()} blocks${if (other.frequencyKhz == here.frequencyKhz) "  (tuned in)" else ""}", NamedTextColor.DARK_GRAY))
                .clickEvent(ClickEvent.runCommand(tuneCommand(mhz.removeSuffix(" MHz"))))
                .hoverEvent(HoverEvent.showText(Component.text("Click to tune to $mhz")))
            p.sendMessage(line)
        }
    }

    private fun kindIcon(t: Transceiver): String = when (t) {
        is Radio -> when {
            t.relay -> "[Relay]"
            t.antenna != null -> "[Tower]"
            else -> "[Radio]"
        }
        is PortableRadio -> "[Portable]"
        else -> ""
    }
}
