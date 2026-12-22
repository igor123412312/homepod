package com.airplay.streamer

import java.util.concurrent.atomic.AtomicBoolean

/** Rules for playing on several speakers at once. No Android types, so the JVM tests cover them. */
internal object SpeakerGroup {
    /**
     * Several speakers need a longer buffer than one. Every second each speaker is told which
     * sample to play now; with the engine's default of 200 ms a small delay makes a speaker
     * miss that moment and stay silent until the next one.
     */
    const val GROUP_LATENCY_MS = 1_500
    const val MAX_OFFSET_MS = 500
    const val OFFSET_STEP_MS = 10

    /** How many speakers the user is starting now, so the buffer is right from the first packet. */
    @Volatile var expected = 1

    fun latencyMs(base: Int, speakers: Int): Int =
        if (speakers > 1) maxOf(base, GROUP_LATENCY_MS) else base

    /** Moves the whole group to [target] (the loudest speaker) and keeps the balance between rooms. */
    fun scale(base: Map<String, Float>, target: Float): Map<String, Float> {
        val goal = target.coerceIn(0f, 1f)
        val loudest = base.values.maxOrNull() ?: return emptyMap()
        return base.mapValues { (_, volume) ->
            if (loudest <= 0.001f) goal else (volume * goal / loudest).coerceIn(0f, 1f)
        }
    }

    fun step(current: Float, up: Boolean): Float = (current + if (up) 0.05f else -0.05f).coerceIn(0f, 1f)

    /**
     * Speakers for a one-tap start: only ones the user chose before, never a stranger.
     * Waits for the whole group unless [waited] says that enough time has passed.
     */
    fun autoStart(saved: Set<String>, last: Set<String>, online: Set<String>, waited: Boolean): Set<String> {
        val wanted = saved.ifEmpty { last }
        val present = wanted intersect online
        return if (present.size == wanted.size || waited) present else emptySet()
    }

    fun offset(current: Int, later: Boolean): Int =
        (current + if (later) OFFSET_STEP_MS else -OFFSET_STEP_MS).coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)
}

/**
 * Sends a changing value one request at a time and always ends on the newest one. Without it
 * a slider starts a request per step, and they queue behind each other on the speaker.
 */
internal class LatestOnly {
    private val busy = AtomicBoolean(false)

    fun run(current: () -> Float, send: (Float) -> Unit) {
        while (busy.compareAndSet(false, true)) {
            var sent: Float
            try {
                do { sent = current(); send(sent) } while (current() != sent)
            } finally {
                busy.set(false)
            }
            if (current() == sent) return
        }
    }
}
