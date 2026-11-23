package io.github.ysogg.radiotowers.voice

import io.github.ysogg.radiotowers.RadioTowersPlugin
import io.github.ysogg.radiotowers.audio.VoiceBackend

/**
 * The only door to [VoiceChatBridge]. Kept separate so the main plugin class never names a Simple Voice Chat
 * type, and so loads fine on servers without it.
 */
object VoiceHook {
    fun install(plugin: RadioTowersPlugin): VoiceBackend? = VoiceChatBridge.install(plugin)
}
