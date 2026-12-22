package com.airplay.streamer

import android.Manifest
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.airplay.streamer.discovery.AirPlayDevice
import com.airplay.streamer.engine.SessionState
import com.airplay.streamer.engine.SpeakerState
import com.airplay.streamer.engine.SpeakerStatus
import com.airplay.streamer.engine.Transport
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.hamcrest.Matchers.not
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator smoke tests: no physical HomePod or actual YouTube Music is assumed. */
@RunWith(AndroidJUnit4::class)
class LauncherSmokeTest {
    private val grant = GrantPermissionRule.grant(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.NEARBY_WIFI_DEVICES
    )
    private val activity = ActivityScenarioRule(HomePodMusicLauncherActivity::class.java)
    @get:Rule val chain: TestRule = RuleChain.outerRule(grant).around(activity)

    // On an emulator the debug build always lists one made-up speaker, "Emulator Test".
    @Test fun foundSpeakerIsOffered() {
        onView(withText("HomePod Music")).check(matches(isDisplayed()))
        onView(withText("Де грати?")).check(matches(isDisplayed()))
    }

    @Test fun nothingToPlayOrStopWithoutSpeaker() {
        onView(withText("Познач колонку")).check(matches(isDisplayed())).check(matches(not(isEnabled())))
        onView(withText("Зупинити")).check(matches(not(isDisplayed())))
        onView(withText("Гучність разом")).check(matches(not(isDisplayed())))
    }

    @Test fun settingsOpenAndBackReturns() {
        onView(withContentDescription("Налаштування")).perform(click())
        onView(withText("Кнопки гучності керують колонками")).check(matches(isDisplayed()))
        onView(withText("Код або пароль колонки")).perform(scrollTo()).check(matches(isDisplayed()))
        pressBack()
        onView(withText("Де грати?")).check(matches(isDisplayed()))
    }

    @Test fun diagnosticCopyDoesNotCrash() {
        onView(withContentDescription("Налаштування")).perform(click())
        onView(withText("Скопіювати діагностику")).perform(scrollTo(), click())
        onView(withText("Скопіювати діагностику")).check(matches(isDisplayed()))
    }

    @Test fun searchAgainReturnsToTheMainPage() {
        onView(withContentDescription("Налаштування")).perform(click())
        onView(withText("Знайти колонки знову")).perform(scrollTo(), click())
        onView(withText("Де грати?")).check(matches(isDisplayed()))
    }

    // ------------------------------------------------------------------ screens with speakers

    private val rooms = listOf("Kitchen", "Bedroom", "Living Room").mapIndexed { i, name ->
        AirPlayDevice(name = name, host = "10.0.0.$i", port = 7000, deviceId = "id$i", identity = "id$i")
    }

    private fun playing(i: Int, volume: Float) =
        SpeakerState("id$i", rooms[i].displayName, SpeakerStatus.PLAYING, volume, Transport.AIRPLAY2)

    /** Puts a made-up state on the screen: there is no HomePod on the emulator. */
    private fun show(state: SessionState, selected: Set<String>, failures: Map<String, String> = emptyMap()) {
        activity.scenario.onActivity { screen ->
            fun field(name: String) = HomePodMusicLauncherActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
            field("discovered").set(screen, rooms)
            field("session").set(screen, state)
            field("selected").set(screen, selected)
            @Suppress("UNCHECKED_CAST")
            (field("failures").get(screen) as MutableMap<String, String>).putAll(failures)
            HomePodMusicLauncherActivity::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(screen)
        }
    }

    private fun screenshot(name: String) {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("screencap -p /sdcard/homepod-$name.png")
        // Reading to the end waits for the command.
        android.os.ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    @Test fun severalSpeakersCanBeChosen() {
        show(SessionState(), setOf("id0", "id1"))
        onView(withText("Де грати?")).check(matches(isDisplayed()))
        onView(withText("Грати на 2 колонках")).check(matches(isDisplayed())).check(matches(isEnabled()))
        screenshot("idle")
    }

    @Test fun playingGroupHasVolumeForEachAndForAll() {
        show(SessionState(capturing = true, speakers = listOf(playing(0, .55f), playing(1, .35f))), setOf("id0", "id1"))
        onView(withText("Грає на 2 колонках")).check(matches(isDisplayed()))
        onView(withText("Гучність разом")).check(matches(isDisplayed()))
        onView(withContentDescription("Гучність Kitchen")).check(matches(isDisplayed()))
        onView(withContentDescription("Гучність Bedroom")).check(matches(isDisplayed()))
        onView(withText("Зупинити")).check(matches(isDisplayed()))
        screenshot("playing")
    }

    @Test fun failedSpeakerExplainsItselfWhileTheOtherPlays() {
        show(
            SessionState(capturing = true, speakers = listOf(playing(1, .35f))), setOf("id0", "id1"),
            mapOf("id0" to QuickConnectPolicy.explainFailure("HTTP 403"))
        )
        onView(withText("Грає: Bedroom")).check(matches(isDisplayed()))
        onView(withContentDescription("Підключити Kitchen ще раз")).check(matches(isDisplayed()))
        screenshot("problem")
    }

    @Test fun settingsListChosenSpeakers() {
        show(SessionState(), setOf("id0", "id1"))
        onView(withContentDescription("Налаштування")).perform(click())
        onView(withContentDescription("Kitchen: пізніше")).perform(scrollTo(), click())
        onView(withText("10 мс")).check(matches(isDisplayed()))
        screenshot("settings")
        onView(withContentDescription("Kitchen: раніше")).perform(click())
    }
}
