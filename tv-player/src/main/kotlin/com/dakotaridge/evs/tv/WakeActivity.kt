package com.dakotaridge.evs.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Exists to turn the screen on: an activity marked turnScreenOn wakes the device as it
 * starts, which is the supported way on Android 14+. It hands over to the player and ends.
 */
class WakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        finish()
    }
}
