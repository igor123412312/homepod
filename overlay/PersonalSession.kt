package com.airplay.streamer

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tells the launcher that the invisible consent screen closed without starting capture.
 * Without this the launcher waited the full connect timeout after "Cancel".
 */
object ConsentSignal {
    private val _refusals = MutableStateFlow(0)
    /** Increases by one on every refusal. */
    val refusals: StateFlow<Int> = _refusals.asStateFlow()

    fun refused() {
        _refusals.value += 1
    }
}

/**
 * Pauses the music app without notification access. Upstream pauses through
 * MediaSessionManager, which needs the notification listener this build does not declare,
 * so music carried on from the phone speaker after "Stop".
 *
 * Taking permanent audio focus is the public way to ask a player to pause. It is given back
 * at once; a player that lost focus permanently does not resume by itself.
 */
object LocalPlayer {
    fun pause(context: Context) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (!audio.isMusicActive) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener { }
            .build()
        if (audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            audio.abandonAudioFocusRequest(request)
        }
    }
}
