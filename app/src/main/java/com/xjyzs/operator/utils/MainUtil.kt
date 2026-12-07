package com.xjyzs.operator.utils

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.edit
import androidx.core.net.toUri
import com.xjyzs.operator.utils.data.SharedState
import com.xjyzs.operator.utils.execute.ShellExecutor
import com.xjyzs.operator.utils.execute.ShellType
import kotlinx.coroutines.delay
import rikka.shizuku.Shizuku
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

@Suppress("DEPRECATION")
fun getVibrator(context: Context): Vibrator {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator ?: (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
    } else {
        context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }
}

fun clickVibrate(vibrator: Vibrator) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val attributes = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)
        vibrator.vibrate(
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK), attributes
        )
    }
}

fun Context.currentPrimaryLocale(): Locale {
    val locales = resources.configuration.locales
    return if (!locales.isEmpty) locales[0] else Locale.getDefault()
}

fun PackageManager.resolveActivityCompat(intent: Intent, flags: Int = 0): ResolveInfo? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        resolveActivity(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
    } else {
        @Suppress("DEPRECATION")
        resolveActivity(intent, flags)
    }

fun PackageManager.queryIntentActivitiesCompat(intent: Intent, flags: Int = 0): List<ResolveInfo> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags.toLong()))
    } else {
        @Suppress("DEPRECATION")
        queryIntentActivities(intent, flags)
    }

fun PackageManager.getInstalledApplicationsCompat(flags: Int = 0): List<ApplicationInfo> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getInstalledApplications(PackageManager.ApplicationInfoFlags.of(flags.toLong()))
    } else {
        @Suppress("DEPRECATION")
        getInstalledApplications(flags)
    }

fun PackageManager.getApplicationInfoCompat(packageName: String, flags: Int = 0): ApplicationInfo =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(flags.toLong()))
    } else {
        @Suppress("DEPRECATION")
        getApplicationInfo(packageName, flags)
    }

fun PackageManager.getPackageUidCompat(packageName: String, flags: Int = 0): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getPackageUid(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else {
        @Suppress("DEPRECATION")
        getPackageUid(packageName, flags)
    }

suspend fun verifyShellAccess(executor: ShellExecutor, useShizuku: Boolean): Boolean {
    val targetType = if (useShizuku) ShellType.SHIZUKU else ShellType.ROOT
    executor.close()
    executor.setShellType(targetType)
    return try {
        if (targetType == ShellType.SHIZUKU) {
            var retries = 0
            while (!Shizuku.pingBinder() && retries < 10) {
                delay(200.milliseconds)
                retries++
            }
        }
        val result = executor.execute("id")
        result.isSuccess && (
            result.stdout.contains("uid=0") ||
                result.stdout.contains("uid=2000") ||
                result.stdout.contains("shell") ||
                result.stdout.contains("root")
            )
    } catch (_: Exception) {
        false
    }
}

fun openAdbKeyboardDownload(context: Context) {
    try {
        val intent = Intent(
            Intent.ACTION_VIEW,
            "https://github.com/senzhk/ADBKeyBoard/releases/tag/v2.5-dev".toUri()
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        context.startActivity(intent)
        context.sendBroadcast(Intent("ACTION_KILL_SELF"))
    } catch (_: Exception) {
    }
}

suspend fun restoreImeOnLaunch() {
    if (!SharedState._usesVirtualDisplay.value) {
        val instance = ShellExecutor.getInstance()
        val currentIme =
            instance.execute("settings get secure default_input_method").stdout.trim()
        if (".AdbIME" in currentIme) {
            SharedState.ime = SharedState.apiPref.getString("ime", "") ?: ""
            if (SharedState.ime.isNotEmpty()) instance.execute("ime set ${SharedState.ime}")
        } else {
            SharedState.ime = currentIme
            SharedState.apiPref.edit {
                putString("ime", SharedState.ime)
            }
        }
    }
}