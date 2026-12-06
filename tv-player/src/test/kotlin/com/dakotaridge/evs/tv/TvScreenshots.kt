package com.dakotaridge.evs.tv

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What a box shows, at a 1080p TV's size (960x540 dp at xhdpi), saved to docs/screenshots.
 * A plain Application: the player's own would start looking for the hub.
 * Run: ./gradlew :tv-player:testDebugUnitTest
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
@OptIn(ExperimentalRoborazziApi::class)
class TvScreenshots {
    @get:Rule val compose = createComposeRule()

    @Test fun welcome() {
        // A logo-shaped standby image (a full-screen slide is left out of the welcome).
        val logo = android.graphics.Bitmap.createBitmap(900, 360, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b)
            val line = android.graphics.Paint().apply { color = 0xFFFFFFFF.toInt(); strokeWidth = 14f; style = android.graphics.Paint.Style.STROKE; isAntiAlias = true }
            c.drawLine(40f, 200f, 170f, 70f, line); c.drawLine(170f, 70f, 300f, 200f, line); c.drawRect(75f, 200f, 265f, 320f, line)
            val type = android.graphics.Paint().apply { color = 0xFFFFFFFF.toInt(); textSize = 120f; isAntiAlias = true; isFakeBoldText = true }
            c.drawText("ACME", 360f, 250f, type)
        }.asImageBitmap()
        compose.setContent {
            WelcomeCard("Welcome, the Johnson family", "Design review · Lakeview residence", Color(0xFF0B1120), Color(0xFF2563EB), logo)
        }
        compose.waitForIdle()
        captureScreenRoboImage("${System.getProperty("evs.screenshotDir")}/tv-welcome.png")
    }

    @Test fun longWelcomeWraps() {
        compose.setContent {
            WelcomeCard("Welcome to the studio, Alexandra and Christopher Montgomery-Whitfield", null, Color(0xFF0B1120), Color(0xFF2563EB), null)
        }
        compose.waitForIdle()
        captureScreenRoboImage("${System.getProperty("evs.screenshotDir")}/tv-welcome-long.png")
    }
}
