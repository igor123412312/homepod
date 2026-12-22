"""Offline patch regressions against SOURCE-SHAPE fixtures (not an Android device)."""
import pathlib
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from prepare import APP_ID, SOURCE_REF, SOURCE_COMMIT, patch_capture, patch_gradle, patch_manifest, patch_tile, patch_app_and_tile_strings, patch_permissions, patch_prefs, patch_log_server, patch_consent, patch_personal_build_type, patch_without_notification_access, patch_main_activity, patch_service_for_groups, patch_volume_keys, patch_volume_keys_test, patch_audio_sink, patch_stream_session, patch_airplay2_sink, patch_timing_server, VERSION_CODE, VERSION_NAME, prepare

SAMPLE_MANIFEST = '''<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" xmlns:tools="http://schemas.android.com/tools">
<uses-permission android:name="android.permission.INTERNET"/>
<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK"/>
<application android:allowBackup="true" android:icon="@mipmap/ic_launcher"
 android:roundIcon="@mipmap/ic_launcher_round" android:usesCleartextTraffic="true">
<activity
    android:name=".MainActivity"
    android:exported="true">
<intent-filter>
<action android:name="android.intent.action.MAIN" />
<category android:name="android.intent.category.LAUNCHER" />
</intent-filter>
<meta-data android:name="android.app.shortcuts" android:resource="@xml/shortcuts" />
</activity>
<activity android:name=".ShortcutActivity" android:exported="true" />
<service android:name=".service.AirPlayTileService" android:exported="true" />
<!-- Shizuku (optional privileged helper) -->
<provider
    android:name="rikka.shizuku.ShizukuProvider"
    android:authorities="${applicationId}.shizuku"
    android:enabled="true"
    android:exported="true"
    android:multiprocess="false"
    android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" />
<!-- NotificationListenerService for MediaSession access -->
<service
    android:name=".service.NotificationListener"
    android:exported="true"
    android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
    <intent-filter>
        <action android:name="android.service.notification.NotificationListenerService" />
    </intent-filter>
</service>
</application></manifest>'''
SAMPLE_CAPTURE = '''class AudioCaptureService {
    val level: Float get() = instance?.session?.engine?.level ?: 0f
    private fun endSession(reason: String) {
        tracker.pause()
        sessionJobs.forEach { it.cancel() }
    }
    fun check() {
                val pkg = info.packageName ?: continue
                if (info.isPlaying && s.engine.silenceMs > 6000 && pkg !in warned) { warn() }
    }
    fun park() { am.setStreamVolume(AudioManager.STREAM_MUSIC, VolumeKeyPolicy.parkedIndex(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0) }
    val settings = SessionSettings(latencyMs = prefs.latencyMs.coerceIn(150, 4000))
    val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    fun alert() { val open = PendingIntent.getActivity(this, 5, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE) }
    suspend fun openSource() {
        if (prefs.useShizukuCapture && Build.VERSION.SDK_INT >= 33) {
          useShizuku()
        }
        val projection = mediaProjection ?: return null
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .apply { prefs.captureUsages.forEach { addMatchingUsage(it) } }
            .build()
    }
}'''
SAMPLE_TILE = '''package com.airplay.streamer.service
import com.airplay.streamer.TileDeviceActivity
fun onClick() {
  val last = Prefs(this).lastSpeakers
  val devices = DiscoveryRepository.getInstance(this).devices.value.filter { it.identity in last }
  if (devices.isNotEmpty() && StreamController.canConnectSilently(this)) {
    devices.forEach { StreamController.connect(this, it) }
  } else {
    openPicker()
  }
}
fun openPicker() {
  val intent = Intent(this, TileDeviceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
}'''
SAMPLE_STRINGS = '<resources><string name="app_name">centuryplay</string><string name="tile_label">airplay</string><string name="alert_capture_blocked">%1$s: set up shizuku</string></resources>'
SAMPLE_CONSENT = '''Toast.makeText(this, R.string.capture_permission_denied, Toast.LENGTH_SHORT).show()
Toast.makeText(this, R.string.permission_required, Toast.LENGTH_LONG).show()
add(Manifest.permission.RECORD_AUDIO)
if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)'''
SAMPLE_MAIN = "!hasListener && prefs.showNowPlaying -> Setup.NOTIFICATION_ACCESS"

SAMPLE_KEYS = 'fun parkedIndex(maxIndex: Int): Int = if (maxIndex >= 50) 1 else 0'
SAMPLE_KEYS_TEST = 'assertEquals(0, VolumeKeyPolicy.parkedIndex(15))'
SAMPLE_SINK = 'class StreamContext(\n    val latencyFrames: Long,\n)'
SAMPLE_SESSION = '''@Volatile var volume: Float = 0.5f
        entry.removed = false
        entry.job = scope.launch { connectWithRetry(entry, initial = true) }
        scope.launch { sink.setVolume(entry.volume) }
'''
SAMPLE_AIRPLAY2 = '''    private val packetsResent = AtomicLong()
        firstPacket = false
        }.onFailure { LogServer.d(TAG, "setVolume failed: ${it.message}") }
    "${packetsSent.get()} pkts · ${packetsResent.get()} resent"
'''
SAMPLE_TIMING = '''    private var socket: DatagramSocket? = null
                    if (packet.length < 32) continue
'''

class PatchTests(unittest.TestCase):
    def test_fixed_release(self):
        self.assertEqual(SOURCE_REF, 'v2.1.2')
        self.assertEqual(SOURCE_COMMIT, 'e241344a61008936186718ee0b2feec40ab81e79')

    def test_manifest_launcher_and_package_visibility(self):
        patched = patch_manifest(SAMPLE_MANIFEST)
        root = ET.fromstring(patched)
        self.assertEqual(patched.count('android.intent.category.LAUNCHER'), 1)
        self.assertIn('android:name=".HomePodMusicLauncherActivity"', patched)
        self.assertEqual(root.find('queries/package').attrib['{http://schemas.android.com/apk/res/android}name'],
                         'com.google.android.apps.youtube.music')
        self.assertIn('ic_homepod_music', patched)
        self.assertNotIn('@mipmap/ic_launcher', patched)
        self.assertNotIn('android.permission.ACCESS_LOCAL_NETWORK', patched)
        self.assertIn('android:allowBackup="false"', patched)
        self.assertIn('tools:node="remove"', patched)

    def test_manifest_disables_sensitive_notification_listener(self):
        patched = patch_manifest(SAMPLE_MANIFEST)
        self.assertNotIn('BIND_NOTIFICATION_LISTENER_SERVICE', patched)
        self.assertNotIn('android.service.notification.NotificationListenerService', patched)
        self.assertIn('AirPlayTileService', patched)
        self.assertIn('HomePodMusicLauncherActivity', patched)

    def test_uid_filter_and_shizuku_disabled(self):
        patched = patch_capture(SAMPLE_CAPTURE)
        self.assertIn('addMatchingUid(ytmUid)', patched)
        self.assertIn('com.google.android.apps.youtube.music', patched)
        self.assertIn('false && prefs.useShizukuCapture', patched)
        self.assertIn('getOrNull() ?: return null', patched)
        self.assertIn('prefs.captureUsages.forEach { addMatchingUsage(it) }', patched)

    def test_diagnostic_server_local_only(self):
        actual = patch_log_server('serverSocket = ServerSocket(PORT)')
        self.assertIn('java.net.InetAddress.getLoopbackAddress()', actual)

    def test_tile_user_consent_flow(self):
        patched = patch_tile(SAMPLE_TILE)
        self.assertIn('HomePodMusicLauncherActivity::class.java', patched)
        self.assertIn('EXTRA_QUICK_CONNECT, true', patched)
        self.assertNotIn('devices.forEach { StreamController.connect(this, it) }', patched)
        self.assertNotIn('TileDeviceActivity::class.java', patched)
        self.assertIn('openPicker()', patched)

    def test_id_and_labels(self):
        self.assertIn(APP_ID, patch_gradle('applicationId = "com.airplay.streamer"\nversionCode = 7\nversionName = "2.1.2"\nimplementation("dev.rikka.shizuku:provider:13.1.5")'))
        self.assertIn(f'versionCode = {VERSION_CODE}', patch_gradle('applicationId = "com.airplay.streamer"\nversionCode = 7\nversionName = "2.1.2"\nimplementation("dev.rikka.shizuku:provider:13.1.5")'))
        self.assertIn('HomePod Music', patch_app_and_tile_strings(SAMPLE_STRINGS))
        self.assertIn('<string name="tile_label">HomePod Music</string>', patch_app_and_tile_strings(SAMPLE_STRINGS))

    def test_instrumentation_runner_and_deps(self):
        from prepare import patch_instrumentation_gradle
        output = patch_instrumentation_gradle('targetSdk = 35\ntestImplementation("junit:junit:4.13.2")')
        self.assertIn('testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"', output)
        self.assertIn('androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")', output)

    def test_optional_notifications_do_not_block_stream(self):
        controller = 'if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.POST_NOTIFICATIONS); add(Manifest.permission.NEARBY_WIFI_DEVICES) }\nif (Build.VERSION.SDK_INT >= 37) add("android.permission.ACCESS_LOCAL_NETWORK")'
        patched = patch_permissions(controller)
        self.assertNotIn('POST_NOTIFICATIONS', patched)
        self.assertIn('NEARBY_WIFI_DEVICES', patched)
        self.assertNotIn('ACCESS_LOCAL_NETWORK', patched)
        updated = patch_prefs('return exists && context.checkSelfPermission(LOCAL_NETWORK) != android.content.pm.PackageManager.PERMISSION_GRANTED')
        self.assertIn('targetSdkVersion >= 37', updated)
        consent = SAMPLE_CONSENT
        self.assertEqual(patch_consent(consent).count('POST_NOTIFICATIONS'), 0)
        self.assertIn('RECORD_AUDIO', patch_consent(consent))

    def test_screen_controls_every_speaker(self):
        code = (ROOT/'overlay/HomePodMusicLauncherActivity.kt').read_text()
        for action in [
            'StreamController.stopAll(this)', 'StreamController.connect(this, device)',
            'StreamController.disconnect(this, id)', 'StreamController.setSpeakerVolume(id, value)',
            'SpeakerGroup.scale(', 'repository.refresh()', 'openYoutubeMusic()', 'MainActivity::class.java',
            'QuickConnectPolicy.connectAction(', 'SpeakerStatus.NEEDS_PIN', 'SpeakerStatus.NEEDS_ACCEPT',
            'SpeakerStatus.FAILED', 'CONNECT_TIMEOUT_MS', 'startDiscoveryIfPermitted()',
            'if (quickStart && !StreamController.hasRuntimePermissions(this)) requestMissingPermissions()',
        ]:
            self.assertIn(action, code, action)
        self.assertEqual(code.count('status.text = when'), 1, 'one place decides what the status says')
        self.assertNotIn('activeReceiverId', code, 'volume must not depend on the first speaker only')
        self.assertNotIn('BOOT_COMPLETED', code)

    def test_volume_keys_work_both_ways(self):
        self.assertIn('parkedIndex(maxIndex: Int): Int = 1', patch_volume_keys(SAMPLE_KEYS))
        self.assertIn('assertEquals(1,', patch_volume_keys_test(SAMPLE_KEYS_TEST))
        service = patch_service_for_groups(SAMPLE_CAPTURE)
        self.assertIn('if (prefs.volumeKeysControlSpeakers) VolumeKeyPolicy.parkedIndex', service)
        self.assertNotIn('Intent(this, MainActivity::class.java)', service)

    def test_group_gets_a_longer_buffer(self):
        self.assertIn('@Volatile var latencyFrames: Long', patch_audio_sink(SAMPLE_SINK))
        self.assertIn('SpeakerGroup.expected', patch_service_for_groups(SAMPLE_CAPTURE))
        session = patch_stream_session(SAMPLE_SESSION)
        self.assertLess(session.index('latencyFrames = groupFrames'), session.index('connectWithRetry'))
        self.assertIn('volumeSender.run', session)

    def test_diagnostics_show_timing_and_volume_reply(self):
        sink = patch_airplay2_sink(SAMPLE_AIRPLAY2)
        self.assertIn('clock requests ${timingServer.requests.get()}', sink)
        self.assertIn('volume reply $volumeReply', sink)
        self.assertIn('requests.incrementAndGet()', patch_timing_server(SAMPLE_TIMING))

    def test_only_needed_components_are_exported(self):
        ns = '{http://schemas.android.com/apk/res/android}'
        root = ET.fromstring(patch_manifest(SAMPLE_MANIFEST))
        exported = {e.get(ns + 'name') for e in root.find('application') if e.get(ns + 'exported') == 'true'}
        self.assertEqual(exported, {'.HomePodMusicLauncherActivity', '.service.AirPlayTileService'})
        self.assertEqual(root.find('application').get(ns + 'usesCleartextTraffic'), 'false')
        self.assertNotIn('android.app.shortcuts', patch_manifest(SAMPLE_MANIFEST))

    def test_personal_build_is_not_debuggable(self):
        patched = patch_personal_build_type('buildTypes {\n debug { isDebuggable = true }\n}')
        block = patched.split('create("personal") {')[1].split('}')[0]
        self.assertIn('isDebuggable = false', block)
        self.assertIn('checkReleaseBuilds = false', patched)
        self.assertIn('isMinifyEnabled = false', block)
        self.assertIn('signingConfigs.getByName("debug")', block)

    def test_stop_and_silence_work_without_notification_access(self):
        patched = patch_without_notification_access(SAMPLE_CAPTURE)
        self.assertIn('else com.airplay.streamer.LocalPlayer.pause(this)', patched)
        self.assertIn('isMusicActive', patched)
        self.assertNotIn('?: continue', patched)
        self.assertIn('val silenceMs: Long', patched)

    def test_refused_consent_reaches_the_launcher(self):
        self.assertEqual(patch_consent(SAMPLE_CONSENT).count('ConsentSignal.refused()'), 2)
        code = (ROOT/'overlay/HomePodMusicLauncherActivity.kt').read_text()
        self.assertIn('ConsentSignal.refusals', code)
        self.assertIn('sessionActive get() = session.isStreaming', code)

    def test_no_shizuku_advice_in_alert(self):
        self.assertNotIn('shizuku', patch_app_and_tile_strings(SAMPLE_STRINGS))

    def test_workflow_ships_the_personal_build(self):
        text = (ROOT/'.github/workflows/build-apk.yml').read_text()
        self.assertIn('assemblePersonal', text)
        self.assertIn(f'APP_VERSION: "{VERSION_NAME}"', text)

    def test_fail_closed_on_changed_upstream(self):
        for fn, text in [(patch_capture,'outdated engine'), (patch_manifest,'<manifest></manifest>'),
                         (patch_tile, 'outdated tile'), (patch_app_and_tile_strings, '<resources/>'), (patch_permissions, 'outdated permissions'), (patch_prefs, 'outdated prefs'), (patch_log_server, 'outdated logs'), (patch_consent, 'outdated consent'), (patch_personal_build_type, 'outdated gradle'),
                         (patch_without_notification_access, 'outdated engine'), (patch_main_activity, 'outdated screen'), (patch_service_for_groups, 'x'), (patch_volume_keys, 'x'), (patch_volume_keys_test, 'x'), (patch_audio_sink, 'x'), (patch_stream_session, 'x'), (patch_airplay2_sink, 'x'), (patch_timing_server, 'x')]:
            with self.assertRaises(RuntimeError): fn(text)

    def test_prepare_checkout_and_reject_double_patch(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            inputs = {
                'app/build.gradle.kts': 'applicationId = "com.airplay.streamer"\nversionCode = 7\nversionName = "2.1.2"\nimplementation("dev.rikka.shizuku:provider:13.1.5")\ntargetSdk = 35\ntestImplementation("junit:junit:4.13.2")\nbuildTypes {\n}',
                'app/src/main/res/values/strings.xml': SAMPLE_STRINGS,
                'app/src/main/AndroidManifest.xml': SAMPLE_MANIFEST,
                'app/src/main/java/com/airplay/streamer/service/AudioCaptureService.kt': SAMPLE_CAPTURE,
                'app/src/main/java/com/airplay/streamer/service/AirPlayTileService.kt': SAMPLE_TILE,
                'app/src/main/java/com/airplay/streamer/service/StreamController.kt': 'if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.POST_NOTIFICATIONS); add(Manifest.permission.NEARBY_WIFI_DEVICES) }\nif (Build.VERSION.SDK_INT >= 37) add("android.permission.ACCESS_LOCAL_NETWORK")',
                'app/src/main/java/com/airplay/streamer/util/LogServer.kt': 'serverSocket = ServerSocket(PORT)',
                'app/src/main/java/com/airplay/streamer/util/Prefs.kt': 'return exists && context.checkSelfPermission(LOCAL_NETWORK) != android.content.pm.PackageManager.PERMISSION_GRANTED',
                'app/src/main/java/com/airplay/streamer/router/MediaProjectionConsentActivity.kt': SAMPLE_CONSENT,
                'app/src/main/java/com/airplay/streamer/MainActivity.kt': SAMPLE_MAIN,
                'app/src/main/java/com/airplay/streamer/service/VolumeKeyPolicy.kt': SAMPLE_KEYS,
                'app/src/test/java/com/airplay/streamer/service/VolumeKeyPolicyTest.kt': SAMPLE_KEYS_TEST,
                'app/src/main/java/com/airplay/streamer/engine/AudioSink.kt': SAMPLE_SINK,
                'app/src/main/java/com/airplay/streamer/engine/StreamSession.kt': SAMPLE_SESSION,
                'app/src/main/java/com/airplay/streamer/airplay2/AirPlay2Sink.kt': SAMPLE_AIRPLAY2,
                'app/src/main/java/com/airplay/streamer/airplay2/NtpTimingServer.kt': SAMPLE_TIMING,
                'LICENSE': 'GNU AFFERO GENERAL PUBLIC LICENSE Version 3',
            }
            for rel, content in inputs.items():
                f = root / rel
                f.parent.mkdir(parents=True, exist_ok=True)
                f.write_text(content, encoding='utf-8')
            prepare(src=root, download=False)
            self.assertTrue((root / 'app/src/main/java/com/airplay/streamer/HomePodMusicLauncherActivity.kt').is_file())
            self.assertTrue((root / 'app/src/main/java/com/airplay/streamer/QuickConnectPolicy.kt').is_file())
            self.assertEqual((root / 'LICENSE').read_text(), inputs['LICENSE'])
            self.assertIn('addMatchingUid(ytmUid)', (root / 'app/src/main/java/com/airplay/streamer/service/AudioCaptureService.kt').read_text())
            self.assertIn('HomePodMusicLauncherActivity', (root / 'app/src/main/java/com/airplay/streamer/service/AirPlayTileService.kt').read_text())
            with self.assertRaises(RuntimeError): prepare(src=root, download=False)

    def test_rejects_wrong_git_commit_before_patching(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            (root / '.git').mkdir()
            with patch('prepare.subprocess.check_output', return_value='deadbeef\n'):
                with self.assertRaisesRegex(RuntimeError, 'Unexpected centuryplay commit'):
                    prepare(src=root, download=False)

    def test_upstream_precheck_is_transactional(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            f = root / 'app/build.gradle.kts'
            f.parent.mkdir(parents=True)
            f.write_text('applicationId = "com.airplay.streamer"\nversionCode = 7\nversionName = "2.1.2"\nimplementation("dev.rikka.shizuku:provider:13.1.5")\ntargetSdk = 35\ntestImplementation("junit:junit:4.13.2")\nbuildTypes {\n}')
            with self.assertRaises(FileNotFoundError): prepare(src=root, download=False)
            self.assertEqual(f.read_text(), 'applicationId = "com.airplay.streamer"\nversionCode = 7\nversionName = "2.1.2"\nimplementation("dev.rikka.shizuku:provider:13.1.5")\ntargetSdk = 35\ntestImplementation("junit:junit:4.13.2")\nbuildTypes {\n}')

    def test_launcher_has_no_automatic_background_capture(self):
        text = (ROOT/'overlay/HomePodMusicLauncherActivity.kt').read_text()
        self.assertIn('EXTRA_QUICK_CONNECT', text)
        self.assertIn('SpeakerStatus.NEEDS_ACCEPT', text)
        self.assertIn('SpeakerGroup.autoStart(selected', text)
        self.assertIn('registerForActivityResult', text)
        self.assertIn('StreamController.connect(this, device)', text)
        self.assertIn('QuickConnectPolicy.readyToLaunch(session.capturing, sessionActive)', text)
        self.assertNotIn('BOOT_COMPLETED', text)
        self.assertIn('putStringSet(KEY_SELECTED, ids)', text)
        self.assertNotIn('prefs.lastSpeakers =', text)

if __name__ == '__main__': unittest.main()
