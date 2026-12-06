package com.dakotaridge.evs.tv

import android.graphics.Bitmap
import android.webkit.WebChromeClient

/**
 * A WebChromeClient whose placeholder for a video that hasn't started yet is blank, not
 * Android's grey play icon: the screen stays black until the first frame.
 */
open class QuietChromeClient : WebChromeClient() {
    override fun getDefaultVideoPoster(): Bitmap =
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) // transparent
}
