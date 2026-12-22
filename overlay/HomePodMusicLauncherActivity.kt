package com.airplay.streamer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.airplay.streamer.discovery.AirPlayDevice
import com.airplay.streamer.discovery.DiscoveryRepository
import com.airplay.streamer.engine.SessionState
import com.airplay.streamer.engine.SinkFactory
import com.airplay.streamer.engine.SpeakerStatus
import com.airplay.streamer.engine.Transport
import com.airplay.streamer.service.AudioCaptureService
import com.airplay.streamer.service.StreamController
import com.airplay.streamer.util.LogServer
import com.airplay.streamer.util.Prefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The app's only everyday screen: switch rooms on and off, set their volume, start and stop.
 * Does not bypass MediaProjection: connecting is always started by the user (a button here or
 * the Quick Settings tile) and the actual consent prompt belongs to upstream.
 */
class HomePodMusicLauncherActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_QUICK_CONNECT = "ua.homepodmusic.extra.QUICK_CONNECT"
        private const val YTM_PACKAGE = "com.google.android.apps.youtube.music"
        private const val STORE = "homepod_music_ui"
        private const val KEY_FAVORITE = "favorite_speaker" // one speaker, versions before 0.9.2
        private const val KEY_SELECTED = "selected_speakers"
        private const val KEY_STARTED_AT = "started_at"
        private const val KEY_PENDING = "pendingSpeakers"
        private const val KEY_QUEUE = "queuedSpeakers"
        private const val KEY_OPEN_MUSIC = "openMusic"
        private const val KEY_QUICK_START = "quickStart"
        private const val CONNECT_TIMEOUT_MS = 60_000L
        private const val GROUP_WAIT_MS = 4_000L
        private const val WIDE_DP = 600
    }

    private val prefs by lazy { Prefs(this) }
    private val repository by lazy { DiscoveryRepository.getInstance(this) }
    private val ui by lazy { getSharedPreferences(STORE, MODE_PRIVATE) }

    private val bg = Color.rgb(15, 18, 20)
    private val card = Color.rgb(28, 33, 37)
    private val raised = Color.rgb(42, 50, 56)
    private val lit = Color.rgb(233, 240, 244)
    private val litTrack = Color.rgb(201, 213, 221)
    private val white = Color.rgb(243, 246, 248)
    private val ink = Color.rgb(16, 22, 26)
    private val inkMuted = Color.rgb(75, 90, 100)
    private val muted = Color.rgb(167, 178, 186)
    private val off = Color.rgb(74, 85, 93)
    private val idleFill = Color.rgb(91, 104, 113)
    private val blue = Color.rgb(31, 111, 235)
    private val accent = Color.rgb(140, 192, 255)
    private val onAccent = Color.rgb(12, 26, 43)
    private val warning = Color.rgb(255, 200, 97)

    private lateinit var mainPage: View
    private lateinit var settingsPage: View
    private lateinit var headline: TextView
    private lateinit var status: TextView
    private lateinit var speakersBox: LinearLayout
    private lateinit var groupBox: LinearLayout
    private lateinit var groupSlider: Slider
    private lateinit var primaryButton: Button
    private lateinit var stopButton: Button
    private lateinit var offsetsBox: LinearLayout
    private val cards = LinkedHashMap<String, SpeakerCard>()

    private var discovered: List<AirPlayDevice> = emptyList()
    private var session = SessionState()
    /** Rooms that are switched on. While nothing plays this is the plan for the next start. */
    private var selected: Set<String> = emptySet()
    /** Speakers of the current attempt that have neither started playing nor failed. */
    private var pending: Set<String> = emptySet()
    /** Part of [pending] that waits for Android's capture consent, given once for all. */
    private var queue: List<String> = emptyList()
    private var openMusic = false
    private var connectStarted = 0L
    private var quickStart = false
    private var quickStartAt = 0L
    private var discoveryStarted = false
    private var notice: String? = null
    private val failures = HashMap<String, String>()
    private var seenRefusals = 0

    private val sessionActive get() = session.isStreaming

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it } && StreamController.hasRuntimePermissions(this)) {
            startDiscoveryIfPermitted()
            repository.ensureFresh()
            maybeStartFromTile()
        } else {
            quickStart = false
        }
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        prefs.useShizukuCapture = false // Explicit Android MediaProjection approval, never privileged capture.
        selected = ui.getStringSet(KEY_SELECTED, null)?.toSet()
            ?: ui.getString(KEY_FAVORITE, null)?.let { setOf(it) }
            ?: prefs.lastSpeakers.toSet()
        seenRefusals = ConsentSignal.refusals.value
        savedInstanceState?.let {
            pending = it.getStringArrayList(KEY_PENDING).orEmpty().toSet()
            queue = it.getStringArrayList(KEY_QUEUE).orEmpty()
            openMusic = it.getBoolean(KEY_OPEN_MUSIC)
            connectStarted = it.getLong(KEY_STARTED_AT)
        }
        quickStart = savedInstanceState?.getBoolean(KEY_QUICK_START)
            ?: intent.getBooleanExtra(EXTRA_QUICK_CONNECT, false)
        quickStartAt = SystemClock.elapsedRealtime()
        buildUi()
        onBackPressedDispatcher.addCallback(this, closeSettings)
        render()
        if (pending.isNotEmpty()) scheduleTimeout(connectStarted)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    repository.devices, AudioCaptureService.state, ConsentSignal.refusals
                ) { devices, state, refusals -> Triple(devices, state, refusals) }
                    .collect { (devices, state, refusals) ->
                        discovered = devices.filter {
                            SinkFactory.transportFor(it, prefs.preferAirPlay2) != Transport.UNSUPPORTED
                        }
                        session = state
                        if (refusals != seenRefusals) {
                            seenRefusals = refusals
                            if (pending.isNotEmpty() && !state.capturing) {
                                abandon("Android не отримав дозволу на захоплення звуку. Натисни «Грати» ще раз і підтвердь запит.")
                            }
                        }
                        advanceConnection()
                        maybeStartFromTile()
                        render()
                    }
            }
        }
        lifecycleScope.launch {
            // Silence is not part of the session state, so it needs its own light refresh.
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(2_000)
                    maybeStartFromTile()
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

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(KEY_STARTED_AT, connectStarted)
        outState.putStringArrayList(KEY_PENDING, ArrayList(pending))
        outState.putStringArrayList(KEY_QUEUE, ArrayList(queue))
        outState.putBoolean(KEY_OPEN_MUSIC, openMusic)
        outState.putBoolean(KEY_QUICK_START, quickStart)
        super.onSaveInstanceState(outState)
    }

    /** Closes the settings page. The manifest enables predictive Back, which skips onBackPressed(). */
    private val closeSettings = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showSettings(false)
    }

    /** With this screen open the volume keys always reach the speakers, in both directions. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val up = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (sessionActive && (up || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val volumes = playingVolumes()
                setVolumes(SpeakerGroup.scale(volumes, SpeakerGroup.step(volumes.values.maxOrNull() ?: 0f, up)))
                render()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ------------------------------------------------------------------ permissions and search

    private fun startDiscoveryIfPermitted() {
        if (discoveryStarted || !StreamController.hasRuntimePermissions(this)) return
        repository.startDiscovery()
        discoveryStarted = true
    }

    private fun requestMissingPermissions() {
        if (StreamController.hasRuntimePermissions(this)) {
            startDiscoveryIfPermitted()
            repository.ensureFresh()
            render()
        } else {
            runtimePermissionLauncher.launch(StreamController.runtimePermissions())
        }
    }

    private fun maybeStartFromTile() {
        if (!quickStart || pending.isNotEmpty() || !StreamController.hasRuntimePermissions(this)) return
        val waited = SystemClock.elapsedRealtime() - quickStartAt > GROUP_WAIT_MS
        val ids = SpeakerGroup.autoStart(selected, prefs.lastSpeakers, discovered.map { it.identity }.toSet(), waited)
        if (ids.isEmpty()) return
        quickStart = false
        begin(discovered.filter { it.identity in ids }, thenOpenMusic = true)
    }

    // ------------------------------------------------------------------ connecting

    /** Starts playing on [devices]; speakers that already play are left alone. */
    private fun begin(devices: List<AirPlayDevice>, thenOpenMusic: Boolean) {
        val playing = playingIds()
        val fresh = devices.filterNot { it.identity in playing }
        when (QuickConnectPolicy.connectAction(
            pending.isNotEmpty(),
            StreamController.hasRuntimePermissions(this),
            packageManager.getLaunchIntentForPackage(YTM_PACKAGE) != null,
            devices.isNotEmpty() && fresh.isEmpty()
        )) {
            QuickConnectPolicy.ConnectionAction.ASK_PERMISSIONS -> { requestMissingPermissions(); return }
            QuickConnectPolicy.ConnectionAction.BUSY -> return
            QuickConnectPolicy.ConnectionAction.REQUIRE_YOUTUBE -> {
                notice = "Спочатку встанови YouTube Music."
                render()
                return
            }
            QuickConnectPolicy.ConnectionAction.OPEN_YOUTUBE -> { openYoutubeMusic(); return }
            QuickConnectPolicy.ConnectionAction.CONNECT -> if (fresh.isEmpty()) return
        }
        notice = null
        select(selected + fresh.map { it.identity })
        fresh.forEach { failures.remove(it.identity) }
        pending = fresh.map { it.identity }.toSet()
        openMusic = thenOpenMusic
        connectStarted = SystemClock.elapsedRealtime()
        SpeakerGroup.expected = playing.size + fresh.size
        scheduleTimeout(connectStarted)
        // Android asks for capture consent once; the other speakers join when it is given.
        val now = if (StreamController.canConnectSilently(this)) fresh else fresh.take(1)
        queue = (fresh - now.toSet()).map { it.identity }
        for (device in now) StreamController.connect(this, device)
        render()
    }

    private fun advanceConnection() {
        if (pending.isEmpty()) return
        if (session.capturing && queue.isNotEmpty()) {
            val waiting = queue
            queue = emptyList()
            for (id in waiting) {
                val device = discovered.firstOrNull { it.identity == id }
                if (device != null) StreamController.connect(this, device)
                else failSpeaker(id, "Колонка зникла з мережі. Спробуй ще раз.")
            }
        }
        var clean = true
        for (id in pending) {
            val speaker = session.speaker(id) ?: continue
            when (speaker.status) {
                SpeakerStatus.PLAYING -> pending = pending - id
                SpeakerStatus.NEEDS_PIN, SpeakerStatus.NEEDS_PASSWORD, SpeakerStatus.NEEDS_ACCEPT -> {
                    pending = pending - id
                    openMusic = false
                    startActivity(Intent(this, MainActivity::class.java))
                }
                SpeakerStatus.FAILED -> {
                    clean = false
                    failSpeaker(id, QuickConnectPolicy.explainFailure(speaker.message))
                }
                else -> { /* Still connecting; scheduleTimeout() ends a stuck attempt. */ }
            }
        }
        // After a failure the user stays here to see it; otherwise go straight to the music.
        if (!clean) openMusic = false
        if (pending.isEmpty() && openMusic) {
            openMusic = false
            if (QuickConnectPolicy.readyToLaunch(session.capturing, sessionActive)) openYoutubeMusic()
        }
    }

    private fun scheduleTimeout(startedAt: Long) {
        lifecycleScope.launch {
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            delay((CONNECT_TIMEOUT_MS - elapsed).coerceAtLeast(1L))
            if (pending.isNotEmpty() && connectStarted == startedAt) {
                openMusic = false
                pending.forEach { failSpeaker(it, "HomePod не відповів за хвилину. Перевір Wi-Fi і спробуй ще раз.") }
                render()
            }
        }
    }

    /**
     * One speaker did not start. The others go on; with none left, capture must stop too: the
     * service mutes the phone and records for as long as its session exists.
     */
    private fun failSpeaker(id: String, reason: String) {
        failures[id] = reason
        pending = pending - id
        queue = queue - id
        if (playingIds().isEmpty() && pending.isEmpty()) StreamController.stopAll(this)
        else StreamController.disconnect(this, id)
    }

    /** Ends the whole attempt. Speakers that already play keep playing. */
    private fun abandon(reason: String?) {
        val ids = pending
        pending = emptySet()
        queue = emptyList()
        openMusic = false
        quickStart = false
        connectStarted = 0L
        notice = reason
        if (playingIds().isEmpty()) StreamController.stopAll(this)
        else ids.forEach { StreamController.disconnect(this, it) }
        render()
    }

    private fun stopEverything() {
        failures.clear()
        abandon(null)
        StreamController.stopAll(this)
    }

    private fun toggle(id: String, on: Boolean) {
        val device = discovered.firstOrNull { it.identity == id }
        failures.remove(id)
        notice = null
        select(if (on) selected + id else selected - id)
        when {
            on && sessionActive && device != null -> begin(listOf(device), thenOpenMusic = false)
            !on && session.speaker(id) != null -> StreamController.disconnect(this, id)
        }
        render()
    }

    private fun retry(id: String) {
        val devices = if (sessionActive) discovered.filter { it.identity == id }
            else discovered.filter { it.identity in selected + id }
        begin(devices, thenOpenMusic = !sessionActive)
    }

    private fun select(ids: Set<String>) {
        selected = ids
        ui.edit().putStringSet(KEY_SELECTED, ids).apply()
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

    // ------------------------------------------------------------------ volume

    private fun playingIds(): Set<String> =
        session.speakers.filter { it.status == SpeakerStatus.PLAYING }.map { it.identity }.toSet()

    private fun volumeOf(id: String): Float = session.speaker(id)?.volume ?: prefs.speakerVolume(id)

    private fun playingVolumes(): Map<String, Float> = playingIds().associateWith { volumeOf(it) }

    private fun setVolumes(volumes: Map<String, Float>) {
        for ((id, value) in volumes) {
            prefs.setSpeakerVolume(id, value)
            // Every speaker of the session, not only the first one that plays.
            if (session.speaker(id) != null) StreamController.setSpeakerVolume(id, value)
        }
        session = AudioCaptureService.state.value
    }

    // ------------------------------------------------------------------ views

    private fun dp(n: Int) = (resources.displayMetrics.density * n).toInt()

    private fun shape(color: Int, corner: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(corner).toFloat()
    }

    private fun label(value: String, size: Float, color: Int = white, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }

    private fun action(value: String, color: Int, foreground: Int): Button = Button(this).apply {
        isAllCaps = false
        text = value
        textSize = 16f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(foreground)
        background = shape(color, 20)
        stateListAnimator = null
        minHeight = 0
        minWidth = 0
        setPadding(dp(12), 0, dp(12), 0)
    }

    private fun column(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun margins(width: Int, height: Int, top: Int = 0, start: Int = 0, weight: Float = 0f) =
        LinearLayout.LayoutParams(width, height, weight).apply { topMargin = dp(top); marginStart = dp(start) }

    private fun toggleView(): Switch = Switch(this).apply {
        val thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setSize(dp(24), dp(24))
        }
        fun track(color: Int) = shape(color, 16).apply { setSize(dp(52), dp(32)) }
        thumbDrawable = InsetDrawable(thumb, dp(4))
        trackDrawable = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), track(blue))
            addState(intArrayOf(), track(off))
        }
        showText = false
        switchMinWidth = dp(52)
        minHeight = dp(48)
        background = null
    }

    /** A wide bar that is easy to hit without looking. */
    private inner class Slider(fill: Int, track: Int) {
        private val bar = SeekBar(this@HomePodMusicLauncherActivity).apply { max = 100 }
        private val value = label("", 15f, white, true).apply { gravity = Gravity.END }
        val view: LinearLayout = row().apply {
            addView(bar, margins(0, dp(44), weight = 1f))
            addView(value, margins(dp(48), -2, start = 8))
        }
        private var dragging = false
        private var colors = 0 to 0
        var onStart: () -> Unit = {}
        var onVolume: (Float) -> Unit = {}

        init {
            bar.thumb = null
            bar.background = null
            bar.setPadding(0, 0, 0, 0)
            bar.minHeight = dp(44)
            bar.maxHeight = dp(44)
            paint(fill, track, white)
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    value.text = "$progress%"
                    if (!fromUser) return
                    if (!dragging) onStart() // Accessibility and keyboard steps have no drag.
                    onVolume(QuickConnectPolicy.volumeFraction(progress))
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) { dragging = true; onStart() }
                override fun onStopTrackingTouch(seekBar: SeekBar?) { dragging = false; render() }
            })
        }

        fun paint(fill: Int, track: Int, text: Int) {
            value.setTextColor(text)
            if (colors == fill to track) return
            colors = fill to track
            val clip = ClipDrawable(shape(fill, 14), Gravity.START, ClipDrawable.HORIZONTAL)
            bar.progressDrawable = LayerDrawable(arrayOf<Drawable>(shape(track, 14), clip)).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
        }

        /** Never moves the bar under the user's finger. */
        fun show(volume: Float, name: String) {
            bar.contentDescription = name
            if (dragging) return
            val percent = Math.round(volume * 100).coerceIn(0, 100)
            if (bar.progress != percent) bar.progress = percent
            value.text = "$percent%"
        }
    }

    private inner class SpeakerCard(val id: String) {
        private val name = label("", 18f, white, true)
        private val state = label("", 14f, muted)
        private val switch = toggleView()
        private val again = action("Ще раз", raised, white).apply { textSize = 15f; background = shape(raised, 16) }
        private val slider = Slider(idleFill, raised)
        private val problem = label("", 14f, Color.rgb(213, 220, 225))
        val view: LinearLayout = column().apply {
            setPadding(dp(16), dp(12), dp(16), dp(14))
            val top = row()
            val texts = column()
            texts.addView(name)
            texts.addView(state, margins(-2, -2, top = 2))
            top.addView(texts, margins(0, -2, weight = 1f))
            top.addView(switch, margins(-2, dp(48), start = 12))
            top.addView(again, margins(-2, dp(48), start = 12))
            addView(top)
            addView(problem, margins(-1, -2, top = 8))
            addView(slider.view, margins(-1, -2, top = 8))
        }

        init {
            switch.setOnClickListener { toggle(id, switch.isChecked) }
            again.setOnClickListener { retry(id) }
            slider.onVolume = { setVolumes(mapOf(id to it)) }
        }

        fun show(title: String) {
            val speaker = session.speaker(id)
            // The engine can also give up later, long after a successful start.
            val failure = when {
                speaker == null -> failures[id]
                speaker.status == SpeakerStatus.FAILED ->
                    failures[id] ?: QuickConnectPolicy.explainFailure(speaker.message)
                else -> null
            }
            val playing = speaker?.status == SpeakerStatus.PLAYING
            val on = id in selected || playing
            val front = if (playing) ink else white
            view.background = shape(if (playing) lit else card, 24)
            name.text = title
            name.setTextColor(front)
            state.text = when {
                playing -> "Грає"
                failure != null -> "Не підключилася"
                speaker?.status == SpeakerStatus.RECONNECTING -> "Відновлюємо зв’язок…"
                speaker?.status == SpeakerStatus.NEEDS_PIN || speaker?.status == SpeakerStatus.NEEDS_PASSWORD ->
                    "Потрібен код"
                speaker?.status == SpeakerStatus.NEEDS_ACCEPT -> "Чекає на підтвердження"
                id in pending || speaker?.status == SpeakerStatus.CONNECTING -> "Підключаємо…"
                on -> "Вибрано"
                else -> "Готова"
            }
            state.setTextColor(if (playing) inkMuted else if (failure != null) warning else muted)
            problem.text = failure.orEmpty()
            problem.visibility = if (failure != null) View.VISIBLE else View.GONE
            again.visibility = problem.visibility
            again.isEnabled = pending.isEmpty()
            again.contentDescription = "Підключити $title ще раз"
            switch.visibility = if (failure != null) View.GONE else View.VISIBLE
            switch.isChecked = on
            switch.isEnabled = pending.isEmpty()
            switch.alpha = if (pending.isEmpty()) 1f else 0.5f
            switch.contentDescription = title
            slider.view.visibility = if (on && failure == null) View.VISIBLE else View.GONE
            slider.paint(if (playing) blue else idleFill, if (playing) litTrack else raised, front)
            slider.show(volumeOf(id), "Гучність $title")
        }
    }

    private fun buildUi() {
        val wide = resources.configuration.screenWidthDp >= WIDE_DP
        val frame = FrameLayout(this).apply { setBackgroundColor(bg) }
        frame.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        mainPage = buildMainPage(wide)
        settingsPage = buildSettingsPage(wide)
        settingsPage.visibility = View.GONE
        frame.addView(mainPage, FrameLayout.LayoutParams(-1, -1))
        frame.addView(settingsPage, FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)
    }

    private fun buildMainPage(wide: Boolean): View {
        val top = row().apply {
            addView(label("HomePod Music", 15f, muted, true), margins(0, -2, weight = 1f))
            addView(ImageButton(this@HomePodMusicLauncherActivity).apply {
                setImageResource(R.drawable.ic_homepod_settings)
                background = null
                contentDescription = "Налаштування"
                setOnClickListener { showSettings(true) }
            }, margins(dp(48), dp(48)))
        }
        headline = label("", if (wide) 32f else 27f, white, true)
        status = label("", 15f, muted).apply { setLineSpacing(0f, 1.15f) }
        val header = column().apply {
            addView(top)
            addView(headline, margins(-1, -2, top = 4))
            addView(status, margins(-1, -2, top = 6))
        }

        speakersBox = column()
        val list = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(speakersBox)
        }

        groupSlider = Slider(accent, raised)
        var base = emptyMap<String, Float>()
        groupSlider.onStart = { base = playingVolumes() }
        groupSlider.onVolume = { setVolumes(SpeakerGroup.scale(base, it)) }
        groupBox = column().apply {
            addView(label("Гучність разом", 14f, muted))
            addView(groupSlider.view, margins(-1, -2, top = 8))
        }
        stopButton = action("Зупинити", raised, white)
        stopButton.setOnClickListener { stopEverything() }
        primaryButton = action("", accent, onAccent)
        primaryButton.setOnClickListener { onPrimary() }
        val buttons = row().apply {
            addView(stopButton, margins(0, dp(60), weight = 1f))
            addView(primaryButton, margins(0, dp(60), start = 10, weight = 1.5f))
        }
        val controls = column().apply {
            setPadding(0, dp(14), 0, dp(16))
            addView(groupBox)
            addView(buttons, margins(-1, -2, top = 12))
        }

        if (!wide) return column().apply {
            setPadding(dp(16), dp(8), dp(16), 0)
            addView(header)
            addView(list, margins(-1, 0, top = 18, weight = 1f))
            addView(controls)
        }
        // Unfolded: state and controls on the left, rooms on the right.
        return row().apply {
            setPadding(dp(24), dp(12), dp(24), dp(8))
            gravity = Gravity.TOP
            addView(column().apply {
                addView(header)
                addView(View(context), margins(1, 0, weight = 1f))
                addView(controls)
            }, margins(0, -1, weight = 1f))
            addView(list, margins(0, -1, top = 8, start = 28, weight = 1f))
        }
    }

    private fun onPrimary() {
        when {
            pending.isNotEmpty() -> abandon(null)
            !StreamController.hasRuntimePermissions(this) -> requestMissingPermissions()
            sessionActive -> openYoutubeMusic()
            else -> begin(discovered.filter { it.identity in selected }, thenOpenMusic = true)
        }
    }

    private fun buildSettingsPage(wide: Boolean): View {
        val content = column().apply { setPadding(dp(16), dp(8), dp(16), dp(24)) }
        content.addView(row().apply {
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_homepod_back)
                background = null
                contentDescription = "Назад"
                setOnClickListener { showSettings(false) }
            }, margins(dp(48), dp(48)))
            addView(label("Налаштування", 23f, white, true), margins(-2, -2, start = 4))
        })

        val keys = toggleView().apply {
            isChecked = prefs.volumeKeysControlSpeakers
            contentDescription = "Кнопки гучності керують колонками"
            setOnClickListener {
                prefs.volumeKeysControlSpeakers = isChecked
                if (session.capturing) Toast.makeText(
                    context, "Почне діяти після наступного запуску", Toast.LENGTH_LONG
                ).show()
            }
        }
        content.addView(row().apply {
            background = shape(card, 24)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(column().apply {
                addView(label("Кнопки гучності керують колонками", 17f, white, true))
                addView(label("Телефон при цьому грає ледь чутно. Вимкни, якщо заважає.", 14f, muted), margins(-1, -2, top = 4))
            }, margins(0, -2, weight = 1f))
            addView(keys, margins(-2, dp(48), start = 12))
        }, margins(-1, -2, top = 12))

        offsetsBox = column()
        content.addView(column().apply {
            background = shape(card, 24)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(label("Затримка двох колонок", 17f, white, true))
            addView(label("Якщо чути відлуння, затримай колонку, яка поспішає.", 14f, muted), margins(-1, -2, top = 4))
            addView(offsetsBox)
        }, margins(-1, -2, top = 12))

        fun item(text: String, click: () -> Unit) = Button(this).apply {
            isAllCaps = false
            this.text = text
            textSize = 16f
            setTextColor(white)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            background = null
            stateListAnimator = null
            setPadding(0, 0, 0, 0)
            setOnClickListener { click() }
        }
        content.addView(column().apply {
            background = shape(card, 24)
            setPadding(dp(16), dp(4), dp(16), dp(4))
            addView(item("Знайти колонки знову") {
                if (!StreamController.hasRuntimePermissions(this@HomePodMusicLauncherActivity)) requestMissingPermissions()
                else {
                    startDiscoveryIfPermitted()
                    notice = null
                    failures.clear()
                    repository.refresh()
                    showSettings(false)
                }
            }, margins(-1, dp(56)))
            addView(item("Код або пароль колонки") {
                startActivity(Intent(this@HomePodMusicLauncherActivity, MainActivity::class.java))
            }, margins(-1, dp(56)))
            addView(item("Скопіювати діагностику") { copyDiagnostics() }, margins(-1, dp(56)))
        }, margins(-1, -2, top = 12))
        content.addView(label("Версія ${BuildConfig.VERSION_NAME}", 14f, muted), margins(-2, -2, top = 16, start = 4))

        return ScrollView(this).apply {
            setBackgroundColor(bg)
            isClickable = true // Taps must not reach the page underneath.
            isFillViewport = true
            val holder = FrameLayout(context)
            holder.addView(content, FrameLayout.LayoutParams(if (wide) dp(560) else -1, -2, Gravity.CENTER_HORIZONTAL))
            addView(holder)
        }
    }

    private fun showSettings(show: Boolean) {
        if (show) renderOffsets()
        closeSettings.isEnabled = show
        settingsPage.visibility = if (show) View.VISIBLE else View.GONE
        mainPage.visibility = if (show) View.GONE else View.VISIBLE
        render()
    }

    private fun renderOffsets() {
        offsetsBox.removeAllViews()
        val rooms = rooms().filter { it.first in selected }
        if (rooms.isEmpty()) offsetsBox.addView(
            label("Спершу познач колонки на головному екрані.", 14f, muted), margins(-1, -2, top = 10))
        for ((id, title) in rooms) {
            val value = label("${prefs.speakerOffsetMs(id)} мс", 15f, white, true).apply { gravity = Gravity.CENTER }
            fun button(sign: String, name: String, later: Boolean) = action(sign, raised, white).apply {
                textSize = 20f
                background = shape(raised, 16)
                contentDescription = "$title: $name"
                setOnClickListener {
                    val next = SpeakerGroup.offset(prefs.speakerOffsetMs(id), later)
                    prefs.setSpeakerOffsetMs(id, next)
                    StreamController.setSpeakerOffset(this@HomePodMusicLauncherActivity, id, next)
                    value.text = "$next мс"
                }
            }
            offsetsBox.addView(row().apply {
                addView(label(title, 16f), margins(0, -2, weight = 1f))
                addView(button("−", "раніше", false), margins(dp(48), dp(48)))
                addView(value, margins(dp(72), -2))
                addView(button("+", "пізніше", true), margins(dp(48), dp(48)))
            }, margins(-1, -2, top = 12))
        }
    }

    // ------------------------------------------------------------------ state on screen

    /** Speakers to list: everything found, plus any that play but dropped out of the search. */
    private fun rooms(): List<Pair<String, String>> {
        val found = discovered.map { it.identity to it.displayName }
        val known = found.map { it.first }.toSet()
        return (found + session.speakers.filterNot { it.identity in known }.map { it.identity to it.name })
            .sortedBy { it.second.lowercase() }
    }

    private fun phase(): QuickConnectPolicy.Phase = QuickConnectPolicy.phase(
        hasPermissions = StreamController.hasRuntimePermissions(this),
        pending = pending.isNotEmpty(),
        streaming = sessionActive,
        silenceMs = AudioCaptureService.silenceMs,
        reconnecting = session.speakers.any { it.status == SpeakerStatus.RECONNECTING },
        needsAction = session.speakers.any {
            it.status == SpeakerStatus.NEEDS_PIN || it.status == SpeakerStatus.NEEDS_PASSWORD ||
                it.status == SpeakerStatus.NEEDS_ACCEPT
        },
        failed = notice != null || failures.isNotEmpty(),
        targetOnline = discovered.isNotEmpty()
    )

    /** The only place that writes the headline and status, so an error is not overwritten. */
    private fun renderStatus() {
        val names = rooms().toMap()
        val playing = playingIds().map { names[it].orEmpty() }.sorted()
        val failed = failures.keys.mapNotNull { names[it] }
        val current = phase()
        headline.text = when (current) {
            QuickConnectPolicy.Phase.NEEDS_PERMISSIONS -> "Потрібен дозвіл"
            QuickConnectPolicy.Phase.SEARCHING -> "Шукаємо колонки"
            QuickConnectPolicy.Phase.READY -> "Де грати?"
            QuickConnectPolicy.Phase.CONNECTING -> "Підключаємо…"
            QuickConnectPolicy.Phase.NEEDS_ACTION -> "Потрібен код"
            QuickConnectPolicy.Phase.RECONNECTING -> "Відновлюємо зв’язок"
            QuickConnectPolicy.Phase.STREAMING, QuickConnectPolicy.Phase.STREAMING_SILENT ->
                if (current == QuickConnectPolicy.Phase.STREAMING_SILENT) "Підключено, але тиша"
                else if (playing.size > 1) "Грає на ${playing.size} колонках" else "Грає: ${playing.joinToString()}"
            QuickConnectPolicy.Phase.FAILED -> "Не підключилося"
        }
        status.text = when (current) {
            QuickConnectPolicy.Phase.NEEDS_PERMISSIONS ->
                "Android має дозволити пошук колонок у Wi-Fi та захоплення звуку."
            QuickConnectPolicy.Phase.SEARCHING -> "Телефон і HomePod мають бути в одній мережі Wi-Fi."
            QuickConnectPolicy.Phase.READY -> "Познач одну або кілька колонок"
            QuickConnectPolicy.Phase.CONNECTING -> "Якщо Android запитає про запис екрана, підтвердь."
            QuickConnectPolicy.Phase.NEEDS_ACTION -> "Відкрий налаштування → «Код або пароль колонки»."
            QuickConnectPolicy.Phase.RECONNECTING -> "HomePod не відповідає, пробуємо ще раз."
            QuickConnectPolicy.Phase.STREAMING -> when {
                failed.isNotEmpty() -> "Не підключилося: ${failed.joinToString()}"
                playing.size > 1 -> playing.joinToString(" + ")
                discovered.size > 1 -> "Увімкни ще одну, щоб грати разом"
                else -> "Звук іде на HomePod"
            }
            QuickConnectPolicy.Phase.STREAMING_SILENT ->
                "Увімкни трек у YouTube Music. Якщо він уже грає, застосунок не дає захопити звук."
            QuickConnectPolicy.Phase.FAILED -> notice ?: "Подробиці біля колонки нижче."
        }
        val bad = current == QuickConnectPolicy.Phase.STREAMING_SILENT || (sessionActive && failed.isNotEmpty())
        status.setTextColor(if (bad) warning else muted)
    }

    private fun render() {
        if (!::settingsPage.isInitialized) return
        renderStatus()
        val rooms = rooms()
        val order = rooms.map { it.first }
        // Cards are reused: rebuilding them would drop a slider from under the finger.
        if (cards.keys.toList() != order) {
            val old = HashMap(cards)
            cards.clear()
            speakersBox.removeAllViews()
            for (id in order) {
                val item = old[id] ?: SpeakerCard(id)
                cards[id] = item
                speakersBox.addView(item.view, margins(-1, -2, top = if (cards.size == 1) 0 else 12))
            }
        }
        for ((id, title) in rooms) cards.getValue(id).show(title)

        val volumes = playingVolumes()
        groupBox.visibility = if (volumes.size > 1) View.VISIBLE else View.GONE
        groupSlider.show(volumes.values.maxOrNull() ?: 0f, "Гучність усіх колонок")

        val chosen = rooms.filter { it.first in selected }
        stopButton.visibility = if (sessionActive && pending.isEmpty()) View.VISIBLE else View.GONE
        stopButton.isEnabled = QuickConnectPolicy.shouldEnableStop(session.capturing, pending.isNotEmpty())
        val (text, enabled) = when {
            pending.isNotEmpty() -> "Скасувати" to true
            !StreamController.hasRuntimePermissions(this) -> "Надати дозволи" to true
            sessionActive -> "YouTube Music" to true
            chosen.size > 1 -> "Грати на ${chosen.size} колонках" to true
            chosen.size == 1 -> "Грати: ${chosen[0].second}" to true
            else -> "Познач колонку" to false
        }
        primaryButton.text = text
        primaryButton.isEnabled = enabled
        primaryButton.background = shape(if (enabled && pending.isEmpty()) accent else raised, 20)
        primaryButton.setTextColor(if (pending.isNotEmpty()) white else if (enabled) onAccent else muted)
    }

    // ------------------------------------------------------------------ diagnostics

    /** Android 17 has a separate LAN permission; report what the system actually decided. */
    private fun localNetworkState(): String {
        if (android.os.Build.VERSION.SDK_INT < 37) return "not separate on this Android"
        val granted = checkSelfPermission(Prefs.LOCAL_NETWORK) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return if (granted) "granted" else "NOT granted"
    }

    private fun copyDiagnostics() {
        val snapshot = AudioCaptureService.state.value
        val audio = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        val music = android.media.AudioManager.STREAM_MUSIC
        val report = buildString {
            appendLine("HomePod Music v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE}) / Android ${android.os.Build.VERSION.SDK_INT}")
            appendLine("Phone: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            appendLine("Local network access: ${localNetworkState()}")
            appendLine("Permissions granted: ${StreamController.hasRuntimePermissions(this@HomePodMusicLauncherActivity)}")
            appendLine("Discovered: ${discovered.size}, selected: ${selected.size}, active: ${snapshot.capturing}")
            appendLine("Pending: ${pending.size}, notice: ${notice ?: "none"}, failures: ${failures.size}")
            appendLine("Audio packets: ${AudioCaptureService.packetsCaptured}, silent for: ${AudioCaptureService.silenceMs / 1000} s, level: ${AudioCaptureService.level}")
            appendLine("Buffer: ${AudioCaptureService.latencyMs} ms, volume keys: ${prefs.volumeKeysControlSpeakers}, phone volume: ${audio.getStreamVolume(music)}/${audio.getStreamMaxVolume(music)}")
            for (speaker in snapshot.speakers) {
                appendLine("${speaker.name}: ${speaker.status} (${speaker.transport}) volume ${Math.round(speaker.volume * 100)}%, offset ${prefs.speakerOffsetMs(speaker.identity)} ms, ${speaker.message.orEmpty()} ${speaker.stats}")
            }
            appendLine("--- recent logs ---")
            LogServer.snapshot().takeLast(45).forEach { appendLine(it) }
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("HomePod diagnostics", report))
        Toast.makeText(this, "Діагностику скопійовано. Перевір її перед надсиланням.", Toast.LENGTH_LONG).show()
    }
}
