package io.github.ysogg.radiotowers.menu

import io.github.ysogg.radiotowers.Text
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Material
import org.bukkit.inventory.ItemStack

internal fun loreLines(vararg l: Pair<String, TextColor>): List<Component> = l.map { (t, c) -> Text.item(t, c) }

internal fun icon(type: Material, name: String, vararg lore: Pair<String, TextColor>): ItemStack =
    icon(type, name, NamedTextColor.WHITE, *lore)

internal fun icon(type: Material, name: String, color: TextColor, vararg lore: Pair<String, TextColor>): ItemStack =
    ItemStack(type).apply {
        editMeta {
            it.displayName(Text.item(name, color))
            if (lore.isNotEmpty()) it.lore(loreLines(*lore))
        }
    }
