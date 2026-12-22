package com.airplay.streamer

import com.airplay.streamer.QuickConnectPolicy.ConnectionAction
import com.airplay.streamer.QuickConnectPolicy.Phase

fun runPolicyChecks(): Int {
    var checks = 0
    fun verify(expected: Boolean, label: String) { check(expected) { label }; checks++ }
    val ids = setOf("homepod", "other", "office")
    verify(QuickConnectPolicy.choose("homepod", ids, ids) == "homepod", "prefer saved")
    verify(QuickConnectPolicy.choose("homepod", ids, setOf("other")) == null, "offline favorite never changes")
    verify(QuickConnectPolicy.choose(null, setOf("office"), ids) == "office", "one saved")
    verify(QuickConnectPolicy.choose(null, setOf("office", "homepod"), ids) == null, "ambiguous saved")
    verify(QuickConnectPolicy.choose(null, emptySet(), ids) == null, "never choose stranger")
    verify(QuickConnectPolicy.choose("", emptySet(), emptySet()) == null, "empty list")

    // Exhaustively exercise 16 combinations of click preconditions.
    for (mask in 0 until 16) {
        val pending = mask and 1 != 0
        val permission = mask and 2 != 0
        val youtube = mask and 4 != 0
        val active = mask and 8 != 0
        val expected = when {
            !permission -> ConnectionAction.ASK_PERMISSIONS
            pending -> ConnectionAction.BUSY
            !youtube -> ConnectionAction.REQUIRE_YOUTUBE
            active -> ConnectionAction.OPEN_YOUTUBE
            else -> ConnectionAction.CONNECT
        }
        verify(QuickConnectPolicy.connectAction(pending, permission, youtube, active) == expected, "connect case $mask")
    }
    for (capture in listOf(true, false)) for (playing in listOf(true, false)) {
        verify(QuickConnectPolicy.readyToLaunch(capture, playing) == (capture && playing), "readyToLaunch $capture/$playing")
    }
    for (online in listOf(true, false)) for (pending in listOf(true, false)) {
        verify(QuickConnectPolicy.shouldEnableConnect(online, pending) == (online && !pending), "connect enabled $online/$pending")
    }
    for (capture in listOf(true, false)) for (pending in listOf(true, false)) {
        verify(QuickConnectPolicy.shouldEnableStop(capture, pending) == (capture || pending), "stop enabled $capture/$pending")
    }
    verify(QuickConnectPolicy.canAdjustRemoteVolume(true), "volume selected")
    verify(!QuickConnectPolicy.canAdjustRemoteVolume(false), "volume no selected")
    for (pct in listOf(-30, 0, 1, 10, 50, 99, 100, 200)) {
        val fraction = QuickConnectPolicy.volumeFraction(pct)
        verify(fraction in 0f..1f && kotlin.math.abs(fraction * 100 - pct.coerceIn(0, 100)) < .001f, "volume $pct")
    }
    fun phase(
        permissions: Boolean = true, pending: Boolean = false, streaming: Boolean = false, silence: Long = 0,
        reconnecting: Boolean = false, needsAction: Boolean = false, failed: Boolean = false, online: Boolean = true
    ) = QuickConnectPolicy.phase(permissions, pending, streaming, silence, reconnecting, needsAction, failed, online)
    verify(phase() == Phase.READY, "ready")
    verify(phase(online = false) == Phase.SEARCHING, "saved speaker offline is not ready")
    verify(phase(permissions = false) == Phase.NEEDS_PERMISSIONS, "permissions")
    verify(phase(pending = true) == Phase.CONNECTING, "connecting")
    verify(phase(failed = true) == Phase.FAILED, "a failure is not shown as streaming or ready")
    verify(phase(pending = true, failed = true) == Phase.CONNECTING, "retry hides the old failure")
    verify(phase(reconnecting = true) == Phase.RECONNECTING, "reconnecting")
    verify(phase(needsAction = true, pending = true) == Phase.NEEDS_ACTION, "pin or accept")
    verify(phase(streaming = true) == Phase.STREAMING, "streaming")
    verify(phase(streaming = true, silence = 7_999) == Phase.STREAMING, "short silence is normal")
    verify(phase(streaming = true, silence = 8_000) == Phase.STREAMING_SILENT, "long silence is reported")
    verify("«Дім»" in QuickConnectPolicy.explainFailure("SETUP rejected: 403"), "403 names the Home setting")
    verify("«Дім»" in QuickConnectPolicy.explainFailure("failed with 470"), "470 names the Home setting")
    verify("Wi-Fi" in QuickConnectPolicy.explainFailure("Can't reach HomePod"), "unreachable names the network")
    verify("«Дім»" !in QuickConnectPolicy.explainFailure("port 54031"), "digits inside a number are not a code")
    verify(QuickConnectPolicy.explainFailure(null).isNotBlank(), "unknown failure")

    // Groups of speakers.
    fun near(a: Float?, b: Float) = a != null && kotlin.math.abs(a - b) < .001f
    verify(SpeakerGroup.latencyMs(200, 1) == 200, "one speaker keeps the short buffer")
    verify(SpeakerGroup.latencyMs(200, 2) == SpeakerGroup.GROUP_LATENCY_MS, "a group gets the long buffer")
    verify(SpeakerGroup.latencyMs(3000, 2) == 3000, "a longer user setting wins")
    val rooms = mapOf("a" to .8f, "b" to .4f)
    val quieter = SpeakerGroup.scale(rooms, .4f)
    verify(near(quieter["a"], .4f) && near(quieter["b"], .2f), "group volume keeps the balance")
    val silent = SpeakerGroup.scale(rooms, 0f)
    verify(silent.values.all { it == 0f }, "group volume reaches zero")
    verify(SpeakerGroup.scale(silent, .5f).values.all { near(it, .5f) }, "group volume leaves zero")
    verify(SpeakerGroup.scale(rooms, 3f).values.all { it in 0f..1f }, "group volume is limited")
    verify(SpeakerGroup.scale(emptyMap(), .5f).isEmpty(), "no speakers")
    verify(near(SpeakerGroup.step(.98f, true), 1f) && near(SpeakerGroup.step(.02f, false), 0f), "key steps are limited")
    val saved = setOf("a", "b")
    verify(SpeakerGroup.autoStart(saved, emptySet(), setOf("a", "x"), false).isEmpty(), "tile waits for the group")
    verify(SpeakerGroup.autoStart(saved, emptySet(), setOf("a", "x"), true) == setOf("a"), "then starts what is there")
    verify(SpeakerGroup.autoStart(saved, setOf("x"), saved + "x", false) == saved, "tile starts the saved group")
    verify(SpeakerGroup.autoStart(emptySet(), emptySet(), saved, true).isEmpty(), "tile never picks a stranger")
    verify(SpeakerGroup.offset(0, true) == 10 && SpeakerGroup.offset(-500, false) == -500, "offset steps")
    val sentValues = mutableListOf<Float>()
    var wanted = .1f
    LatestOnly().run({ wanted }) { sentValues += it; if (wanted < .3f) wanted += .1f }
    verify(near(sentValues.last(), wanted) && sentValues.size == 3, "the newest volume is always sent")
    val many = LatestOnly()
    val target = java.util.concurrent.atomic.AtomicInteger()
    val delivered = java.util.concurrent.atomic.AtomicInteger(-1)
    (1..8).map { n ->
        kotlin.concurrent.thread {
            repeat(500) { target.set(n * 1000 + it); many.run({ target.get().toFloat() }) { v -> delivered.set(v.toInt()) } }
        }
    }.forEach { it.join() }
    verify(delivered.get() == target.get(), "parallel slider updates end on the last value")
    return checks
}

fun main() { println("PASS: ${runPolicyChecks()} JVM interaction policy checks") }
