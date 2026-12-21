package com.airplay.streamer

import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import com.airplay.streamer.util.LogServer
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.airplay.streamer.discovery.AirPlayDevice
import com.airplay.streamer.discovery.DiscoveryRepository
import com.airplay.streamer.engine.SinkFactory
import com.airplay.streamer.engine.SpeakerStatus
import com.airplay.streamer.engine.Transport
import com.airplay.streamer.service.AudioCaptureService
import com.airplay.streamer.service.StreamController
import com.airplay.streamer.util.Prefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Minimal Samsung-facing one-touch controller for the unmodified upstream AirPlay sender.
 * Does not bypass MediaProjection. Connecting is always explicitly initiated by the user
 * (main button or Quick Settings tile). The actual consent prompt belongs to upstream.
 */
class HomePodMusicLauncherActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_QUICK_CONNECT = "ua.homepodmusic.extra.QUICK_CONNECT"
        private const val YTM_PACKAGE = "com.google.android.apps.youtube.music"
        private const val STORE = "homepod_music_ui"
        private const val KEY_FAVORITE = "favorite_speaker"
        private const val KEY_STARTED_AT = "started_at"
        private const val KEY_PENDING = "pendingYoutubeLaunch"
        private const val KEY_TARGET = "pendingTarget"
        private const val KEY_QUICK_START = "quickStart"
        private const val CONNECT_TIMEOUT_MS = 60_000L
    }

    private val prefs by lazy { Prefs(this) }
    private val repository by lazy { DiscoveryRepository.getInstance(this) }
    private val bg = Color.rgb(9, 14, 27)
    private val white = Color.rgb(247, 249, 255)
    private val secondary = Color.rgb(163, 181, 206)
    private val accent = Color.rgb(126, 183, 255)
    private val surface = Color.rgb(20, 31, 50)
    private val surfaceRaised = Color.rgb(29, 46, 71)
    private val success = Color.rgb(116, 229, 183)
    private val warning = Color.rgb(255, 190, 120)
    private lateinit var status: TextView
    private lateinit var chosen: TextView
    private lateinit var stepLabel: TextView
    private lateinit var discoveryCount: TextView
    private lateinit var connectButton: Button
    private lateinit var stopButton: Button
    private lateinit var volumeBar: SeekBar
    private lateinit var volumeLabel: TextView
    private lateinit var speakersBox: LinearLayout
    private var discovered: List<AirPlayDevice> = emptyList()
    private var selectedId: String? = null
    private var pendingYoutubeLaunch = false
    private var pendingTarget: String? = null
    private var connectStarted = 0L
    private var quickStart = false
    private var tileAutoConnectConsumed = false
    private var discoveryStarted = false
    private lateinit var permissionButton: Button
    private var sessionActive = false
    private var activeReceiverId: String? = null
    private var capturing = false
    private var reconnecting = false
    private var needsAction = false
    private var failure: String? = null
    private var seenRefusals = 0

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it } && StreamController.hasRuntimePermissions(this)) {
            startDiscoveryIfPermitted()
            repository.ensureFresh()
            showDevices()
            maybeStartFromTile()
        } else {
            quickStart = false
            showDevices()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        prefs.useShizukuCapture = false // Explicit Android MediaProjection approval, never privileged capture.
        selectedId = getSharedPreferences(STORE, MODE_PRIVATE).getString(KEY_FAVORITE, null)
            ?: prefs.lastSpeakers.singleOrNull()
        seenRefusals = ConsentSignal.refusals.value
        pendingYoutubeLaunch = savedInstanceState?.getBoolean(KEY_PENDING) ?: false
        pendingTarget = savedInstanceState?.getString(KEY_TARGET)
        quickStart = savedInstanceState?.getBoolean(KEY_QUICK_START)
            ?: intent.getBooleanExtra(EXTRA_QUICK_CONNECT, false)
        connectStarted = savedInstanceState?.getLong(KEY_STARTED_AT)
            ?: if (pendingYoutubeLaunch) SystemClock.elapsedRealtime() else 0L
        buildUi()
        showDevices()
        if (pendingYoutubeLaunch && pendingTarget != null) {
            scheduleTimeout(pendingTarget!!, connectStarted)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    repository.devices, AudioCaptureService.state, ConsentSignal.refusals
                ) { devices, session, refusals -> Triple(devices, session, refusals) }
                    .collect { (devices, session, refusals) ->
                        discovered = devices.filter {
                            SinkFactory.transportFor(it, prefs.preferAirPlay2) != Transport.UNSUPPORTED
                        }
                        if (selectedId == null) selectedId = prefs.lastSpeakers.singleOrNull()
                        capturing = session.capturing
                        // Capture also runs while a connection is failing: only a speaker
                        // that is really playing counts as an active stream.
                        sessionActive = session.isStreaming
                        activeReceiverId = session.speakers.firstOrNull {
                            it.status == SpeakerStatus.PLAYING
                        }?.identity
                        reconnecting = session.speakers.any { it.status == SpeakerStatus.RECONNECTING }
                        needsAction = session.speakers.any {
                            it.status == SpeakerStatus.NEEDS_PIN || it.status == SpeakerStatus.NEEDS_PASSWORD ||
                                it.status == SpeakerStatus.NEEDS_ACCEPT
                        }
                        if (refusals != seenRefusals) {
                            seenRefusals = refusals
                            if (pendingYoutubeLaunch) {
                                failConnect("Android не отримав дозволу на захоплення звуку. Натисни «Підключити» ще раз і підтвердь запит.")
                            }
                        }
                        val speaker = pendingTarget?.let { session.speaker(it) }
                        if (pendingYoutubeLaunch) when (speaker?.status) {
                            SpeakerStatus.PLAYING ->
                                if (QuickConnectPolicy.readyToLaunch(session.capturing, true)) {
                                    pendingYoutubeLaunch = false
                                    connectStarted = 0L
                                    openYoutubeMusic()
                                }
                            SpeakerStatus.NEEDS_PIN, SpeakerStatus.NEEDS_PASSWORD,
                            SpeakerStatus.NEEDS_ACCEPT -> {
                                pendingYoutubeLaunch = false
                                startActivity(Intent(this@HomePodMusicLauncherActivity, MainActivity::class.java))
                            }
                            SpeakerStatus.FAILED -> failConnect(QuickConnectPolicy.explainFailure(speaker?.message))
                            else -> { /* Still connecting; scheduleTimeout() ends a stuck attempt. */ }
                        }
                        showDevices()
                        maybeStartFromTile()
                    }
            }
        }
        lifecycleScope.launch {
            // Silence is not part of the session state, so it needs its own light refresh.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(2_000)
                    if (sessionActive) renderStatus()
                }
            }
        }
        // Avoid a system permission dialog on ordinary first launch.
        // QS tile is an explicit user action, so it may prompt as needed.
        if (quickStart && !StreamController.hasRuntimePermissions(this)) requestMissingPermissions()
    }

    override fun onStart() {
        super.onStart()
        startDiscoveryIfPermitted()
    }

    override fun onStop() {
        if (discoveryStarted) {
            repository.stopDiscovery()
            discoveryStarted = false
        }
        super.onStop()
    }

    private fun startDiscoveryIfPermitted() {
        if (discoveryStarted || !StreamController.hasRuntimePermissions(this)) return
        repository.startDiscovery()
        discoveryStarted = true
    }

    private fun requestMissingPermissions() {
        if (StreamController.hasRuntimePermissions(this)) {
            startDiscoveryIfPermitted()
            repository.ensureFresh()
            showDevices()
        } else {
            runtimePermissionLauncher.launch(StreamController.runtimePermissions())
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(KEY_STARTED_AT, connectStarted)
        outState.putBoolean(KEY_PENDING, pendingYoutubeLaunch)
        outState.putString(KEY_TARGET, pendingTarget)
        outState.putBoolean(KEY_QUICK_START, quickStart)
        super.onSaveInstanceState(outState)
    }

    private fun maybeStartFromTile() {
        if (!quickStart || tileAutoConnectConsumed || pendingYoutubeLaunch ||
            !StreamController.hasRuntimePermissions(this)) return
        val preferred = getSharedPreferences(STORE, MODE_PRIVATE)
            .getString(KEY_FAVORITE, null)
        val id = QuickConnectPolicy.choose(preferred, prefs.lastSpeakers,
            discovered.map { it.identity }.toSet())
        val pick = discovered.firstOrNull { it.identity == id }
        if (pick != null) {
            tileAutoConnectConsumed = true
            quickStart = false
            selectAndConnect(pick)
        }
    }

    private fun selectAndConnect(device: AirPlayDevice) {
        when (QuickConnectPolicy.connectAction(
            pendingYoutubeLaunch,
            StreamController.hasRuntimePermissions(this),
            packageManager.getLaunchIntentForPackage(YTM_PACKAGE) != null,
            sessionActive && activeReceiverId == device.identity
        )) {
            QuickConnectPolicy.ConnectionAction.ASK_PERMISSIONS -> {
                requestMissingPermissions()
                return
            }
            QuickConnectPolicy.ConnectionAction.BUSY -> return
            QuickConnectPolicy.ConnectionAction.REQUIRE_YOUTUBE -> {
                failure = "Спочатку встанови YouTube Music."
                showDevices()
                return
            }
            QuickConnectPolicy.ConnectionAction.OPEN_YOUTUBE -> {
                openYoutubeMusic()
                return
            }
            QuickConnectPolicy.ConnectionAction.CONNECT -> { /* Continue below. */ }
        }
        selectedId = device.identity
        getSharedPreferences(STORE, MODE_PRIVATE).edit()
            .putString(KEY_FAVORITE, device.identity).apply()
        failure = null
        pendingTarget = device.identity
        pendingYoutubeLaunch = true
        connectStarted = SystemClock.elapsedRealtime()
        showDevices()
        scheduleTimeout(device.identity, connectStarted)
        StreamController.connect(this, device) // The official system MediaProjection consent.
    }

    private fun scheduleTimeout(identity: String, startedAt: Long) {
        lifecycleScope.launch {
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            delay((CONNECT_TIMEOUT_MS - elapsed).coerceAtLeast(1L))
            if (pendingYoutubeLaunch && pendingTarget == identity && connectStarted == startedAt) {
                failConnect("HomePod не відповів за хвилину. Перевір Wi-Fi і спробуй ще раз.")
            }
        }
    }

    /**
     * Ends an attempt that did not work. Capture must stop too: the service mutes the phone
     * and keeps recording for as long as its session exists, even with no speaker connected.
     */
    private fun failConnect(reason: String) {
        val target = pendingTarget
        pendingYoutubeLaunch = false
        pendingTarget = null
        connectStarted = 0L
        failure = reason
        // Another speaker may already be playing: then drop only the one that failed.
        if (sessionActive && target != null) StreamController.disconnect(this, target)
        else StreamController.stopAll(this)
        showDevices()
    }

    private fun openYoutubeMusic() {
        val launch = packageManager.getLaunchIntentForPackage(YTM_PACKAGE)
        if (launch == null) {
            Toast.makeText(this, "Встанови YouTube Music із Google Play", Toast.LENGTH_LONG).show()
            return
        }
        try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)
        } catch (_: Exception) {
            Toast.makeText(this, "Не вдалося відкрити YouTube Music", Toast.LENGTH_LONG).show()
        }
    }

    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()
    private fun bgShape(color: Int, corner: Int = 18, borderColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(corner).toFloat()
            borderColor?.let { setStroke(dp(1), it) }
        }
    private fun label(value: String, size: Float, color: Int = white, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
        }
    private fun action(value: String, color: Int = accent, foreground: Int = bg): Button =
        Button(this).apply {
            isAllCaps = false
            text = value
            textSize = 16f
            setTextColor(foreground)
            background = bgShape(color)
            minHeight = dp(54)
            elevation = dp(1).toFloat()
            contentDescription = value
        }
    private fun gap(container: LinearLayout, height: Int) {
        container.addView(View(this), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            clipToPadding = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(24), dp(16), dp(32))
        }
        scroll.addView(root)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(24))
            background = bgShape(surface, 28, Color.rgb(49, 66, 89))
            elevation = dp(3).toFloat()
        }
        val maxWidth = dp(560)
        val usable = resources.displayMetrics.widthPixels - dp(32)
        root.addView(panel, LinearLayout.LayoutParams(minOf(usable, maxWidth), -2))
        panel.addView(label("HOMEPOD  /  MUSIC", 13f, accent, true))
        gap(panel, 9)
        panel.addView(label("Музика без кабелів", 28f, white, true))
        gap(panel, 7)
        panel.addView(label("YouTube Music на Samsung → HomePod mini", 14f, secondary))
        gap(panel, 22)
        stepLabel = label("01  ·  Налаштування", 13f, accent, true)
        panel.addView(stepLabel)
        gap(panel, 12)
        val speakerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(16))
            background = bgShape(surfaceRaised, 20, Color.rgb(55, 82, 112))
        }
        chosen = label("Колонка не вибрана", 20f, white, true)
        speakerCard.addView(chosen)
        gap(speakerCard, 7)
        status = label("Перевіряємо дозволи…", 14f, secondary)
        speakerCard.addView(status)
        panel.addView(speakerCard)
        gap(panel, 15)
        permissionButton = action("Надати дозволи та знайти HomePod", Color.rgb(43, 76, 110), white)
        panel.addView(permissionButton, LinearLayout.LayoutParams(-1, dp(52)))
        permissionButton.setOnClickListener { requestMissingPermissions() }
        gap(panel, 12)
        connectButton = action("Підключити й відкрити YouTube Music")
        panel.addView(connectButton, LinearLayout.LayoutParams(-1, dp(62)))
        connectButton.contentDescription = "Підключити вибрану колонку й відкрити YouTube Music"
        connectButton.setOnClickListener {
            val preferred = discovered.firstOrNull { it.identity == selectedId }
            if (preferred != null) selectAndConnect(preferred)
            else status.text = "Вибери HomePod зі списку нижче або онови пошук."
        }
        gap(panel, 10)
        stopButton = action("Зупинити трансляцію", Color.rgb(114, 43, 52), white)
        panel.addView(stopButton, LinearLayout.LayoutParams(-1, dp(52)))
        stopButton.setOnClickListener {
            pendingYoutubeLaunch = false
            pendingTarget = null
            quickStart = false
            failure = null
            StreamController.stopAll(this)
            showDevices()
        }
        gap(panel, 14)
        val volumeTitle = label("Гучність HomePod", 15f, white, true)
        panel.addView(volumeTitle)
        gap(panel, 5)
        volumeLabel = label("60%", 13f, secondary)
        panel.addView(volumeLabel)
        volumeBar = SeekBar(this).apply { max = 100; progress = 60; contentDescription = "Гучність HomePod" }
        panel.addView(volumeBar, LinearLayout.LayoutParams(-1, dp(50)))
        volumeBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) updateVolume(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        gap(panel, 12)
        val listHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        listHeader.addView(label("Доступні колонки", 17f, white, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        discoveryCount = label("0 знайдено", 12f, secondary)
        listHeader.addView(discoveryCount)
        panel.addView(listHeader)
        gap(panel, 10)
        speakersBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(speakersBox)
        gap(panel, 10)
        val refresh = action("Оновити пошук колонок", Color.rgb(42, 59, 88), white)
        panel.addView(refresh, LinearLayout.LayoutParams(-1, dp(50)))
        refresh.setOnClickListener {
            if (!StreamController.hasRuntimePermissions(this)) {
                requestMissingPermissions()
            } else {
                startDiscoveryIfPermitted()
                failure = null
                repository.refresh()
                showDevices()
            }
        }
        gap(panel, 20)
        val youtube = action("Відкрити YouTube Music", Color.rgb(42, 59, 88), white)
        panel.addView(youtube, LinearLayout.LayoutParams(-1, dp(50)))
        youtube.setOnClickListener { openYoutubeMusic() }
        gap(panel, 10)
        val advanced = action("Додаткове керування та PIN", Color.rgb(42, 59, 88), white)
        panel.addView(advanced, LinearLayout.LayoutParams(-1, dp(50)))
        advanced.setOnClickListener { startActivity(Intent(this, MainActivity::class.java)) }
        gap(panel, 10)
        val diagnostics = action("Скопіювати діагностику", Color.rgb(42, 59, 88), white)
        panel.addView(diagnostics, LinearLayout.LayoutParams(-1, dp(50)))
        diagnostics.setOnClickListener {
            val snapshot = AudioCaptureService.state.value
            val report = buildString {
                appendLine("HomePod Music v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE}) / Android ${android.os.Build.VERSION.SDK_INT}")
                appendLine("Phone: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                appendLine("Local network access: ${localNetworkState()}")
                appendLine("Permissions granted: ${StreamController.hasRuntimePermissions(this@HomePodMusicLauncherActivity)}")
                appendLine("Discovered: ${discovered.size}, active: ${snapshot.capturing}")
                appendLine("Pending connect: ${pendingYoutubeLaunch}, last failure: ${failure ?: "none"}")
                appendLine("Audio packets: ${AudioCaptureService.packetsCaptured}, silent for: ${AudioCaptureService.silenceMs / 1000} s, level: ${AudioCaptureService.level}")
                appendLine("Selected transport: ${selectedId?.let { id -> discovered.firstOrNull { it.identity == id }?.let { device -> SinkFactory.transportFor(device, prefs.preferAirPlay2) } } ?: "unknown"}")
                appendLine("State: " + snapshot.speakers.joinToString { it.status.toString() + " (" + it.transport + ") " + it.message.orEmpty() + " " + it.stats })
                appendLine("--- recent logs ---")
                LogServer.snapshot().takeLast(45).forEach { appendLine(it) }
            }
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("HomePod diagnostics", report))
            Toast.makeText(this, "Діагностика скопійована — перевір перед надсиланням", Toast.LENGTH_LONG).show()
        }
        gap(panel, 18)
        panel.addView(label("Без сервера · AirPlay 2 · Для нової сесії Android запитує дозвіл на захоплення аудіо.", 12f, secondary))
        setContentView(scroll)
    }

    private fun updateVolume(progress: Int) {
        val id = selectedId ?: return
        val value = QuickConnectPolicy.volumeFraction(progress)
        prefs.setSpeakerVolume(id, value)
        volumeLabel.text = "${progress.coerceIn(0, 100)}%"
        if (id == activeReceiverId && sessionActive) {
            StreamController.setSpeakerVolume(id, value)
        }
    }

    private fun phase(): QuickConnectPolicy.Phase = QuickConnectPolicy.phase(
        hasPermissions = StreamController.hasRuntimePermissions(this),
        pending = pendingYoutubeLaunch,
        streaming = sessionActive,
        silenceMs = AudioCaptureService.silenceMs,
        reconnecting = reconnecting,
        needsAction = needsAction,
        failed = failure != null,
        targetOnline = discovered.any { it.identity == selectedId }
    )

    /** The only place that writes the step and status, so an error is not overwritten. */
    private fun renderStatus() {
        val current = phase()
        val good = current == QuickConnectPolicy.Phase.STREAMING
        val bad = current == QuickConnectPolicy.Phase.FAILED ||
            current == QuickConnectPolicy.Phase.STREAMING_SILENT
        stepLabel.text = when (current) {
            QuickConnectPolicy.Phase.NEEDS_PERMISSIONS -> "01  ·  Дозволи Android"
            QuickConnectPolicy.Phase.SEARCHING, QuickConnectPolicy.Phase.READY -> "02  ·  Вибери HomePod"
            QuickConnectPolicy.Phase.CONNECTING -> "02  ·  Підключаємося"
            QuickConnectPolicy.Phase.NEEDS_ACTION -> "02  ·  Потрібне підтвердження"
            QuickConnectPolicy.Phase.RECONNECTING -> "03  ·  Відновлюємо зв’язок"
            QuickConnectPolicy.Phase.STREAMING -> "03  ·  Трансляція активна"
            QuickConnectPolicy.Phase.STREAMING_SILENT -> "03  ·  Підключено, але тиша"
            QuickConnectPolicy.Phase.FAILED -> "Не вдалося підключити"
        }
        status.text = when (current) {
            QuickConnectPolicy.Phase.NEEDS_PERMISSIONS -> "Спочатку надай дозволи Android, щоб знайти HomePod."
            QuickConnectPolicy.Phase.SEARCHING ->
                if (discovered.isEmpty()) "Шукаємо AirPlay-колонки у Wi-Fi…" else "Вибери колонку зі списку нижче."
            QuickConnectPolicy.Phase.READY -> "Колонка доступна. Натисни «Підключити»."
            QuickConnectPolicy.Phase.CONNECTING -> "Підключаємо HomePod… Підтвердь запит Android."
            QuickConnectPolicy.Phase.NEEDS_ACTION -> "HomePod чекає на підтвердження або код. Відкрий «Додаткове керування та PIN»."
            QuickConnectPolicy.Phase.RECONNECTING -> "Зв’язок із HomePod перервався. Підключаємося знову…"
            QuickConnectPolicy.Phase.STREAMING -> "Звук передається на HomePod."
            QuickConnectPolicy.Phase.STREAMING_SILENT ->
                "HomePod підключено, але звуку з YouTube Music немає вже ${AudioCaptureService.silenceMs / 1000} с. Увімкни трек. Якщо він уже грає, YouTube Music не дає захопити звук."
            QuickConnectPolicy.Phase.FAILED -> failure.orEmpty()
        }
        stepLabel.setTextColor(if (good) success else if (bad) warning else accent)
        status.setTextColor(if (good) success else if (bad) warning else secondary)
    }

    /** Android 17 has a separate LAN permission; report what the system actually decided. */
    private fun localNetworkState(): String {
        if (android.os.Build.VERSION.SDK_INT < 37) return "not separate on this Android"
        val granted = checkSelfPermission(Prefs.LOCAL_NETWORK) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return if (granted) "granted" else "NOT granted"
    }

    private fun showDevices() {
        if (!::speakersBox.isInitialized) return
        val hasPermissions = StreamController.hasRuntimePermissions(this)
        permissionButton.visibility = if (hasPermissions) View.GONE else View.VISIBLE
        val selected = discovered.firstOrNull { it.identity == selectedId }
        val savedName = selected?.displayName ?: if (selectedId != null) "збережена (поза мережею)" else "не вибрано"
        chosen.text = "◉  $savedName"
        renderStatus()
        discoveryCount.text = "${discovered.size} знайдено"
        connectButton.isEnabled = hasPermissions && QuickConnectPolicy.shouldEnableConnect(selected != null, pendingYoutubeLaunch)
        stopButton.isEnabled = QuickConnectPolicy.shouldEnableStop(capturing, pendingYoutubeLaunch)
        stopButton.alpha = if (stopButton.isEnabled) 1f else 0.50f
        val enabledVolume = QuickConnectPolicy.canAdjustRemoteVolume(
            selected != null || (sessionActive && selectedId == activeReceiverId && selectedId != null)
        )
        volumeBar.isEnabled = enabledVolume
        volumeBar.alpha = if (enabledVolume) 1f else 0.50f
        val selectedVolume = selectedId?.let { prefs.speakerVolume(it) } ?: 0.60f
        val volumePct = (selectedVolume * 100).toInt().coerceIn(0, 100)
        if (!volumeBar.isPressed) volumeBar.progress = volumePct
        volumeLabel.text = "$volumePct%"
        connectButton.alpha = if (connectButton.isEnabled) 1f else 0.55f
        speakersBox.removeAllViews()
        for (device in discovered) {
            val active = device.identity == selectedId
            val name = (if (active) "✓   " else "○   ") + device.displayName
            val button = action(name, if (active) Color.rgb(40, 91, 113) else surfaceRaised, white)
            button.background = bgShape(
                if (active) Color.rgb(40, 91, 113) else surfaceRaised,
                16, if (active) success else Color.rgb(51, 73, 99)
            )
            speakersBox.addView(button, LinearLayout.LayoutParams(-1, dp(54)))
            button.contentDescription = "Вибрати колонку ${device.displayName}"
            button.isEnabled = !pendingYoutubeLaunch
            button.setOnClickListener {
                selectedId = device.identity
                getSharedPreferences(STORE, MODE_PRIVATE).edit()
                    .putString(KEY_FAVORITE, device.identity).apply()
                failure = null
                showDevices()
            }
            gap(speakersBox, 8)
        }
        if (discovered.isEmpty()) {
            speakersBox.addView(label(if (hasPermissions) "Колонок поки не знайдено. Перевір Wi-Fi." else "Спочатку надай дозволи Android.", 13f, secondary))
        }
    }
}
