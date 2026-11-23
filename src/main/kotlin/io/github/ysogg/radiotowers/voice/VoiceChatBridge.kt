package io.github.ysogg.radiotowers.voice

import de.maxhenkel.voicechat.api.BukkitVoicechatService
import de.maxhenkel.voicechat.api.VoicechatApi
import de.maxhenkel.voicechat.api.VoicechatPlugin
import de.maxhenkel.voicechat.api.VoicechatServerApi
import de.maxhenkel.voicechat.api.audiochannel.AudioChannel
import de.maxhenkel.voicechat.api.events.EventRegistration
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent
import de.maxhenkel.voicechat.api.opus.OpusDecoder
import de.maxhenkel.voicechat.api.opus.OpusEncoder
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode
import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.audio.Speaker
import io.github.ysogg.radiotowers.audio.VoiceBackend
import io.github.ysogg.radiotowers.data.Radio
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Everything that touches the Simple Voice Chat API. Only loaded when the voicechat plugin is present.
 *
 * - Microphone packets from players near a radio with its mic on are decoded and handed to the audio engine.
 * - Each radio gets a locational audio channel (in the "Radios" volume category) that plays what it receives.
 */
class VoiceChatBridge(private val plugin: RadioTowersPlugin) : VoicechatPlugin, VoiceBackend {
    @Volatile private var api: VoicechatServerApi? = null
    private val decoders = ConcurrentHashMap<UUID, OpusDecoder>()

    override val ready: Boolean get() = api != null

    override fun getPluginId(): String = PLUGIN_ID

    override fun initialize(api: VoicechatApi) {}

    override fun registerEvents(registration: EventRegistration) {
        registration.registerEvent(VoicechatServerStartedEvent::class.java) { onStarted(it) }
        registration.registerEvent(VoicechatServerStoppedEvent::class.java) { onStopped() }
        registration.registerEvent(MicrophonePacketEvent::class.java) { onMicrophone(it) }
        registration.registerEvent(PlayerDisconnectedEvent::class.java) { e -> decoders.remove(e.playerUuid)?.close() }
    }

    private fun onStarted(event: VoicechatServerStartedEvent) {
        val server = event.voicechat
        server.registerVolumeCategory(
            server.volumeCategoryBuilder()
                .setId(CATEGORY)
                .setName("Radios")
                .setDescription("Sound coming out of radios")
                .setIcon(icon())
                .build()
        )
        api = server
        plugin.audio.dropSpeakers()
        plugin.logger.info("Connected to Simple Voice Chat: radios can talk.")
    }

    private fun onStopped() {
        api = null
        plugin.audio.dropSpeakers()
        decoders.values.forEach { runCatching { it.close() } }
        decoders.clear()
    }

    private fun onMicrophone(event: MicrophonePacketEvent) {
        val sender = event.senderConnection ?: return
        val uuid = sender.player.uuid
        val targets = plugin.audio.micTargets(uuid)
        if (targets.isEmpty()) return
        val server = api ?: return
        val opus = event.packet.opusEncodedData
        if (opus.isEmpty()) return
        val decoder = decoders.getOrPut(uuid) { server.createDecoder() }
        val pcm = synchronized(decoder) { runCatching { decoder.decode(opus) }.getOrNull() } ?: return
        plugin.audio.pushVoice(uuid, pcm, targets)
    }

    override fun createSpeaker(radio: Radio, range: Float): Speaker? {
        val server = api ?: return null
        val world = radio.world() ?: return null
        val channel = server.createLocationalAudioChannel(
            UUID.randomUUID(),
            server.fromServerLevel(world),
            server.createPosition(radio.pos.x + 0.5, radio.pos.y + 0.5, radio.pos.z + 0.5),
        ) ?: return null
        channel.category = CATEGORY
        channel.distance = range
        return ChannelSpeaker(channel, server.createEncoder(OpusEncoderMode.AUDIO))
    }

    override fun createHandheldSpeaker(holder: UUID, range: Float): Speaker? {
        val server = api ?: return null
        val player = plugin.server.getPlayer(holder) ?: return null
        val connection = server.getConnectionOf(holder)?.takeIf { it.isConnected } ?: return null
        // The holder hears it directly, like a handset at the ear. Entity audio is tagged with the entity as its
        // sender, which the holder's own client may drop, so they get their own channel.
        val ear = server.createStaticAudioChannel(UUID.randomUUID()) ?: return null
        ear.addTarget(connection)
        ear.category = CATEGORY
        val around = if (range > 0f) {
            server.createEntityAudioChannel(UUID.randomUUID(), server.fromEntity(player))?.apply {
                category = CATEGORY
                distance = range
                setFilter { it.uuid != holder }
            }
        } else null
        return HandheldSpeaker(
            ChannelSpeaker(ear, server.createEncoder(OpusEncoderMode.AUDIO)),
            around?.let { ChannelSpeaker(it, server.createEncoder(OpusEncoderMode.AUDIO)) },
        )
    }

    override fun shutdown() {
        onStopped()
    }

    private class HandheldSpeaker(private val ear: Speaker, private val around: Speaker?) : Speaker {
        override fun send(pcm: ShortArray) {
            ear.send(pcm)
            around?.send(pcm)
        }

        override fun flush() {
            ear.flush()
            around?.flush()
        }
    }

    private class ChannelSpeaker(private val channel: AudioChannel, private val encoder: OpusEncoder) : Speaker {
        override fun send(pcm: ShortArray) {
            if (encoder.isClosed) return
            channel.send(encoder.encode(pcm))
        }

        override fun flush() {
            channel.flush()
            if (!encoder.isClosed) encoder.resetState()
        }
    }

    /** A 16x16 radio mast for the volume slider. */
    private fun icon(): Array<IntArray> {
        val img = Array(16) { IntArray(16) }
        val metal = 0xFFB8B8B8.toInt()
        val copper = 0xFFE07B39.toInt()
        val wave = 0xFFFFB347.toInt()
        for (y in 4..15) img[y][7] = metal
        for (y in 9..15) { val spread = (y - 9) / 2; img[y][7 - spread] = metal; img[y][8 + spread] = metal }
        img[3][7] = copper; img[2][7] = copper
        listOf(2 to 4, 1 to 5, 1 to 9, 2 to 10, 4 to 3, 5 to 2, 4 to 11, 5 to 12).forEach { (y, x) -> img[y][x] = wave }
        return img
    }

    companion object {
        const val PLUGIN_ID = "simple_radio_towers"
        const val CATEGORY = "radios"

        /** Registers with Simple Voice Chat. Returns null when its service isn't available. */
        fun install(plugin: RadioTowersPlugin): VoiceChatBridge? {
            val service = plugin.server.servicesManager.load(BukkitVoicechatService::class.java) ?: return null
            val bridge = VoiceChatBridge(plugin)
            service.registerPlugin(bridge)
            return bridge
        }
    }
}
