package com.xjyzs.operator.utils

import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.content.edit
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.execute.ShellExecutor

fun clickVibrate(vibrator: Vibrator) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val attributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
        vibrator.vibrate(
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK), attributes
        )
    }
}

suspend fun restoreImeOnLaunch(){
    if (!SharedState._usesVirtualDisplay.value) {
        val instance = ShellExecutor.getInstance()
        val currentIme =
            instance.execute("settings get secure default_input_method").stdout.trim()
        if (".AdbIME" in currentIme) {
            SharedState.ime = SharedState.apiPref.getString("ime", "") ?: ""
            if (SharedState.ime.isNotEmpty())instance.execute("ime set ${SharedState.ime}")
        } else {
            SharedState.ime = currentIme
            SharedState.apiPref.edit {
                putString("ime", SharedState.ime)
            }
        }
    }
}