package io.github.ysogg.radiotowers

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.command.CommandSender

/** Small helpers so messages read the same everywhere. */
object Text {
    val ACCENT: TextColor = TextColor.color(0xFFB347)
    private val PREFIX: Component = Component.text("[Radio] ", ACCENT)

    /** Item names and lore are italic by default; this turns that off. */
    fun item(text: String, color: TextColor = NamedTextColor.WHITE): Component =
        Component.text(text, color).decoration(TextDecoration.ITALIC, false)

    fun info(to: CommandSender, text: String) = to.sendMessage(PREFIX.append(Component.text(text, NamedTextColor.GRAY)))

    fun ok(to: CommandSender, text: String) = to.sendMessage(PREFIX.append(Component.text(text, NamedTextColor.GREEN)))

    fun error(to: CommandSender, text: String) = to.sendMessage(PREFIX.append(Component.text(text, NamedTextColor.RED)))

    fun send(to: CommandSender, component: Component) = to.sendMessage(PREFIX.append(component))

    fun toPlain(component: Component?): String =
        if (component == null) "" else PlainTextComponentSerializer.plainText().serialize(component)

    /** A 10-character bar such as "▮▮▮▮▮▮▯▯▯▯" for a 0..1 value. */
    fun bar(value: Double, width: Int = 10): String {
        val filled = (value.coerceIn(0.0, 1.0) * width).toInt()
        return "▮".repeat(filled) + "▯".repeat(width - filled)
    }

    fun percent(value: Double): String = "${(value.coerceIn(0.0, 1.0) * 100).toInt()}%"

    fun duration(ms: Long): String {
        if (ms <= 0 || ms == Long.MAX_VALUE) return "live"
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
