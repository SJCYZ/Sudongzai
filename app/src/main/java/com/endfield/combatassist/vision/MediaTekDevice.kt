package com.endfield.combatassist.vision

import android.os.Build

internal object MediaTekDevice {
    private val boardId = Regex("""\bmt\d{4}[a-z0-9_]*\b""")

    fun isCandidate(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val soc = "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL} ${Build.HARDWARE} ${Build.BOARD}".lowercase()
        return "mediatek" in soc || "dimensity" in soc || boardId.containsMatchIn(soc)
    }
}
