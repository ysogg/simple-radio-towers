package io.github.ysogg.radiotowers.listener

import io.github.ysogg.radiotowers.RadioService
import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.Settings
import io.github.ysogg.radiotowers.Text
import io.github.ysogg.radiotowers.antenna.AntennaScanner
import io.github.ysogg.radiotowers.data.Radio
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockDispenseEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.entity.PlayerLeashEntityEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot

/** Placing, breaking and protecting radios and cable ends, and the right-click actions. */
class RadioListener(private val plugin: RadioTowersPlugin) : Listener {
    private val items get() = plugin.items
    private val service get() = plugin.service
    private val store get() = plugin.store

    private fun radioAt(block: Block): Radio? = store.radioAt(block.world.uid, block.x, block.y, block.z)

    private fun attachedAt(block: Block): Radio? = store.radioAttachedAt(block.world.uid, block.x, block.y, block.z)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlace(event: BlockPlaceEvent) {
        if (!items.isRadio(event.itemInHand)) return
        val player = event.player
        if (!player.hasPermission(RadioService.PERM_USE)) {
            event.isCancelled = true
            return
        }
        // A stale record can be left behind if the head was removed by something we never heard about.
        radioAt(event.blockPlaced)?.let { service.remove(it) }
        val name = Text.toPlain(event.itemInHand.itemMeta.displayName())
        val radio = service.place(player, event.blockPlaced, name, items.storedFrequency(event.itemInHand))
        if (radio == null) {
            // MONITOR cannot un-place cleanly, so undo it by hand and give the item back.
            event.blockPlaced.type = Material.AIR
            if (player.gameMode != GameMode.CREATIVE) service.give(player, event.itemInHand.clone().apply { amount = 1 })
            return
        }
        Text.ok(player, "Placed \"${radio.name}\" on ${Settings.formatMhz(radio.frequencyKhz)}. Right-click it to tune; wire it to a tower with a Coax Cable.")
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBreak(event: BlockBreakEvent) {
        val player = event.player
        val radio = radioAt(event.block)
        if (radio != null) {
            if (!service.canBreak(player, radio)) {
                event.isCancelled = true
                Text.error(player, "This radio belongs to ${radio.ownerName}.")
                return
            }
            event.isDropItems = false
            val drops = service.remove(radio)
            if (player.gameMode != GameMode.CREATIVE) service.drop(event.block.location.add(0.5, 0.5, 0.5), drops)
            return
        }
        val wired = attachedAt(event.block) ?: return
        service.disconnect(wired)?.let { coax ->
            if (player.gameMode != GameMode.CREATIVE) service.drop(event.block.location.add(0.5, 0.5, 0.5), listOf(coax))
        }
        Text.info(player, "You cut the coax to \"${wired.name}\".")
    }

    private fun destroyByExplosion(blocks: MutableList<Block>) {
        val it = blocks.iterator()
        while (it.hasNext()) {
            val block = it.next()
            val radio = radioAt(block)
            if (radio != null) {
                it.remove()
                val drops = service.remove(radio)
                block.type = Material.AIR
                service.drop(block.location.add(0.5, 0.5, 0.5), drops)
                continue
            }
            attachedAt(block)?.let { wired -> service.disconnect(wired)?.let { coax -> service.drop(block.location.add(0.5, 0.5, 0.5), listOf(coax)) } }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onEntityExplode(event: EntityExplodeEvent) = destroyByExplosion(event.blockList())

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBlockExplode(event: BlockExplodeEvent) = destroyByExplosion(event.blockList())

    @EventHandler(ignoreCancelled = true)
    fun onPistonExtend(event: BlockPistonExtendEvent) {
        if (event.blocks.any { radioAt(it) != null || attachedAt(it) != null }) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onPistonRetract(event: BlockPistonRetractEvent) {
        if (event.blocks.any { radioAt(it) != null || attachedAt(it) != null }) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onDispense(event: BlockDispenseEvent) {
        // A dispensed head would become a radio block nobody registered.
        if (items.isRadio(event.item)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    fun onPlacePortableRadio(event: BlockPlaceEvent) {
        // The portable radio is a head item, but it's a handheld: never a block.
        if (items.isPortableRadio(event.itemInHand)) event.isCancelled = true
    }

    /** Right-click with a portable radio (main hand, or off hand with nothing in the main hand) opens its panel. */
    @EventHandler(priority = EventPriority.HIGH)
    fun onPortableRadioUse(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        val p = event.player
        val main = p.inventory.itemInMainHand
        val usingPortableRadio = when (event.hand) {
            EquipmentSlot.HAND -> items.isPortableRadio(main)
            // Right-clicking a radio with an empty main hand opens the radio, not the portable radio.
            EquipmentSlot.OFF_HAND -> items.isPortableRadio(p.inventory.itemInOffHand) && main.type.isAir &&
                event.clickedBlock?.let { radioAt(it) } == null
            else -> false
        }
        if (!usingPortableRadio) return
        event.isCancelled = true
        if (!p.hasPermission(RadioService.PERM_USE)) return
        val portableRadio = plugin.portableRadios.held(p) ?: return Text.info(p, "It's still switching on; try again.")
        plugin.portableRadioMenu.open(p, portableRadio)
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND || event.action != Action.RIGHT_CLICK_BLOCK) return
        if (items.isPortableRadio(event.item)) return
        val block = event.clickedBlock ?: return
        val player = event.player
        val hand = event.item
        val holdingCoax = items.isCoax(hand)
        val radio = radioAt(block)

        if (holdingCoax) {
            event.isCancelled = true
            if (!player.hasPermission(RadioService.PERM_USE)) return
            val pending = service.pendingFor(player)
            when {
                radio != null && pending is RadioService.Pending.FromMast && pending.world == block.world.uid ->
                    service.connect(player, radio, block.world.getBlockAt(pending.pos.x, pending.pos.y, pending.pos.z))
                radio != null -> service.startFromRadio(player, radio)
                AntennaScanner.isAttachable(block) && pending is RadioService.Pending.FromRadio -> {
                    val from = store.radio(pending.radioId)
                    if (from == null) { service.clearPending(player); Text.error(player, "That radio is gone.") }
                    else service.connect(player, from, block)
                }
                AntennaScanner.isAttachable(block) -> service.startFromMast(player, block)
                else -> Text.info(player, "Right-click a radio, then the mast of a tower (bars, chain, wall, fence or an upright lightning rod).")
            }
            return
        }

        if (radio == null) return
        // Let people build against the radio while sneaking.
        if (player.isSneaking && hand != null && hand.type.isBlock && !hand.type.isAir) return
        event.isCancelled = true
        if (!player.hasPermission(RadioService.PERM_USE)) return
        service.markUsed(player, radio)
        plugin.menu.open(player, radio)
    }

    @EventHandler(ignoreCancelled = true)
    fun onInteractEntity(event: PlayerInteractEntityEvent) {
        // A coax cable is not a leash.
        val item = event.player.inventory.getItem(event.hand)
        if (items.isCoax(item)) event.isCancelled = true
    }

    @EventHandler(ignoreCancelled = true)
    fun onLeash(event: PlayerLeashEntityEvent) {
        if (items.isCoax(event.player.inventory.getItem(event.hand))) event.isCancelled = true
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        if (plugin.settings.recipesEnabled) event.player.discoverRecipes(listOf(items.radioRecipeKey, items.coaxRecipeKey, items.portableRadioRecipeKey))
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        plugin.audio.playerGone(event.player.uniqueId)
        service.clearPending(event.player)
    }
}
