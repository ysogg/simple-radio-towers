package io.github.ysogg.radiotowers

import io.github.ysogg.radiotowers.data.Transceiver
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player

internal fun parseFrequency(p: Player, input: String, s: Settings): Int? {
    val mhz = input.lowercase().removeSuffix("mhz").trim().replace(',', '.').toDoubleOrNull()
    if (mhz == null) {
        Text.error(p, "\"$input\" isn't a frequency. Try something like 101.5")
        return null
    }
    val khz = Settings.mhzToKhz(mhz)
    if (khz < s.bandMinKhz || khz > s.bandMaxKhz) {
        Text.error(p, "Pick a frequency between ${Settings.formatMhz(s.bandMinKhz)} and ${Settings.formatMhz(s.bandMaxKhz)}.")
        return null
    }
    return khz
}

internal fun sendLinks(plugin: RadioTowersPlugin, p: Player, here: Transceiver) {
    val links = plugin.propagation.routes[here.id].orEmpty().sortedByDescending { it.strength }
    if (links.isEmpty()) p.sendMessage(Component.text(" Hears nobody on this frequency.", NamedTextColor.GRAY))
    for (link in links) {
        val other = plugin.transceiver(link.fromId) ?: continue
        val relay = link.via?.let { plugin.transceiver(it) }
        val report = if (link.via == null) plugin.propagation.report(here, other) else null
        p.sendMessage(Component.text(
            " ${Text.bar(link.strength)} ${Text.percent(link.strength)} ${other.label}" +
                (relay?.let { ": relayed via ${it.label}" } ?: "") +
                (report?.let {
                    ": ${it.distance.toInt()} of ${it.reach.toInt()} blocks reach, obstacles x${"%.2f".format(it.obstruction)}, " +
                        "gain here x${"%.2f".format(it.gainHere)} / there x${"%.2f".format(it.gainThere)}" +
                        if (it.provisional) " (terrain still loading)" else ""
                } ?: ""),
            NamedTextColor.GRAY,
        ))
    }
}
