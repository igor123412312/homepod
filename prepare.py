#!/usr/bin/env python3
"""Assemble reproducible personal Android UI + YouTube Music-only capture patch.

The sender itself is g8row/centuryplay v2.1.2 (AGPL-3.0).
No binaries or third-party source are bundled with this patch distribution.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import re
import shutil
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
SOURCE_URL = 'https://github.com/g8row/centuryplay.git'
SOURCE_REF = 'v2.1.2'
SOURCE_COMMIT = 'e241344a61008936186718ee0b2feec40ab81e79'  # GitHub-verified release tag
SOURCE_DIR = ROOT / '_centuryplay'
APP_ID = 'ua.homepodmusic.personalcast'
VERSION_NAME = '0.9.2'
VERSION_CODE = 13
YTM_PACKAGE = 'com.google.android.apps.youtube.music'


def substitute_exactly_once(source: str, pattern: str, replace: str, description: str, flags=0) -> str:
    result, changes = re.subn(pattern, replace, source, count=1, flags=flags)
    if changes != 1:
        raise RuntimeError(f'{description}: source layout changed, expected 1 match; got {changes}')
    return result


def patch_gradle(source: str) -> str:
    source = substitute_exactly_once(source,
        r'applicationId\s*=\s*"com\.airplay\.streamer"',
        f'applicationId = "{APP_ID}"', 'applicationId')
    source = substitute_exactly_once(source,
        r'versionCode\s*=\s*7',
        f'versionCode = {VERSION_CODE}', 'new versionCode')
    source = substitute_exactly_once(source,
        r'versionName\s*=\s*"2\.1\.2"',
        f'versionName = "{VERSION_NAME}"', 'product versionName')
    return substitute_exactly_once(source,
        r'\s*implementation\("dev\.rikka\.shizuku:provider:13\.1\.5"\)',
        '', 'disable unused Shizuku provider dependency')


def patch_personal_build_type(source: str) -> str:
    """Add the build that is installed on the phone.

    The debug build is debuggable, so anyone with USB access can read its saved pairing
    keys. "personal" is the same code without that flag. It is not minified, and it is
    signed with the same key as debug (the persistent one when CI has the secret).
    """
    return substitute_exactly_once(source,
        r'(buildTypes\s*\{)',
        lambda m: 'lint { checkReleaseBuilds = false }\n\n    ' + m.group(1) + """
        create("personal") {
            isDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }""",
        'personal build type')


def patch_strings(source: str) -> str:
    source = substitute_exactly_once(source,
        r'<string name="alert_capture_blocked">[^<]*</string>',
        '<string name="alert_capture_blocked">%1$s грає, але звук не захоплюється. '
        'Можливо, застосунок забороняє захоплення звуку.</string>', 'capture alert without Shizuku')
    return substitute_exactly_once(source,
        r'<string name="app_name">[^<]*</string>',
        '<string name="app_name">HomePod Music</string>', 'app_name')


def patch_manifest(source: str) -> str:
    if '<queries>' in source:
        raise RuntimeError('Upstream has a <queries> element; merge it explicitly before updating')
    source = substitute_exactly_once(source,
        r'<intent-filter>\s*<action\s+android:name="android\.intent\.action\.MAIN"\s*/>\s*'
        r'<category\s+android:name="android\.intent\.category\.LAUNCHER"\s*/>\s*</intent-filter>',
        '', 'upstream launcher intent', flags=re.S)
    new_launcher = '''<activity
            android:name=".HomePodMusicLauncherActivity"
            android:exported="true"
            android:theme="@style/Theme.AirPlayStreamer">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
        '''
    source = substitute_exactly_once(source,
        r'<activity\s+android:name="\.MainActivity"',
        new_launcher + '<activity android:name=".MainActivity"', 'MainActivity')
    # Android package visibility is needed for PackageManager.getLaunchIntentForPackage.
    source = substitute_exactly_once(source,
        r'<application\b',
        f'<queries><package android:name="{YTM_PACKAGE}" /></queries>\n    <application',
        'manifest application')
    source = substitute_exactly_once(source,
        r'android:icon="@mipmap/ic_launcher"',
        'android:icon="@drawable/ic_homepod_music"', 'app icon')
    source = substitute_exactly_once(source,
        r'android:roundIcon="@mipmap/ic_launcher_round"',
        'android:roundIcon="@drawable/ic_homepod_music"', 'round icon')
    # Notification access is not needed for MediaProjection audio capture. Declaring
    # a notification listener can trigger Play Protect enhanced fraud protection
    # when a personal build is installed outside Google Play.
    source = substitute_exactly_once(source,
        r'\s*<!-- NotificationListenerService for MediaSession access -->\s*'
        r'<service\s+android:name="\.service\.NotificationListener"\s+'
        r'android:exported="true"\s+'
        r'android:permission="android\.permission\.BIND_NOTIFICATION_LISTENER_SERVICE">\s*'
        r'<intent-filter>\s*'
        r'<action\s+android:name="android\.service\.notification\.NotificationListenerService"\s*/>\s*'
        r'</intent-filter>\s*</service>',
        '\n', 'remove unnecessary notification listener', flags=re.S)
    if ('BIND_NOTIFICATION_LISTENER_SERVICE' in source or
            'android.service.notification.NotificationListenerService' in source):
        raise RuntimeError('Sensitive notification listener remains declared')
    # Target SDK 35 inherits LAN access from INTERNET on Android 17.
    source = substitute_exactly_once(source,
        r'<uses-permission\s+android:name="android\.permission\.ACCESS_LOCAL_NETWORK"\s*/>',
        '', 'remove premature LAN permission')
    source = substitute_exactly_once(source,
        r'android:allowBackup="true"',
        'android:allowBackup="false"', 'do not back up pairing credentials')
    # The privileged Shizuku provider is outside this app's scope and was exported
    # to other packages. Remove the component from the final merged manifest.
    source = substitute_exactly_once(source,
        r'\s*<!-- Shizuku \(optional privileged helper\) -->\s*'
        r'<provider\s+android:name="rikka\.shizuku\.ShizukuProvider"\s+'
        r'android:authorities="\$\{applicationId\}\.shizuku"\s+'
        r'android:enabled="true"\s+android:exported="true"\s+'
        r'android:multiprocess="false"\s+'
        r'android:permission="android\.permission\.INTERACT_ACROSS_USERS_FULL"\s*/>',
        '\n        <provider android:name="rikka.shizuku.ShizukuProvider" tools:node="remove" />',
        'remove exported privileged provider', flags=re.S)
    # MainActivity is no longer the launcher: only this app opens it. Its static shortcut
    # pointed at the upstream package name and could never work here.
    source = substitute_exactly_once(source,
        r'(<activity android:name="\.MainActivity"\s+android:exported=)"true"',
        r'\g<1>"false"', 'advanced screen is internal')
    source = substitute_exactly_once(source,
        r'\s*<meta-data\s+android:name="android\.app\.shortcuts"\s+'
        r'android:resource="@xml/shortcuts"\s*/>',
        '', 'remove shortcut to upstream package')
    # Launcher shortcuts start with this app's own identity, so other apps need no access.
    source = substitute_exactly_once(source,
        r'(android:name="\.ShortcutActivity"\s+android:exported=)"true"',
        r'\g<1>"false"', 'shortcut target is internal')
    # AirPlay uses raw sockets, which this flag does not cover; nothing uses HTTP URLs.
    source = substitute_exactly_once(source,
        r'android:usesCleartextTraffic="true"',
        'android:usesCleartextTraffic="false"', 'no cleartext HTTP')
    # Fail closed if malformed manifest or exported launcher incorrectly configured.
    root = ET.fromstring(source)
    android_ns = '{http://schemas.android.com/apk/res/android}'
    launchers = []
    for activity in root.findall('./application/activity'):
        for inf in activity.findall('./intent-filter'):
            actions = [a.get(android_ns + 'name') for a in inf.findall('./action')]
            cats = [c.get(android_ns + 'name') for c in inf.findall('./category')]
            if 'android.intent.action.MAIN' in actions and 'android.intent.category.LAUNCHER' in cats:
                launchers.append(activity.get(android_ns + 'name'))
    if launchers != ['.HomePodMusicLauncherActivity']:
        raise RuntimeError(f'Expected one personal launcher, found: {launchers}')
    return source


def patch_capture(source: str) -> str:
    # Our product MUST capture *only* YTM; privileged Shizuku branch bypasses
    # Android's per-UID AudioPlaybackCapture configuration. Disable this path.
    source = substitute_exactly_once(source,
        r'if\s*\(prefs\.useShizukuCapture\s*&&\s*Build\.VERSION\.SDK_INT\s*>=\s*33\)\s*\{',
        'if (false && prefs.useShizukuCapture && Build.VERSION.SDK_INT >= 33) {',
        'optional privileged audio source')
    # Keep the upstream usage filters and additionally restrict to YTM UID.
    # Android's public Builder supports matchingUsage AND matchingUid together.
    source = substitute_exactly_once(source,
        r'(val config\s*=\s*AudioPlaybackCaptureConfiguration\.Builder\(projection\)\s*'
        r'\.apply\s*\{\s*prefs\.captureUsages\.forEach\s*\{\s*addMatchingUsage\(it\)\s*\}\s*\})',
        r'''\g<1>
                .apply {
                    // MediaProjection respects the source app's capture policy.
                    val ytmUid = runCatching {
                        packageManager.getApplicationInfo(
                            "com.google.android.apps.youtube.music", 0
                        ).uid
                    }.getOrNull() ?: return null
                    addMatchingUid(ytmUid)
                }''',
        'MediaProjection UID filter', flags=re.S)
    if source.count('addMatchingUid(ytmUid)') != 1:
        raise RuntimeError('Unexpected capture filter count')
    return source


def patch_without_notification_access(source: str) -> str:
    """Replace two features that silently died with the notification listener."""
    source = substitute_exactly_once(source,
        r'(val level: Float get\(\) = instance\?\.session\?\.engine\?\.level \?: 0f)',
        r'''\g<1>

        /** Milliseconds of continuous digital silence, for the status and diagnostics. */
        val silenceMs: Long get() = instance?.session?.engine?.silenceMs ?: 0L
        val packetsCaptured: Long get() = instance?.session?.engine?.packetsCaptured ?: 0L
        val latencyMs: Long get() = instance?.session?.engine?.context?.let { it.latencyFrames * 1000 / it.sampleRate } ?: 0L''',
        'expose capture health')
    # Stop must also stop the music, or it continues from the phone speaker.
    source = substitute_exactly_once(source,
        r'tracker\.pause\(\)(\s*sessionJobs\.forEach)',
        r'if (tracker.hasAccess) tracker.pause() else com.airplay.streamer.LocalPlayer.pause(this)\g<1>',
        'pause player on stop')
    # Silent capture was detected only through the listener. AudioManager knows if music plays.
    source = substitute_exactly_once(source,
        r'val pkg = info\.packageName \?: continue\s*'
        r'if \(info\.isPlaying && s\.engine\.silenceMs > 6000',
        '''val pkg = info.packageName ?: "com.google.android.apps.youtube.music"
                val playing = if (tracker.hasAccess) info.isPlaying
                    else (getSystemService(AUDIO_SERVICE) as AudioManager).isMusicActive
                if (playing && s.engine.silenceMs > 6000''',
        'silent capture check')
    return source


def patch_main_activity(source: str) -> str:
    # Do not send the user to a notification-access list where this app cannot appear.
    return substitute_exactly_once(source,
        r'!hasListener && prefs\.showNowPlaying -> Setup\.NOTIFICATION_ACCESS',
        'false -> Setup.NOTIFICATION_ACCESS', 'no notification access card')



def patch_permissions(source: str) -> str:
    # POST_NOTIFICATIONS is optional: foreground mediaProjection can start even if
    # notifications are denied. Keeping it in runtimePermissions blocked all connection.
    source = substitute_exactly_once(source,
        r'add\(Manifest\.permission\.POST_NOTIFICATIONS\)\s*',
        '', 'notification must not block playback')
    return substitute_exactly_once(source,
        r'if \(Build\.VERSION\.SDK_INT >= 37\) add\("android\.permission\.ACCESS_LOCAL_NETWORK"\)',
        '', 'legacy target must not request LAN permission')


def patch_instrumentation_gradle(source: str) -> str:
    source = substitute_exactly_once(source,
        r'(testImplementation\("junit:junit:4\.13\.2"\))',
        lambda m: m.group(1) + '\n    androidTestImplementation("androidx.test.ext:junit:1.2.1")'
                 + '\n    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")'
                 + '\n    androidTestImplementation("androidx.test:rules:1.6.1")',
        'Android instrumentation dependencies')
    source = substitute_exactly_once(source,
        r'(targetSdk\s*=\s*35)',
        lambda m: m.group(1) + '\n        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"',
        'Instrumentation runner')
    return source


def patch_prefs(source: str) -> str:
    # Local network permission is only required for targetSdk >= 37.
    return substitute_exactly_once(source,
        r'return exists && context\.checkSelfPermission\(LOCAL_NETWORK\) != android\.content\.pm\.PackageManager\.PERMISSION_GRANTED',
        'return context.applicationInfo.targetSdkVersion >= 37 && exists && ' +
        'context.checkSelfPermission(LOCAL_NETWORK) != android.content.pm.PackageManager.PERMISSION_GRANTED',
        'legacy target skips LAN permission prompt')

def patch_log_server(source: str) -> str:
    # Upstream debug HTTP server otherwise exposes diagnostic logs to the LAN
    # at http://phone-ip:8080. Keep the server restricted to this device.
    return substitute_exactly_once(source,
        r'ServerSocket\(PORT\)',
        'ServerSocket(PORT, 50, java.net.InetAddress.getLoopbackAddress())',
        'bind debug log server to loopback')

def patch_consent(source: str) -> str:
    # The upstream consent trampoline's result callback checks RECORD_AUDIO even
    # when only POST_NOTIFICATIONS is requested, incorrectly rejecting permission.
    # Remove optional notification request and rely on record-audio permission only.
    # Every exit without capture tells the launcher, which otherwise waits for a minute.
    for string in ('capture_permission_denied', 'permission_required'):
        source = substitute_exactly_once(source,
            r'(Toast\.makeText\(this, R\.string\.' + string + r'\b)',
            r'com.airplay.streamer.ConsentSignal.refused()\n            \g<1>', f'report {string}')
    return substitute_exactly_once(source,
        r'if \(Build\.VERSION\.SDK_INT >= 33\) add\(Manifest\.permission\.POST_NOTIFICATIONS\)\s*',
        '', 'optional notification permission from consent flow')



def patch_service_for_groups(source: str) -> str:
    """Volume keys, buffer length and notification taps in the streaming service."""
    # Volume-down cannot be noticed when the phone is already at 0 (see patch_volume_keys).
    source = substitute_exactly_once(source,
        r'VolumeKeyPolicy\.parkedIndex\(am\.getStreamMaxVolume\(AudioManager\.STREAM_MUSIC\)\), 0\)',
        'if (prefs.volumeKeysControlSpeakers) VolumeKeyPolicy.parkedIndex(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) else 0, 0)',
        'silent phone when volume keys are not used')
    source = substitute_exactly_once(source,
        r'latencyMs = prefs\.latencyMs\.coerceIn\(150, 4000\)',
        'latencyMs = com.airplay.streamer.SpeakerGroup.latencyMs(prefs.latencyMs.coerceIn(150, 4000), '
        'com.airplay.streamer.SpeakerGroup.expected)',
        'group buffer from the first packet')
    # Notification taps opened the upstream screen instead of the everyday one.
    source = substitute_exactly_once(source,
        r'Intent\(this, MainActivity::class\.java\)\.addFlags\(Intent\.FLAG_ACTIVITY_SINGLE_TOP\)',
        'Intent(this, com.airplay.streamer.HomePodMusicLauncherActivity::class.java)'
        '.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)',
        'streaming notification target')
    return substitute_exactly_once(source,
        r'(val open = PendingIntent\.getActivity\(this, 5, Intent\(this, )MainActivity(::class\.java\))',
        r'\g<1>com.airplay.streamer.HomePodMusicLauncherActivity\g<2>', 'alert target')


def patch_volume_keys(source: str) -> str:
    # Android 17 sends the volume keys to the phone's music stream while YouTube Music is in
    # front. The service parks that stream and treats a change as a key press. Parked at 0,
    # volume-down changes nothing, so it was never seen. Capture is taken before this volume.
    return substitute_exactly_once(source,
        r'fun parkedIndex\(maxIndex: Int\): Int = if \(maxIndex >= 50\) 1 else 0',
        '@Suppress("UNUSED_PARAMETER")\n    fun parkedIndex(maxIndex: Int): Int = 1', 'volume keys work both ways')


def patch_volume_keys_test(source: str) -> str:
    return substitute_exactly_once(source,
        r'assertEquals\(0, VolumeKeyPolicy\.parkedIndex\(15\)\)',
        'assertEquals(1, VolumeKeyPolicy.parkedIndex(15))', 'parked index expectation')


def patch_audio_sink(source: str) -> str:
    # The buffer grows when a second speaker joins; every sync packet reads the current value.
    return substitute_exactly_once(source,
        r'val latencyFrames: Long,', '@Volatile var latencyFrames: Long,', 'adjustable buffer')


def patch_stream_session(source: str) -> str:
    source = substitute_exactly_once(source,
        r'(        entry\.removed = false\n)(        entry\.job = scope\.launch \{ connectWithRetry\(entry, initial = true\) \})',
        r'''\g<1>        val groupFrames = com.airplay.streamer.SpeakerGroup.latencyMs(settings.latencyMs, entries.size).toLong() *
            engine.context.sampleRate / 1000
        if (groupFrames > engine.context.latencyFrames) {
            engine.context.latencyFrames = groupFrames
            LogServer.log("Group of ${entries.size}: buffer raised to ${groupFrames * 1000 / engine.context.sampleRate} ms")
        }
\g<2>''', 'longer buffer for a group')
    source = substitute_exactly_once(source,
        r'(@Volatile var volume: Float = 0\.5f)',
        r'\g<1>\n        val volumeSender = com.airplay.streamer.LatestOnly()', 'one volume request at a time')
    return substitute_exactly_once(source,
        r'scope\.launch \{ sink\.setVolume\(entry\.volume\) \}',
        'scope.launch { entry.volumeSender.run({ entry.volume }) { sink.setVolume(it) } }', 'send only the newest volume')


def patch_airplay2_sink(source: str) -> str:
    """Numbers for the diagnostics: is the speaker synced, are packets on time, is volume accepted."""
    source = substitute_exactly_once(source,
        r'(    private val packetsResent = AtomicLong\(\)\n)',
        r'''\g<1>    @Volatile private var sendLagMs = 0L
    @Volatile private var maxSendLagMs = 0L
    @Volatile private var volumeReply = "not sent"
''', 'diagnostic counters')
    source = substitute_exactly_once(source,
        r'(        firstPacket = false\n)',
        r'''\g<1>        if (context.timeline.isStarted) {
            sendLagMs = (context.timeline.frameAt(NtpClock.nowNanos()) - packet.frameIndex) * 1000 / context.sampleRate
            if (sendLagMs > maxSendLagMs) maxSendLagMs = sendLagMs
        }
''', 'measure send delay')
    source = substitute_exactly_once(source,
        r'\}\.onFailure \{ LogServer\.d\(TAG, "setVolume failed: \$\{it\.message\}"\) \}',
        '''}.onSuccess {
            volumeReply = it.statusCode.toString()
            if (it.statusCode != 200) LogServer.d(TAG, "$displayName: volume refused with ${it.statusCode}")
        }.onFailure {
            volumeReply = "failed"
            LogServer.d(TAG, "setVolume failed: ${it.message}")
        }''', 'record the reply to a volume request')
    return substitute_exactly_once(source,
        r'(\$\{packetsResent\.get\(\)\} resent)"',
        r'\g<1> · send delay $sendLagMs ms (max $maxSendLagMs) · clock requests ${timingServer.requests.get()} · volume reply $volumeReply"',
        'diagnostics in stats')


def patch_timing_server(source: str) -> str:
    source = substitute_exactly_once(source,
        r'(    private var socket: DatagramSocket\? = null\n)',
        r'''\g<1>
    /** 0 while streaming means that the speaker does not use our clock. */
    val requests = java.util.concurrent.atomic.AtomicLong()
''', 'timing request counter')
    return substitute_exactly_once(source,
        r'(if \(packet\.length < 32\) continue\n)',
        r'\g<1>                    requests.incrementAndGet()\n', 'count timing requests')


def patch_app_and_tile_strings(source: str) -> str:
    source = patch_strings(source)
    return substitute_exactly_once(source,
        r'<string name="tile_label">[^<]*</string>',
        '<string name="tile_label">HomePod Music</string>', 'tile_label')


def patch_tile(source: str) -> str:
    # Upstream already registers AirPlayTileService. Route a QS tap to the same
    # on-screen flow so Android's per-session MediaProjection consent is preserved.
    source = substitute_exactly_once(source,
        r'import com\.airplay\.streamer\.TileDeviceActivity',
        'import com.airplay.streamer.HomePodMusicLauncherActivity', 'QS tile import')
    source = substitute_exactly_once(source,
        r'val last = Prefs\(this\)\.lastSpeakers\s*'
        r'val devices = DiscoveryRepository\.getInstance\(this\)\.devices\.value\.filter \{ it\.identity in last \}\s*'
        r'if \(devices\.isNotEmpty\(\) && StreamController\.canConnectSilently\(this\)\) \{\s*'
        r'devices\.forEach \{ StreamController\.connect\(this, it\) \}\s*'
        r'\} else \{\s*openPicker\(\)\s*\}',
        'openPicker()', 'QS tile idle click', flags=re.S)
    source = substitute_exactly_once(source,
        r'Intent\(this, TileDeviceActivity::class\.java\)\.addFlags\(',
        'Intent(this, HomePodMusicLauncherActivity::class.java)'
        '.putExtra(HomePodMusicLauncherActivity.EXTRA_QUICK_CONNECT, true).addFlags(',
        'QS tile launches personal quick flow')
    return source


def prepare(src: Path = SOURCE_DIR, download: bool = True) -> Path:
    if download and not src.exists():
        print(f'Fetching immutable release tag {SOURCE_REF} from {SOURCE_URL}...')
        subprocess.run(['git', 'clone', '--depth', '1', '--branch', SOURCE_REF,
                        '--single-branch', SOURCE_URL, str(src)], check=True)
    if not src.is_dir():
        raise FileNotFoundError(f'Source checkout missing: {src}')
    # Tag names can be moved upstream. Assert the exact inspected source commit.
    if (src / '.git').exists():
        commit = subprocess.check_output(['git', '-C', str(src), 'rev-parse', 'HEAD'], text=True).strip()
        if commit != SOURCE_COMMIT:
            raise RuntimeError(f'Unexpected centuryplay commit {commit}; expected {SOURCE_COMMIT}')
    targets = {
        'app/build.gradle.kts': lambda text: patch_personal_build_type(patch_instrumentation_gradle(patch_gradle(text))),
        'app/src/main/AndroidManifest.xml': patch_manifest,
        'app/src/main/java/com/airplay/streamer/service/AudioCaptureService.kt': lambda text: patch_service_for_groups(patch_without_notification_access(patch_capture(text))),
        'app/src/main/java/com/airplay/streamer/service/AirPlayTileService.kt': patch_tile,
        'app/src/main/res/values/strings.xml': patch_app_and_tile_strings,
        'app/src/main/java/com/airplay/streamer/service/StreamController.kt': patch_permissions,
        'app/src/main/java/com/airplay/streamer/util/Prefs.kt': patch_prefs,
        'app/src/main/java/com/airplay/streamer/util/LogServer.kt': patch_log_server,
        'app/src/main/java/com/airplay/streamer/router/MediaProjectionConsentActivity.kt': patch_consent,
        'app/src/main/java/com/airplay/streamer/MainActivity.kt': patch_main_activity,
        'app/src/main/java/com/airplay/streamer/service/VolumeKeyPolicy.kt': patch_volume_keys,
        'app/src/test/java/com/airplay/streamer/service/VolumeKeyPolicyTest.kt': patch_volume_keys_test,
        'app/src/main/java/com/airplay/streamer/engine/AudioSink.kt': patch_audio_sink,
        'app/src/main/java/com/airplay/streamer/engine/StreamSession.kt': patch_stream_session,
        'app/src/main/java/com/airplay/streamer/airplay2/AirPlay2Sink.kt': patch_airplay2_sink,
        'app/src/main/java/com/airplay/streamer/airplay2/NtpTimingServer.kt': patch_timing_server,
    }
    output_files = {}
    for relative_path, patch in targets.items():
        file = src / relative_path
        if not file.is_file():
            raise FileNotFoundError(f'Missing upstream file {file}')
        # Generate all modified files before writing any, to avoid partial patching.
        output_files[file] = patch(file.read_text(encoding='utf-8'))
    if not (src / 'LICENSE').is_file():
        raise RuntimeError('Missing AGPL license: refusing to prepare checkout')
    launcher = src / 'app/src/main/java/com/airplay/streamer/HomePodMusicLauncherActivity.kt'
    icon = src / 'app/src/main/res/drawable/ic_homepod_music.xml'
    policy = src / 'app/src/main/java/com/airplay/streamer/QuickConnectPolicy.kt'
    session = src / 'app/src/main/java/com/airplay/streamer/PersonalSession.kt'
    testpath = src / 'app/src/test/java/com/airplay/streamer'
    androidtest = src / 'app/src/androidTest/java/com/airplay/streamer'
    if launcher.exists() or icon.exists() or policy.exists() or session.exists() or (testpath / 'PolicyJUnitTest.kt').exists() or (androidtest / 'LauncherSmokeTest.kt').exists():
        raise RuntimeError('Checkout is already modified; provide a clean v2.1.2 checkout')
    for file, content in output_files.items():
        file.write_text(content, encoding='utf-8')
    launcher.parent.mkdir(parents=True, exist_ok=True)
    icon.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(ROOT / 'overlay/HomePodMusicLauncherActivity.kt', launcher)
    shutil.copyfile(ROOT / 'overlay/ic_homepod_music.xml', icon)
    shutil.copyfile(ROOT / 'overlay/QuickConnectPolicy.kt', policy)
    shutil.copyfile(ROOT / 'overlay/PersonalSession.kt', session)
    shutil.copyfile(ROOT / 'overlay/SpeakerGroup.kt', session.with_name('SpeakerGroup.kt'))
    for name in ('ic_homepod_settings.xml', 'ic_homepod_back.xml'):
        shutil.copyfile(ROOT / 'overlay' / name, icon.with_name(name))
    testpath.mkdir(parents=True, exist_ok=True)
    androidtest.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(ROOT / 'overlay/PolicyJUnitTest.kt', testpath / 'PolicyJUnitTest.kt')
    shutil.copyfile(ROOT / 'tests/PolicyChecks.kt', testpath / 'PolicyChecks.kt')
    shutil.copyfile(ROOT / 'overlay/androidTest/LauncherSmokeTest.kt', androidtest / 'LauncherSmokeTest.kt')
    print(f'Source prepared in {src}. Compile and hardware-test before installing.')
    return src


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--no-clone', action='store_true', help='Use existing clean _centuryplay checkout')
    arguments = parser.parse_args()
    prepare(download=not arguments.no_clone)
