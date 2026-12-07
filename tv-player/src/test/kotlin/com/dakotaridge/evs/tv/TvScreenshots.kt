package com.dakotaridge.evs.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

    /** A logo-shaped standby image. */
    private val logo get() = android.graphics.Bitmap.createBitmap(900, 360, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b)
            val line = android.graphics.Paint().apply { color = 0xFFFFFFFF.toInt(); strokeWidth = 14f; style = android.graphics.Paint.Style.STROKE; isAntiAlias = true }
            c.drawLine(40f, 200f, 170f, 70f, line); c.drawLine(170f, 70f, 300f, 200f, line); c.drawRect(75f, 200f, 265f, 320f, line)
            val type = android.graphics.Paint().apply { color = 0xFFFFFFFF.toInt(); textSize = 120f; isAntiAlias = true; isFakeBoldText = true }
            c.drawText("ACME", 360f, 250f, type)
        }.asImageBitmap()

    @Test fun welcome() {
        // A logo-shaped image (a full-screen slide is left out of the welcome).
        val logo = logo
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

    /** The standby screen's guest strip, with the screen's name at the top right. */
    @Test fun standbyGuestFooter() {
        val logo = logo
        compose.setContent {
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier.fillMaxSize().background(Color(0xFF0F172A)),
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) {
                androidx.compose.foundation.Image(logo, null, androidx.compose.ui.Modifier.width(420.dp))
                GuestFooter("connect.example.com", "Perimeter", "4821",
                    androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = 20.dp))
                androidx.compose.material3.Text("Perimeter 1", color = Color(0xCCFFFFFF), fontSize = 16.sp,
                    modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.TopEnd).padding(16.dp)
                        .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
            }
        }
        compose.waitForIdle()
        captureScreenRoboImage("${System.getProperty("evs.screenshotDir")}/tv-standby-guests.png")
    }
}
