package io.github.ysogg.radiotowers

import io.github.ysogg.radiotowers.portable.MicMode
import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.entity.Player

/** `/portable` - the portable radio panel's controls, for the portable radio in your hand. */
class PortableRadioCommand(private val plugin: RadioTowersPlugin) : BasicCommand {

    override fun execute(source: CommandSourceStack, args: Array<String>) {
        val p = source.sender as? Player ?: return Text.error(source.sender, "Only players can do that.")
        val sub = args.getOrNull(0)?.lowercase() ?: "menu"
        if (sub == "help") return help(p)
        val w = plugin.portableRadios.held(p) ?: return Text.error(p, "Hold a Portable Radio first.")
        val rest = args.drop(1).joinToString(" ").trim()
        when (sub) {
            "menu", "open" -> plugin.portableRadioMenu.open(p, w)
            "freq", "tune" -> if (rest.isEmpty()) Text.info(p, "Your portable radio is on ${Settings.formatMhz(w.frequencyKhz)}.") else tune(p, rest)
            "mode", "mic" -> {
                val mode = when (rest.lowercase()) {
                    "ptt", "push", "push-to-talk" -> MicMode.PUSH_TO_TALK
                    "open", "on" -> MicMode.OPEN
                    "off", "rx", "receive" -> MicMode.OFF
                    "" -> w.mode.next()
                    else -> return Text.error(p, "Usage: /portable mode <ptt|open|off>")
                }
                plugin.portableRadios.setMode(p, w, mode)
                Text.ok(p, "Mic: ${mode.label}.")
            }
            "volume" -> {
                val v = rest.removeSuffix("%").toIntOrNull() ?: return Text.error(p, "Usage: /portable volume <0-200>")
                plugin.portableRadios.setVolume(p, w, v)
                Text.ok(p, "Volume ${w.volume}%.")
            }
            "scan" -> plugin.signal.scan(p, w) { "/portable freq $it" }
            "info" -> {
                Text.info(p, "${w.label} on ${Settings.formatMhz(w.frequencyKhz)}, mic: ${w.mode.label}, volume ${w.volume}%")
                sendLinks(plugin, p, w)
            }
            else -> help(p)
        }
    }

    fun tune(p: Player, input: String) {
        val w = plugin.portableRadios.held(p) ?: return Text.error(p, "Hold a Portable Radio first.")
        val khz = parseFrequency(p, input, plugin.settings) ?: return
        plugin.portableRadios.setFrequency(p, w, khz)
        Text.ok(p, "Portable radio tuned to ${Settings.formatMhz(w.frequencyKhz)}.")
    }

    private fun help(p: Player) {
        Text.info(p, "Portable radio - hold it in either hand. Sneak to talk (push-to-talk mode).")
        listOf(
            "/portable" to "open its panel",
            "/portable freq <MHz>" to "tune",
            "/portable mode <ptt|open|off>" to "push-to-talk, open mic, or receive only",
            "/portable volume <0-200>" to "volume",
            "/portable scan" to "find towers and portable radios on the air",
            "/portable info" to "who you can hear, and how well",
        ).forEach { (cmd, what) ->
            p.sendMessage(Component.text(" $cmd", Text.ACCENT).append(Component.text(" - $what", NamedTextColor.GRAY)))
        }
    }

    override fun suggest(source: CommandSourceStack, args: Array<String>): Collection<String> = when {
        args.size <= 1 -> listOf("menu", "freq", "mode", "volume", "scan", "info", "help").filter { it.startsWith(args.getOrElse(0) { "" }.lowercase()) }
        args[0].lowercase() in setOf("mode", "mic") && args.size == 2 -> listOf("ptt", "open", "off")
        else -> emptyList()
    }

    override fun permission(): String = RadioService.PERM_USE
}
