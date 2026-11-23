package io.github.ysogg.radiotowers

import io.github.ysogg.radiotowers.antenna.TowerWatcher
import io.github.ysogg.radiotowers.audio.AudioEngine
import io.github.ysogg.radiotowers.cable.CableRenderer
import io.github.ysogg.radiotowers.data.RadioStore
import io.github.ysogg.radiotowers.data.Transceiver
import io.github.ysogg.radiotowers.item.Items
import io.github.ysogg.radiotowers.listener.RadioListener
import io.github.ysogg.radiotowers.media.MediaService
import io.github.ysogg.radiotowers.menu.ChatPrompts
import io.github.ysogg.radiotowers.menu.RadioMenu
import io.github.ysogg.radiotowers.menu.SignalPanel
import io.github.ysogg.radiotowers.menu.PortableRadioMenu
import io.github.ysogg.radiotowers.propagation.Propagation
import io.github.ysogg.radiotowers.voice.VoiceHook
import io.github.ysogg.radiotowers.portable.PortableRadioService
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID

class RadioTowersPlugin : JavaPlugin() {
    lateinit var settings: Settings
        private set
    lateinit var store: RadioStore
        private set
    lateinit var items: Items
        private set
    lateinit var service: RadioService
        private set
    lateinit var propagation: Propagation
        private set
    lateinit var audio: AudioEngine
        private set
    lateinit var media: MediaService
        private set
    lateinit var cables: CableRenderer
        private set
    lateinit var menu: RadioMenu
        private set
    lateinit var prompts: ChatPrompts
        private set
    lateinit var command: RadioCommand
        private set
    lateinit var portableRadios: PortableRadioService
        private set
    lateinit var portableRadioMenu: PortableRadioMenu
        private set
    lateinit var portableRadioCommand: PortableRadioCommand
        private set
    lateinit var signal: SignalPanel
        private set
    lateinit var towers: TowerWatcher
        private set

    private val tasks = ArrayList<BukkitTask>()
    private var lastPropagation = 0L
    private var statusCounter = 0

    /** Have the next once-a-second check work out the links, instead of waiting for update-seconds. */
    fun requestPropagationUpdate() { lastPropagation = 0L }

    /** A placed radio or a held portable radio, by id. */
    fun transceiver(id: String): Transceiver? = store.radio(id) ?: portableRadios.byId(id)

    override fun onEnable() {
        saveDefaultConfig()
        settings = Settings.load(config)
        store = RadioStore(this).also { it.load(settings.defaultFrequencyKhz, settings::clampFrequency) }
        items = Items(this, settings.headTexture, settings.portableRadioTexture)
        service = RadioService(this)
        portableRadios = PortableRadioService(this)
        portableRadioMenu = PortableRadioMenu(this)
        portableRadioCommand = PortableRadioCommand(this)
        signal = SignalPanel(this)
        propagation = Propagation(this)
        towers = TowerWatcher(this)
        audio = AudioEngine(this)
        media = MediaService(this)
        cables = CableRenderer(this)
        menu = RadioMenu(this)
        prompts = ChatPrompts(this)
        command = RadioCommand(this)
        store.queueSnapshot = { media.snapshot(it) }

        if (settings.recipesEnabled) items.registerRecipes()
        listOf(RadioListener(this), towers, menu, portableRadioMenu, prompts).forEach { server.pluginManager.registerEvents(it, this) }
        registerCommand("radio", "Radios and radio towers", listOf("radios", "srt"), command)
        registerCommand("portable", "Portable radio controls", listOf("portableradio", "pr"), portableRadioCommand)

        runCatching { media.start() }.onFailure { logger.severe("Media playback (YouTube etc.) could not start: $it") }
        audio.start()
        hookVoiceChat()
        startTasks()
        towers.markAll()
        logger.info("Loaded ${store.radios().size} radios.")
    }

    override fun onDisable() {
        if (::store.isInitialized) store.saveNow(async = false)
        if (::audio.isInitialized) { audio.stop(); audio.voice?.shutdown() }
        if (::media.isInitialized) media.shutdown()
        if (::cables.isInitialized) cables.removeAll()
        if (::items.isInitialized) items.unregisterRecipes()
    }

    fun reload() {
        reloadConfig()
        settings = Settings.load(config)
        items.unregisterRecipes()
        items = Items(this, settings.headTexture, settings.portableRadioTexture)
        if (settings.recipesEnabled) items.registerRecipes()
        propagation.clear()
        startTasks()
        towers.markAll()
        cables.removeAll()
        cables.tick()
    }

    private fun hookVoiceChat() {
        if (server.pluginManager.getPlugin("voicechat") == null) {
            logger.warning("Simple Voice Chat isn't installed: radios will work, but nobody will hear them. Install it from modrinth.com/plugin/simple-voice-chat.")
            return
        }
        audio.voice = runCatching { VoiceHook.install(this) }
            .onFailure { logger.severe("Could not hook into Simple Voice Chat: $it") }
            .getOrNull()
    }

    private fun startTasks() {
        tasks.forEach { it.cancel() }
        tasks.clear()
        val sched = server.scheduler
        // Where every player is, for the microphone and speaker range checks off the main thread.
        tasks += sched.runTaskTimer(this, Runnable {
            val seen = HashSet<UUID>()
            for (p in server.onlinePlayers) {
                val l = p.eyeLocation
                audio.positions[p.uniqueId] = AudioEngine.PlayerPos(p.world.uid, l.x, l.y, l.z)
                seen += p.uniqueId
            }
            audio.positions.keys.removeIf { it !in seen }
            portableRadios.tick(showStatus = (++statusCounter % 5) == 0)
        }, 1L, 2L)
        tasks += sched.runTaskTimer(this, Runnable { audio.syncFromMain() }, 5L, 10L)
        // Every update-seconds, or every second while anyone is carrying a portable radio (they move).
        tasks += sched.runTaskTimer(this, Runnable {
            val now = System.currentTimeMillis()
            if (now - lastPropagation >= settings.updateSeconds * 1000L - 50 || portableRadios.active().isNotEmpty()) {
                lastPropagation = now
                propagation.update()
            }
        }, 20L, 20L)
        tasks += sched.runTaskTimer(this, Runnable { cables.tick() }, 40L, 40L)
        tasks += sched.runTaskTimer(this, Runnable { menu.refreshOpen(); portableRadioMenu.refreshOpen() }, 20L, 20L)
    }
}
