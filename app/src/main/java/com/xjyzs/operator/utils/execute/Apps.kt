package com.xjyzs.operator.utils.execute

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.core.net.toUri
import com.xjyzs.operator.R
import com.xjyzs.operator.utils.ensurePackageMonitorRegistered
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

fun getDefaultLauncherPackage(context: Context): String? {
    val intent = Intent(Intent.ACTION_MAIN).apply {
        addCategory(Intent.CATEGORY_HOME)
    }

    val resolveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.resolveActivity(
            intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
        )
    } else {
        context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
    }

    return resolveInfo?.activityInfo?.packageName
}

private val APP_PACKAGES = ConcurrentHashMap<String, String>()
private val PACKAGES_APP = ConcurrentHashMap<String, String>()
private val PRIORITY_MAP = ConcurrentHashMap<String, String>()
private val appsInitMutex = Mutex()

@Volatile
private var appsInitialized = false

@Volatile
private var initializedLocaleTag: String? = null

private data class ResolvedAppEntry(
    val packageName: String, val systemLabel: String, val englishLabel: String?
)

private val APP_PACKAGES_SPECIAL = linkedMapOf(
    "Settings" to "com.android.settings",
    "Android System Settings" to "com.android.settings",
    "系统设置" to "com.android.settings",
    "AudioRecorder" to "com.android.soundrecorder",
    "Google Chrome" to "com.android.chrome",
    "Gmail" to "com.google.android.gm",
    "Google Mail" to "com.google.android.gm",
    "Google Files" to "com.google.android.apps.nbu.files",
    "Files by Google" to "com.google.android.apps.nbu.files",
    "Google Calendar" to "com.google.android.calendar",
    "Google Chat" to "com.google.android.apps.dynamite",
    "Google Clock" to "com.google.android.deskclock",
    "Google Contacts" to "com.google.android.contacts",
    "Google Docs" to "com.google.android.apps.docs.editors.docs",
    "Google Drive" to "com.google.android.apps.docs",
    "Google Fit" to "com.google.android.apps.fitness",
    "Google Keep" to "com.google.android.keep",
    "Google Maps" to "com.google.android.apps.maps",
    "Google Play Books" to "com.google.android.apps.books",
    "Google Play Store" to "com.android.vending",
    "Google Slides" to "com.google.android.apps.docs.editors.slides",
    "Google Tasks" to "com.google.android.apps.tasks",
    "Twitter" to "com.twitter.android",
)

fun getDefaultBrowserPackage(context: Context): String? {
    val intent = Intent(Intent.ACTION_VIEW, "https://example.com".toUri())
    val packageManager = context.packageManager

    val resolveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.resolveActivity(
            intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
        )
    } else {
        packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
    }
    return resolveInfo?.activityInfo?.packageName?.takeIf { it != "android" }
}

fun getPackageName(appName: String): String? {
    return APP_PACKAGES[normalizeKey(appName)]
}

fun getAppName(packageName: String): String {
    return PRIORITY_MAP[packageName] ?: PACKAGES_APP[packageName] ?: packageName
}

fun updatePriorityMapping(packageName: String, appName: String) {
    val normalizedName = normalizeKey(appName)
    PRIORITY_MAP.entries.removeAll { (pkg, name) ->
        pkg != packageName && normalizeKey(name) == normalizedName
    }
    PRIORITY_MAP[packageName] = appName
    registerAppPackage(appName, packageName)
}

fun pkgExist(packageName: String): Boolean {
    return PACKAGES_APP.containsKey(packageName)
}

fun invalidateAppsCache() {
    appsInitialized = false
}

suspend fun ensureAppsInit(context: Context) {
    val localeTag = currentLocaleTag(context)
    if (appsInitialized && initializedLocaleTag == localeTag) return
    appsInitMutex.withLock {
        val lockedLocaleTag = currentLocaleTag(context)
        if (!appsInitialized || initializedLocaleTag != lockedLocaleTag) {
            init(context)
            initializedLocaleTag = lockedLocaleTag
            appsInitialized = true
        }
    }
}

suspend fun init(context: Context) {
    withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        ensurePackageMonitorRegistered(appContext)
        val pm = appContext.packageManager
        val isEnglish = isEnglishLocale(appContext)
        val enConfig = if (!isEnglish) {
            Configuration(appContext.resources.configuration).apply {
                setLocale(Locale.US)
            }
        } else null

        val newAppPackages = LinkedHashMap<String, String>(256)
        val newPackagesApp = LinkedHashMap<String, String>(256)

        fun registerInto(map: MutableMap<String, String>, appName: String, packageName: String) {
            val key = normalizeKey(appName)
            if (key.isNotEmpty()) {
                map[key] = packageName
            }
        }

        APP_PACKAGES_SPECIAL.forEach { (appName, packageName) ->
            newPackagesApp.putIfAbsent(packageName, appName)
            registerInto(newAppPackages, appName, packageName)
        }

        val installedApps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            pm.getInstalledApplications(0)
        }

        val resolvedEntries: List<ResolvedAppEntry> = if (installedApps.size < 5) {
            val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val launcherApps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            }

            if (launcherApps.isEmpty()) {
                emptyList()
            } else {
                val chunkSize = ((launcherApps.size + 3) / 4).coerceAtLeast(16)
                coroutineScope {
                    launcherApps.chunked(chunkSize).map { chunk ->
                        async(Dispatchers.IO) {
                            chunk.mapNotNull { resolveInfo ->
                                val activityInfo =
                                    resolveInfo.activityInfo ?: return@mapNotNull null
                                val packageName = activityInfo.packageName
                                val systemLabel = resolveInfo.loadLabel(pm).toString()
                                val englishLabel = if (enConfig != null) {
                                    val labelRes = when {
                                        resolveInfo.nonLocalizedLabel != null -> 0
                                        resolveInfo.labelRes != 0 -> resolveInfo.labelRes
                                        activityInfo.nonLocalizedLabel != null -> 0
                                        activityInfo.labelRes != 0 -> activityInfo.labelRes
                                        activityInfo.applicationInfo.nonLocalizedLabel != null -> 0
                                        else -> activityInfo.applicationInfo.labelRes
                                    }
                                    getEnglishLabel(
                                        appContext,
                                        pm,
                                        activityInfo.applicationInfo,
                                        labelRes,
                                        enConfig
                                    )
                                } else null
                                ResolvedAppEntry(packageName, systemLabel, englishLabel)
                            }
                        }
                    }.awaitAll().flatten()
                }
            }
        } else {
            val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val launcherPackages = runCatching {
                val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0L))
                } else {
                    pm.queryIntentActivities(launcherIntent, 0)
                }
                infos.mapNotNullTo(HashSet(infos.size)) { it.activityInfo?.packageName }
            }.getOrDefault(emptySet())

            val chunkSize = ((installedApps.size + 3) / 4).coerceAtLeast(32)
            coroutineScope {
                installedApps.chunked(chunkSize).map { chunk ->
                    async(Dispatchers.IO) {
                        chunk.map { appInfo ->
                            val packageName = appInfo.packageName
                            val systemLabel = appInfo.loadLabel(pm).toString()
                            val needEnglish =
                                enConfig != null && appInfo.nonLocalizedLabel == null && appInfo.labelRes != 0 && (packageName in launcherPackages || (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) == 0)
                            val englishLabel = if (needEnglish) {
                                getEnglishLabel(appContext, pm, appInfo, appInfo.labelRes, enConfig)
                            } else null
                            ResolvedAppEntry(packageName, systemLabel, englishLabel)
                        }
                    }
                }.awaitAll().flatten()
            }
        }

        for (entry in resolvedEntries) {
            if (entry.systemLabel.isNotBlank()) {
                newPackagesApp[entry.packageName] = entry.systemLabel
                registerInto(newAppPackages, entry.systemLabel, entry.packageName)
            }
            entry.englishLabel?.let {
                registerInto(newAppPackages, it, entry.packageName)
            }
        }

        PRIORITY_MAP.forEach { (packageName, appName) ->
            registerInto(newAppPackages, appName, packageName)
        }

        APP_PACKAGES.keys.retainAll(newAppPackages.keys)
        APP_PACKAGES.putAll(newAppPackages)
        PACKAGES_APP.keys.retainAll(newPackagesApp.keys)
        PACKAGES_APP.putAll(newPackagesApp)

        val browserPkg = getDefaultBrowserPackage(appContext) ?: "com.android.browser"
        updatePriorityMapping(browserPkg, appContext.getString(R.string.system_browser))
        updatePriorityMapping(browserPkg, appContext.getString(R.string.browser))
        updatePriorityMapping(browserPkg, "Browser")
        updatePriorityMapping(browserPkg, "System Browser")
        initializedLocaleTag = currentLocaleTag(appContext)
        appsInitialized = true
    }
}

private fun registerAppPackage(appName: String, packageName: String) {
    val key = normalizeKey(appName)
    if (key.isNotEmpty()) {
        APP_PACKAGES[key] = packageName
    }
}

private fun normalizeKey(appName: String): String {
    return appName.trim().lowercase(Locale.US).replace(Regex("[\\s-]+"), "")
}

private fun currentLocaleTag(context: Context): String {
    val locale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        val locales = context.resources.configuration.locales
        if (!locales.isEmpty) locales[0] else Locale.getDefault()
    } else {
        context.resources.configuration.locale
    }
    return locale.toLanguageTag()
}

private fun isEnglishLocale(context: Context): Boolean {
    val locale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        val locales = context.resources.configuration.locales
        if (!locales.isEmpty) locales[0] else Locale.getDefault()
    } else {
        context.resources.configuration.locale
    }
    return locale.language == Locale.ENGLISH.language
}

private fun getEnglishLabel(
    context: Context,
    pm: PackageManager,
    appInfo: ApplicationInfo,
    labelRes: Int,
    enConfig: Configuration
): String? {
    if (labelRes == 0) return null
    return try {
        val enResources = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            pm.getResourcesForApplication(appInfo, enConfig)
        } else {
            context.createPackageContext(appInfo.packageName, 0)
                .createConfigurationContext(enConfig).resources
        }
        enResources.getString(labelRes).takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }
}