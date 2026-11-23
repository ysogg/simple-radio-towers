package io.github.ysogg.radiotowers.item

import com.destroystokyo.paper.profile.ProfileProperty
import io.github.ysogg.radiotowers.Settings
import io.github.ysogg.radiotowers.Text
import io.github.ysogg.radiotowers.antenna.AntennaScanner
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.RecipeChoice
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.inventory.meta.SkullMeta
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import java.util.Base64
import java.util.UUID

/**
 * The craftable items: the radio (a textured player head), the coax cable (a lead) that wires it to a tower, and the
 * handheld portable radio (another head, which is never placed).
 */
class Items(private val plugin: JavaPlugin, private val texture: String, private val portableRadioTexture: String) {
    val itemTypeKey = NamespacedKey(plugin, "item")
    val frequencyKey = NamespacedKey(plugin, "frequency_khz")
    val volumeKey = NamespacedKey(plugin, "volume")
    val modeKey = NamespacedKey(plugin, "mic_mode")
    val portableRadioIdKey = NamespacedKey(plugin, "portable_radio_id")
    val radioRecipeKey = NamespacedKey(plugin, "radio")
    val coaxRecipeKey = NamespacedKey(plugin, "coax_cable")
    val portableRadioRecipeKey = NamespacedKey(plugin, "portable_radio")

    fun radio(amount: Int = 1): ItemStack {
        val item = ItemStack(Material.PLAYER_HEAD, amount)
        val meta = item.itemMeta as SkullMeta
        meta.playerProfile = radioProfile()
        meta.displayName(Text.item(RADIO_NAME, Text.ACCENT))
        meta.lore(
            listOf(
                Text.item("Place it, then right-click it to tune.", NamedTextColor.GRAY),
                Text.item("Wire it to a tower with a Coax Cable", NamedTextColor.GRAY),
                Text.item("to reach other radios far away.", NamedTextColor.GRAY),
                Text.item("Rename it in an anvil to name the station.", NamedTextColor.DARK_GRAY),
            )
        )
        meta.persistentDataContainer.set(itemTypeKey, PersistentDataType.STRING, TYPE_RADIO)
        item.itemMeta = meta
        return item
    }

    /** A radio item that remembers the name and frequency of the radio it was picked up from. */
    fun radio(named: String?, frequencyKhz: Int?): ItemStack {
        val item = radio(1)
        item.editMeta { meta ->
            if (!named.isNullOrBlank() && named != RADIO_NAME) meta.displayName(Text.item(named, Text.ACCENT))
            if (frequencyKhz != null) {
                meta.persistentDataContainer.set(frequencyKey, PersistentDataType.INTEGER, frequencyKhz)
                meta.lore((meta.lore() ?: emptyList()) + Text.item("Tuned to ${Settings.formatMhz(frequencyKhz)}", NamedTextColor.YELLOW))
            }
        }
        return item
    }

    fun storedFrequency(item: ItemStack?): Int? =
        item?.takeIf { it.hasItemMeta() }?.itemMeta?.persistentDataContainer?.get(frequencyKey, PersistentDataType.INTEGER)

    fun coax(amount: Int = 1): ItemStack {
        val item = ItemStack(Material.LEAD, amount)
        item.editMeta { meta ->
            meta.displayName(Text.item(COAX_NAME, NamedTextColor.GOLD))
            meta.lore(
                listOf(
                    Text.item("Right-click a radio, then right-click", NamedTextColor.GRAY),
                    Text.item("the mast of a tower (or the other way round).", NamedTextColor.GRAY),
                    Text.item("Longer runs lose a little signal.", NamedTextColor.DARK_GRAY),
                )
            )
            meta.setEnchantmentGlintOverride(true)
            meta.persistentDataContainer.set(itemTypeKey, PersistentDataType.STRING, TYPE_COAX)
        }
        return item
    }

    fun portableRadio(): ItemStack {
        val item = ItemStack(Material.PLAYER_HEAD, 1)
        val meta = item.itemMeta as SkullMeta
        meta.playerProfile = profile(PORTABLE_RADIO_PROFILE_ID, "srtportable", portableRadioTexture)
        meta.displayName(Text.item(PORTABLE_RADIO_NAME, NamedTextColor.GREEN))
        meta.lore(
            listOf(
                Text.item("Hold it (either hand) to listen in.", NamedTextColor.GRAY),
                Text.item("Sneak to talk. Right-click for settings.", NamedTextColor.GRAY),
                Text.item("Reaches further from high ground.", NamedTextColor.DARK_GRAY),
            )
        )
        meta.setMaxStackSize(1)
        meta.persistentDataContainer.set(itemTypeKey, PersistentDataType.STRING, TYPE_PORTABLE_RADIO)
        item.itemMeta = meta
        return item
    }

    fun isRadio(item: ItemStack?): Boolean = typeOf(item) == TYPE_RADIO

    fun isPortableRadio(item: ItemStack?): Boolean = typeOf(item) == TYPE_PORTABLE_RADIO

    fun isCoax(item: ItemStack?): Boolean = typeOf(item) == TYPE_COAX

    private fun typeOf(item: ItemStack?): String? {
        if (item == null || item.type.isAir || !item.hasItemMeta()) return null
        return item.itemMeta.persistentDataContainer.get(itemTypeKey, PersistentDataType.STRING)
    }

    private fun radioProfile() = profile(PROFILE_ID, "srtradio", texture)

    private fun profile(id: UUID, name: String, texture: String) = Bukkit.createProfile(id, name).apply {
        val json = """{"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/$texture"}}}"""
        setProperty(ProfileProperty("textures", Base64.getEncoder().encodeToString(json.toByteArray())))
    }

    fun registerRecipes() {
        unregisterRecipes()
        val rods = Material.entries.filter { it.isItem && AntennaScanner.isRod(it) }
        // L = lightning rod (the whip antenna), C = copper ingot, N = note block (the speaker), I = iron ingot, R = redstone
        val radio = ShapedRecipe(radioRecipeKey, radio(1)).apply {
            shape(" L ", "CNC", "IRI")
            setIngredient('L', RecipeChoice.MaterialChoice(rods))
            setIngredient('C', Material.COPPER_INGOT)
            setIngredient('N', Material.NOTE_BLOCK)
            setIngredient('I', Material.IRON_INGOT)
            setIngredient('R', Material.REDSTONE)
        }
        // C = copper ingot (the core), L = lead (the jacket), B = black dye (the outer sheath)
        val coax = ShapedRecipe(coaxRecipeKey, coax(2)).apply {
            shape("CL", "LB")
            setIngredient('C', Material.COPPER_INGOT)
            setIngredient('L', Material.LEAD)
            setIngredient('B', Material.BLACK_DYE)
        }
        // L = lightning rod (the aerial), I = iron ingot, N = note block (the speaker), R = redstone, C = copper ingot
        val portableRadio = ShapedRecipe(portableRadioRecipeKey, portableRadio()).apply {
            shape(" L ", "INI", "IRC")
            setIngredient('L', RecipeChoice.MaterialChoice(rods))
            setIngredient('I', Material.IRON_INGOT)
            setIngredient('N', Material.NOTE_BLOCK)
            setIngredient('R', Material.REDSTONE)
            setIngredient('C', Material.COPPER_INGOT)
        }
        Bukkit.addRecipe(radio)
        Bukkit.addRecipe(coax)
        Bukkit.addRecipe(portableRadio)
        Bukkit.updateRecipes()
    }

    fun unregisterRecipes() {
        Bukkit.removeRecipe(radioRecipeKey)
        Bukkit.removeRecipe(coaxRecipeKey)
        Bukkit.removeRecipe(portableRadioRecipeKey)
    }

    companion object {
        const val RADIO_NAME = "Radio"
        const val COAX_NAME = "Coax Cable"
        const val PORTABLE_RADIO_NAME = "Portable Radio"
        private const val TYPE_PORTABLE_RADIO = "portable_radio"
        private val PORTABLE_RADIO_PROFILE_ID: UUID = UUID.fromString("8c2d4e61-0f3a-4b7e-9d15-6a0e2c7b4f88")
        private const val TYPE_RADIO = "radio"
        private const val TYPE_COAX = "coax"
        /** Fixed so every radio item stacks with every other. */
        private val PROFILE_ID: UUID = UUID.fromString("3b7f0c2a-9e4d-4c15-8a6b-52f1d0e7a9c3")
    }
}
