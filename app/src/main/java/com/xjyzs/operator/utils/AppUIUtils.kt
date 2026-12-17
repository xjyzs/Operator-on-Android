package com.xjyzs.operator.utils

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ResolveInfo
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import com.xjyzs.operator.utils.execute.ensureAppsInit
import com.xjyzs.operator.utils.execute.invalidateAppsCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class AppInfo(
    val name: String, val packageName: String, val resolveInfo: ResolveInfo? = null
)

private val appsLoadMutex = Mutex()
private val appPreloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val packageMonitorRegistered = AtomicBoolean(false)

@Volatile
private var cachedApps: List<AppInfo>? = null

@Volatile
private var cachedLocaleTag: String? = null

private val iconCache = LruCache<String, ImageBitmap>(160)

private fun currentAppUiLocaleTag(context: Context): String =
    context.currentPrimaryLocale().toLanguageTag()

fun ensurePackageMonitorRegistered(context: Context) {
    if (!packageMonitorRegistered.compareAndSet(false, true)) return
    val appContext = context.applicationContext
    val filter = IntentFilter().apply {
        addAction(Intent.ACTION_PACKAGE_ADDED)
        addAction(Intent.ACTION_PACKAGE_REMOVED)
        addAction(Intent.ACTION_PACKAGE_CHANGED)
        addDataScheme("package")
    }
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val pkg = intent?.data?.schemeSpecificPart
            invalidateAppsCache()
            invalidateInstalledAppsCache(pkg)
        }
    }
    runCatching {
        ContextCompat.registerReceiver(
            appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED
        )
    }.onFailure {
        packageMonitorRegistered.set(false)
    }
}

fun invalidateInstalledAppsCache(packageName: String? = null) {
    cachedApps = null
    synchronized(iconCache) {
        if (packageName != null) {
            iconCache.remove(packageName)
        } else {
            iconCache.evictAll()
        }
    }
}

fun getCachedInstalledApps(context: Context? = null): List<AppInfo>? {
    val apps = cachedApps ?: return null
    if (context != null && cachedLocaleTag != currentAppUiLocaleTag(context)) {
        return null
    }
    return apps
}

@Composable
fun rememberInstalledAppsForDialog(show: Boolean): Pair<List<AppInfo>, Boolean> {
    val context = LocalContext.current
    var installedApps by remember { mutableStateOf(getCachedInstalledApps(context).orEmpty()) }
    var isLoadingApps by remember { mutableStateOf(false) }
    LaunchedEffect(show) {
        if (show) {
            val cached = getCachedInstalledApps(context)
            if (cached != null) {
                installedApps = cached
            } else {
                isLoadingApps = installedApps.isEmpty()
                installedApps = getInstalledApps(context)
                isLoadingApps = false
            }
        }
    }
    return installedApps to isLoadingApps
}

fun getCachedAppIcon(packageName: String): ImageBitmap? = synchronized(iconCache) {
    iconCache.get(packageName)
}

suspend fun loadAppIcon(context: Context, app: AppInfo, targetSizePx: Int): ImageBitmap? {
    getCachedAppIcon(app.packageName)?.let { return it }
    return withContext(Dispatchers.IO) {
        getCachedAppIcon(app.packageName)?.let { return@withContext it }
        runCatching {
            val pm = context.applicationContext.packageManager
            val drawable = app.resolveInfo?.loadIcon(pm) ?: pm.getApplicationIcon(app.packageName)
            val bitmap = drawable.toScaledImageBitmap(targetSizePx.coerceAtLeast(96))
            synchronized(iconCache) {
                iconCache.put(app.packageName, bitmap)
            }
            bitmap
        }.getOrNull()
    }
}

private fun Drawable.toScaledImageBitmap(targetSizePx: Int): ImageBitmap {
    if (this is BitmapDrawable && this.bitmap != null) {
        val bmp = this.bitmap
        if (bmp.width <= targetSizePx * 2 && bmp.height <= targetSizePx * 2) {
            return bmp.asImageBitmap()
        }
    }
    val w = intrinsicWidth.takeIf { it > 0 } ?: targetSizePx
    val h = intrinsicHeight.takeIf { it > 0 } ?: targetSizePx
    val scale = minOf(1f, targetSizePx.toFloat() / maxOf(w, h))
    val outW = (w * scale).toInt().coerceAtLeast(1)
    val outH = (h * scale).toInt().coerceAtLeast(1)
    val bitmap = createBitmap(outW, outH)
    val canvas = Canvas(bitmap)
    setBounds(0, 0, outW, outH)
    draw(canvas)
    return bitmap.asImageBitmap()
}

suspend fun getInstalledApps(context: Context): List<AppInfo> {
    val appContext = context.applicationContext
    val localeTag = currentAppUiLocaleTag(appContext)
    cachedApps?.takeIf { cachedLocaleTag == localeTag }?.let { return it }
    return appsLoadMutex.withLock {
        val lockedLocaleTag = currentAppUiLocaleTag(appContext)
        cachedApps?.takeIf { cachedLocaleTag == lockedLocaleTag }?.let { return@withLock it }
        val loaded = withContext(Dispatchers.IO) {
            ensurePackageMonitorRegistered(appContext)
            val pm = appContext.packageManager
            val intent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolveInfos = pm.queryIntentActivitiesCompat(intent)
            val uniqueInfos = resolveInfos.distinctBy { it.activityInfo.packageName }
            val result = if (uniqueInfos.size >= 32) {
                val chunkSize = (uniqueInfos.size + 3) / 4
                coroutineScope {
                    uniqueInfos.chunked(chunkSize).map { chunk ->
                        async(Dispatchers.IO) {
                            chunk.map { resolveInfo ->
                                AppInfo(
                                    name = resolveInfo.loadLabel(pm).toString(),
                                    packageName = resolveInfo.activityInfo.packageName,
                                    resolveInfo = resolveInfo
                                )
                            }
                        }
                    }.awaitAll().flatten()
                }
            } else {
                uniqueInfos.map { resolveInfo ->
                    AppInfo(
                        name = resolveInfo.loadLabel(pm).toString(),
                        packageName = resolveInfo.activityInfo.packageName,
                        resolveInfo = resolveInfo
                    )
                }
            }
            result.sortedBy { it.name.lowercase(Locale.getDefault()) }
        }
        cachedLocaleTag = lockedLocaleTag
        cachedApps = loaded
        loaded
    }
}

fun preloadAppsInBackground(context: Context, includeAiApps: Boolean = true) {
    val appContext = context.applicationContext
    appPreloadScope.launch {
        if (includeAiApps) {
            runCatching { ensureAppsInit(appContext) }
        }
        runCatching { getInstalledApps(appContext) }
    }
}
