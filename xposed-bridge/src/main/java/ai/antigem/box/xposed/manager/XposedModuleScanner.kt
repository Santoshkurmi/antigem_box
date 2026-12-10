package ai.antigem.box.xposed.manager

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.util.Properties
import java.util.zip.ZipFile

/**
 * Discovers BOTH Legacy Xposed API 82 (`xposedmodule` meta-data + `assets/xposed_init`)
 * AND Modern `libxposed` API 100/101/102 (`META-INF/xposed/module.prop`, `java_init.list`, `scope.list`)
 * modules from installed device apps or standalone APK files.
 */
object XposedModuleScanner {

    @Suppress("DEPRECATION")
    fun scanInstalledModules(context: Context): List<XposedModuleInfo> {
        val pm = context.packageManager
        val packages: List<PackageInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            pm.getInstalledPackages(PackageManager.GET_META_DATA)
        }

        val found = mutableListOf<XposedModuleInfo>()
        for (pkg in packages) {
            val appInfo = pkg.applicationInfo ?: continue
            val apkPath = appInfo.sourceDir ?: continue
            val parsed = inspectApk(
                context = context,
                apkFile = File(apkPath),
                packageName = pkg.packageName,
                label = appInfo.loadLabel(pm).toString().ifBlank { pkg.packageName },
                versionName = pkg.versionName.orEmpty(),
                metaData = appInfo.metaData,
            )
            if (parsed != null) {
                found += parsed
            }
        }
        return found.sortedBy { it.label.lowercase() }
    }

    @Suppress("DEPRECATION")
    fun inspectStandaloneApk(context: Context, apkFile: File): XposedModuleInfo? {
        if (!apkFile.isFile) return null
        val pm = context.packageManager
        val pkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_META_DATA)
        } ?: return null
        val appInfo = pkg.applicationInfo ?: return null
        appInfo.sourceDir = apkFile.absolutePath
        appInfo.publicSourceDir = apkFile.absolutePath
        val label = runCatching { appInfo.loadLabel(pm).toString() }.getOrDefault(pkg.packageName)
        return inspectApk(
            context = context,
            apkFile = apkFile,
            packageName = pkg.packageName,
            label = label.ifBlank { pkg.packageName },
            versionName = pkg.versionName.orEmpty(),
            metaData = appInfo.metaData,
        )
    }

    private fun inspectApk(
        context: Context,
        apkFile: File,
        packageName: String,
        label: String,
        versionName: String,
        metaData: android.os.Bundle?,
    ): XposedModuleInfo? {
        if (!apkFile.isFile) return null

        val legacyMetaFlag = metaData?.let { b ->
            b.getBoolean("xposedmodule", false) || b.getString("xposedmodule")?.equals("true", true) == true
        } ?: false

        var legacyInits: List<String> = emptyList()
        var modernInits: List<String> = emptyList()
        var modernScope: List<String> = emptyList()
        var modernMinApi = ""
        var modernTargetApi = ""
        var modernDesc = ""

        runCatching {
            ZipFile(apkFile).use { zip ->
                zip.getEntry("assets/xposed_init")?.let { entry ->
                    legacyInits = zip.getInputStream(entry).bufferedReader().readLines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                }

                zip.getEntry("META-INF/xposed/java_init.list")?.let { entry ->
                    modernInits = zip.getInputStream(entry).bufferedReader().readLines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                }

                zip.getEntry("META-INF/xposed/scope.list")?.let { entry ->
                    modernScope = zip.getInputStream(entry).bufferedReader().readLines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                }

                zip.getEntry("META-INF/xposed/module.prop")?.let { entry ->
                    val props = Properties()
                    zip.getInputStream(entry).use { props.load(it) }
                    modernMinApi = props.getProperty("minApiVersion", "")
                    modernTargetApi = props.getProperty("targetApiVersion", "")
                    modernDesc = props.getProperty("description", "")
                }
            }
        }

        val hasLegacy = legacyMetaFlag || legacyInits.isNotEmpty()
        val hasModern = modernInits.isNotEmpty()
        if (!hasLegacy && !hasModern) return null

        val apiKind = when {
            hasLegacy && hasModern -> XposedApiKind.HYBRID
            hasModern -> XposedApiKind.MODERN_LIBXPOSED
            else -> XposedApiKind.LEGACY_82
        }

        val legacyMin = metaData?.get("xposedminversion")?.toString().orEmpty()
        val legacyDesc = resolveStringMeta(context, packageName, metaData, "xposeddescription")
        val legacyScope = resolveScopeMeta(context, packageName, metaData)

        return XposedModuleInfo(
            packageName = packageName,
            label = label,
            versionName = versionName,
            apkPath = apkFile.absolutePath,
            apiKind = apiKind,
            minApi = modernMinApi.ifBlank { legacyMin.ifBlank { "82" } },
            targetApi = modernTargetApi.ifBlank { if (hasModern) "102" else legacyMin.ifBlank { "82" } },
            description = modernDesc.ifBlank { legacyDesc },
            legacyInitClasses = legacyInits,
            modernInitClasses = modernInits,
            suggestedScope = (modernScope + legacyScope).distinct(),
        )
    }

    private fun resolveStringMeta(
        context: Context,
        pkg: String,
        meta: android.os.Bundle?,
        key: String,
    ): String {
        val raw = meta?.get(key) ?: return ""
        return when (raw) {
            is String -> raw
            is Int -> runCatching {
                context.packageManager.getResourcesForApplication(pkg).getString(raw)
            }.getOrDefault("")
            else -> raw.toString()
        }
    }

    private fun resolveScopeMeta(
        context: Context,
        pkg: String,
        meta: android.os.Bundle?,
    ): List<String> {
        val resId = meta?.getInt("xposedscope", 0) ?: 0
        if (resId == 0) return emptyList()
        return runCatching {
            context.packageManager.getResourcesForApplication(pkg).getStringArray(resId).toList()
        }.getOrDefault(emptyList())
    }
}
