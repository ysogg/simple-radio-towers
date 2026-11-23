package io.github.ysogg.radiotowers

import io.github.ysogg.radiotowers.data.Radio
import io.papermc.paper.command.brigadier.BasicCommand
import io.papermc.paper.command.brigadier.CommandSourceStack
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/** `/radio` - everything the front panel does, for the radio you're looking at (or used last), plus admin tools. */
class RadioCommand(private val plugin: RadioTowersPlugin) : BasicCommand {
    private val service get() = plugin.service

    override fun execute(source: CommandSourceStack, args: Array<String>) {
        val sender = source.sender
        when (val sub = args.getOrNull(0)?.lowercase() ?: "help") {
            "help" -> help(sender)
            "give" -> give(sender, args)
            "reload" -> {
                if (!sender.hasPermission(RadioService.PERM_ADMIN)) return Text.error(sender, "No permission.")
                plugin.reload()
                Text.ok(sender, "Reloaded config.yml.")
            }
            else -> {
                val p = sender as? Player ?: return Text.error(sender, "Only players can do that.")
                val radio = service.target(p) ?: return Text.error(p, "Look at a radio first (or use one, then run the command).")
                val rest = args.drop(1).joinToString(" ").trim()
                val changes = sub in setOf("freq", "tune", "mic", "relay", "volume", "play", "skip", "pause", "stop", "loop")
                if (changes && !service.canConfigure(p, radio)) return Text.error(p, "Only ${radio.ownerName} can change this radio.")
                when (sub) {
                    "menu", "open" -> plugin.menu.open(p, radio)
                    "info" -> info(p, radio)
                    "freq", "tune" -> if (rest.isEmpty()) Text.info(p, "\"${radio.name}\" is on ${Settings.formatMhz(radio.frequencyKhz)}.") else tune(p, radio, rest)
                    "mic" -> {
                        val on = when (rest.lowercase()) { "on", "true" -> true; "off", "false" -> false; else -> !radio.micOn }
                        service.setMic(radio, on)
                        Text.ok(p, "Microphone ${if (on) "on: people near the radio are on the air" else "off"}.")
                    }
                    "relay" -> {
                        val on = when (rest.lowercase()) { "on", "true" -> true; "off", "false" -> false; else -> !radio.relay }
                        service.setRelay(radio, on)
                        Text.ok(p, "Relay ${if (on) "on: everything heard on ${Settings.formatMhz(radio.frequencyKhz)} is re-sent" else "off"}.")
                    }
                    "volume" -> {
                        val v = rest.removeSuffix("%").toIntOrNull() ?: return Text.error(p, "Usage: /radio volume <0-200>")
                        service.setVolume(radio, v)
                        Text.ok(p, "Volume ${radio.volume}%.")
                    }
                    "play" -> if (rest.isEmpty()) Text.error(p, "Usage: /radio play <link or search>") else plugin.media.enqueue(radio, rest, p)
                    "skip" -> { plugin.media.skip(radio); Text.ok(p, "Skipped.") }
                    "pause" -> Text.ok(p, if (plugin.media.togglePause(radio)) "Paused." else "Playing.")
                    "stop" -> { plugin.media.stop(radio); Text.ok(p, "Stopped and cleared the queue.") }
                    "loop" -> {
                        radio.loopMedia = !radio.loopMedia
                        plugin.store.markDirty()
                        Text.ok(p, "Loop ${if (radio.loopMedia) "on" else "off"}.")
                    }
                    "queue" -> plugin.menu.showQueue(p, radio)
                    "scan" -> plugin.signal.scan(p, radio) { "/radio freq $it" }
                    else -> help(sender)
                }
            }
        }
    }

    fun tune(p: Player, radio: Radio, input: String) {
        val khz = parseFrequency(p, input, plugin.settings) ?: return
        service.setFrequency(radio, khz)
        Text.ok(p, "\"${radio.name}\" tuned to ${Settings.formatMhz(radio.frequencyKhz)}.")
    }

    private fun info(p: Player, radio: Radio) {
        Text.info(p, "\"${radio.name}\" (id ${radio.id}, owner ${radio.ownerName}) at ${radio.coords()}")
        p.sendMessage(Component.text(
            " Frequency ${Settings.formatMhz(radio.frequencyKhz)}, mic ${if (radio.micOn) "on" else "off"}, " +
                "relay ${if (radio.relay) "on" else "off"}, volume ${radio.volume}%",
            NamedTextColor.GRAY,
        ))
        val antenna = radio.antenna
        p.sendMessage(Component.text(
            when {
                radio.cable == null -> " No antenna wired."
                antenna == null -> " Antenna problem: ${radio.antennaProblem ?: "checking..."}"
                else -> " Antenna: ${antenna.describe()}, ${"%.0f".format(radio.cableLength())} blocks of coax"
            },
            if (antenna != null) NamedTextColor.GREEN else NamedTextColor.RED,
        ))
        sendLinks(plugin, p, radio)
    }

    private fun help(sender: CommandSender) {
        Text.info(sender, "Radios - craft a Radio and Coax Cable, build a tower, tune in.")
        listOf(
            "/radio menu" to "open the radio's panel",
            "/radio info" to "antenna, links and signal strengths",
            "/radio freq <MHz>" to "tune (e.g. /radio freq 101.5)",
            "/radio mic [on|off]" to "broadcast voices near the radio",
            "/radio relay [on|off]" to "re-send everything heard on the frequency",
            "/radio volume <0-200>" to "speaker volume",
            "/radio play <link|search>" to "queue YouTube / Spotify / SoundCloud / streams",
            "/radio skip | pause | stop | loop | queue" to "control the music",
            "/radio scan" to "find stations on the air",
        ).forEach { (cmd, what) ->
            sender.sendMessage(Component.text(" $cmd", Text.ACCENT).append(Component.text(" - $what", NamedTextColor.GRAY)))
        }
        sender.sendMessage(Component.text(" Commands act on the radio you're looking at, or the one you used last.", NamedTextColor.DARK_GRAY))
        if (sender.hasPermission(RadioService.PERM_ADMIN)) {
            sender.sendMessage(Component.text(" /radio give <player> <radio|coax|portable> [n], /radio reload", NamedTextColor.GOLD))
        }
    }

    private fun give(sender: CommandSender, args: Array<String>) {
        if (!sender.hasPermission(RadioService.PERM_ADMIN)) return Text.error(sender, "No permission.")
        val target = args.getOrNull(1)?.let { Bukkit.getPlayerExact(it) } ?: return Text.error(sender, "Usage: /radio give <player> <radio|coax|portable> [amount]")
        val amount = args.getOrNull(3)?.toIntOrNull()?.coerceIn(1, 64) ?: 1
        val item = when (args.getOrNull(2)?.lowercase()) {
            "radio" -> plugin.items.radio(amount)
            "coax", "cable" -> plugin.items.coax(amount)
            "portable", "portable-radio" -> {
                // Portable radios don't stack, so each is its own item.
                repeat(amount) { service.give(target, plugin.items.portableRadio()) }
                return Text.ok(sender, "Gave ${target.name} $amount portable radio(s).")
            }
            else -> return Text.error(sender, "Item must be radio, coax or portable.")
        }
        service.give(target, item)
        Text.ok(sender, "Gave ${target.name} $amount ${args[2].lowercase()}.")
    }

    override fun suggest(source: CommandSourceStack, args: Array<String>): Collection<String> {
        val admin = source.sender.hasPermission(RadioService.PERM_ADMIN)
        val subs = listOf("help", "menu", "info", "freq", "mic", "relay", "volume", "play", "skip", "pause", "stop", "loop", "queue", "scan") +
            if (admin) listOf("give", "reload") else emptyList()
        return when {
            args.size <= 1 -> subs.filter { it.startsWith(args.getOrElse(0) { "" }.lowercase()) }
            (args[0].equals("mic", true) || args[0].equals("relay", true)) && args.size == 2 -> listOf("on", "off")
            args[0].equals("give", true) && admin && args.size == 2 -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[1], true) }
            args[0].equals("give", true) && admin && args.size == 3 -> listOf("radio", "coax", "portable")
            else -> emptyList()
        }
    }

    override fun permission(): String = RadioService.PERM_USE
}
