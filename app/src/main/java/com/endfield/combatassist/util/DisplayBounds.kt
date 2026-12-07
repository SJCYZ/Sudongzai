package com.endfield.combatassist.util

import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager

@Suppress("DEPRECATION")
internal fun WindowManager.fullDisplayBounds(): Rect {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return maximumWindowMetrics.bounds
    val size = Point()
    defaultDisplay.getRealSize(size)
    return Rect(0, 0, size.x, size.y)
}
