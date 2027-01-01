package com.myapps.adblocker.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val icon: Drawable?
)

class InstalledAppsRepository(context: Context) {

    private val appContext = context.applicationContext
    private val pm: PackageManager = appContext.packageManager
    private val labelCache = mutableMapOf<String, String>()

    suspend fun loadApps(): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val ownPkg = appContext.packageName
        val apps = runCatching {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
        }.getOrDefault(emptyList())

        apps
            .asSequence()
            .filter { it.packageName != ownPkg }
            .map { info ->
                val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(info.packageName)
                val icon = runCatching { info.loadIcon(pm) }.getOrNull()
                synchronized(labelCache) {
                    labelCache[info.packageName] = label
                }
                InstalledAppInfo(
                    packageName = info.packageName,
                    label = label,
                    isSystemApp = isSystem,
                    icon = icon
                )
            }
            .sortedWith(compareBy<InstalledAppInfo> { it.label.lowercase() }.thenBy { it.packageName })
            .toList()
    }

    fun getAppLabel(packageName: String): String {
        synchronized(labelCache) {
            labelCache[packageName]?.let { return it }
        }
        val label = runCatching {
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)
        synchronized(labelCache) {
            labelCache[packageName] = label
        }
        return label
    }

    fun getPackageNameForUid(uid: Int): String? {
        if (uid <= 0) return null
        val packages = runCatching { pm.getPackagesForUid(uid) }.getOrNull()
        return packages?.firstOrNull()
    }
}
