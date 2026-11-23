package io.github.ysogg.radiotowers.menu

import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.Text
import io.papermc.paper.event.player.AsyncChatEvent
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Asks a player to type something in chat (a link or a frequency) and swallows the answer so nobody else sees it. */
class ChatPrompts(private val plugin: RadioTowersPlugin) : Listener {
    private class Prompt(val expiresAt: Long, val onAnswer: (String) -> Unit)

    private val pending = ConcurrentHashMap<UUID, Prompt>()

    /** [onAnswer] runs on the main thread. */
    fun ask(player: Player, question: String, timeoutSeconds: Int = 60, onAnswer: (String) -> Unit) {
        pending[player.uniqueId] = Prompt(System.currentTimeMillis() + timeoutSeconds * 1000L, onAnswer)
        Text.info(player, question)
        Text.info(player, "Type it in chat (only you will see it), or type \"cancel\".")
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onChat(event: AsyncChatEvent) {
        val player = event.player
        val prompt = pending.remove(player.uniqueId) ?: return
        event.isCancelled = true
        if (System.currentTimeMillis() > prompt.expiresAt) {
            Text.error(player, "That prompt timed out; your message was not sent.")
            return
        }
        val answer = Text.toPlain(event.message()).trim()
        if (answer.equals("cancel", ignoreCase = true)) {
            Text.info(player, "Cancelled.")
            return
        }
        Bukkit.getScheduler().runTask(plugin, Runnable {
            runCatching { prompt.onAnswer(answer) }.onFailure { plugin.logger.warning("Chat prompt failed: $it") }
        })
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) { pending.remove(event.player.uniqueId) }
}
