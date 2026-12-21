package com.airplay.streamer

/** Pure policies shared by the UI and their JVM regression tests. */
internal object QuickConnectPolicy {
    enum class ConnectionAction { ASK_PERMISSIONS, BUSY, REQUIRE_YOUTUBE, OPEN_YOUTUBE, CONNECT }

    enum class Phase {
        NEEDS_PERMISSIONS, SEARCHING, READY, CONNECTING, NEEDS_ACTION, RECONNECTING,
        STREAMING, STREAMING_SILENT, FAILED
    }

    /** Digital silence longer than this while "streaming" is reported instead of hidden. */
    const val SILENCE_WARNING_MS = 8_000L

    /**
     * What the screen may claim. "Streaming" needs a speaker that is really playing:
     * capture alone also runs while the connection is failing.
     */
    fun phase(
        hasPermissions: Boolean,
        pending: Boolean,
        streaming: Boolean,
        silenceMs: Long,
        reconnecting: Boolean,
        needsAction: Boolean,
        failed: Boolean,
        targetOnline: Boolean
    ): Phase = when {
        streaming && silenceMs >= SILENCE_WARNING_MS -> Phase.STREAMING_SILENT
        streaming -> Phase.STREAMING
        needsAction -> Phase.NEEDS_ACTION
        pending -> Phase.CONNECTING
        reconnecting -> Phase.RECONNECTING
        failed -> Phase.FAILED
        !hasPermissions -> Phase.NEEDS_PERMISSIONS
        targetOnline -> Phase.READY
        else -> Phase.SEARCHING
    }

    /** Plain explanation of an engine error; the technical text stays in the diagnostics. */
    fun explainFailure(message: String?): String {
        val text = message.orEmpty()
        return when {
            Regex("\\b(403|470)\\b").containsMatchIn(text) ->
                "HomePod відхилив доступ. У застосунку «Дім» на iPhone дозволь доступ до колонок усім у цій самій мережі та вимкни пароль."
            text.contains("reach", ignoreCase = true) || text.contains("not responding", ignoreCase = true) ->
                "HomePod не відповідає. Перевір, що телефон і колонка в одній Wi-Fi мережі, а VPN вимкнено."
            else -> "Не вдалося з’єднатися з HomePod. Спробуй ще раз або скопіюй діагностику."
        }
    }

    fun choose(preferred: String?, last: Set<String>, online: Set<String>): String? {
        if (!preferred.isNullOrBlank()) return preferred.takeIf { it in online }
        return last.intersect(online).singleOrNull()
    }

    fun connectAction(
        pending: Boolean,
        hasPermissions: Boolean,
        youtubeInstalled: Boolean,
        alreadyPlayingOnTarget: Boolean
    ): ConnectionAction = when {
        !hasPermissions -> ConnectionAction.ASK_PERMISSIONS
        pending -> ConnectionAction.BUSY
        !youtubeInstalled -> ConnectionAction.REQUIRE_YOUTUBE
        alreadyPlayingOnTarget -> ConnectionAction.OPEN_YOUTUBE
        else -> ConnectionAction.CONNECT
    }

    fun readyToLaunch(capturing: Boolean, receiverPlaying: Boolean): Boolean =
        capturing && receiverPlaying

    fun shouldEnableConnect(targetOnline: Boolean, pending: Boolean): Boolean = targetOnline && !pending
    fun shouldEnableStop(capturing: Boolean, pending: Boolean): Boolean = capturing || pending
    fun canAdjustRemoteVolume(targetSelected: Boolean): Boolean = targetSelected
    fun volumeFraction(percent: Int): Float = percent.coerceIn(0, 100) / 100f
}
