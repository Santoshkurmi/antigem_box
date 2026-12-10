package ai.antigem.box.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.util.Log
import ai.antigem.box.xposed.XposedLogBus
import ai.antigem.box.xposed.ipc.BoxXposedBridgeProvider
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.GmsCore
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager
import java.security.SecureRandom

data class VirtualSpaceInfo(
    val id: Int,
    val name: String,
    val appCount: Int,
    val gmsInstalled: Boolean,
)

data class ClonedAppInfo(
    val spaceId: Int,
    val packageName: String,
    val label: String,
    val versionName: String,
    val icon: Bitmap?,
)

data class HostAppInfo(
    val packageName: String,
    val label: String,
    val versionName: String,
    val isSystem: Boolean,
    val icon: Bitmap?,
)

data class DeviceProfileUi(
    val spaceId: Int,
    val manufacturer: String,
    val brand: String,
    val model: String,
    val fingerprint: String,
    val serial: String,
    val androidId: String,
)

data class CloneActionResult(
    val success: Boolean,
    val packageName: String,
    val message: String,
)

/**
 * Clean Kotlin repository wrapping vendored `BlackBoxCore` + `DeviceSpoofManager`.
 */
class VirtualBoxRepository(private val context: Context) {
    private val core: BlackBoxCore get() = BlackBoxCore.get()

    fun ensureDefaultSpace(): List<VirtualSpaceInfo> {
        val users = runCatching { core.users }.getOrDefault(emptyList())
        if (users.none { it.id == 0 }) {
            runCatching { core.createUser(0) }
                .onFailure { Log.w(TAG, "createUser(0) failed: ${it.message}") }
        }
        return listSpaces()
    }

    fun listSpaces(): List<VirtualSpaceInfo> {
        val users = runCatching { core.users }.getOrDefault(emptyList())
            .sortedBy { it.id }
        val ids = if (users.isEmpty()) listOf(0) else users.map { it.id }
        return ids.map { id ->
            val apps = runCatching {
                core.getInstalledApplications(0, id).filterNot { GmsCore.isGoogleAppOrService(it.packageName) }
            }.getOrDefault(emptyList())
            VirtualSpaceInfo(
                id = id,
                name = if (id == 0) "Space 0 (Primary)" else "Space $id",
                appCount = apps.size,
                gmsInstalled = runCatching { core.isInstallGms(id) }.getOrDefault(false),
            )
        }
    }

    fun createNextSpace(): Int {
        val existingIds = runCatching { core.users.map { it.id } }.getOrDefault(listOf(0))
        val nextId = (existingIds.maxOrNull() ?: 0) + 1
        core.createUser(nextId)
        XposedLogBus.info(TAG, "Created virtual Space $nextId")
        return nextId
    }

    fun deleteSpace(spaceId: Int) {
        if (spaceId == 0) return
        runCatching { core.deleteUser(spaceId) }
            .onSuccess { XposedLogBus.info(TAG, "Deleted virtual Space $spaceId") }
            .onFailure { XposedLogBus.error(TAG, "Failed deleting Space $spaceId", it) }
    }

    fun listClonedApps(spaceId: Int): List<ClonedAppInfo> {
        val pm = BlackBoxCore.getBPackageManager()
        val apps = runCatching { core.getInstalledApplications(0, spaceId) }.getOrDefault(emptyList())
        return apps
            .filterNot { GmsCore.isGoogleAppOrService(it.packageName) }
            .map { appInfo ->
                val pkgInfo = runCatching { pm.getPackageInfo(appInfo.packageName, 0, spaceId) }.getOrNull()
                val hostPm = context.packageManager
                val label = runCatching { appInfo.loadLabel(hostPm).toString() }
                    .getOrDefault(appInfo.packageName)
                    .ifBlank { appInfo.packageName }
                val icon = runCatching { appInfo.loadIcon(hostPm)?.toBitmap(96) }.getOrNull()
                ClonedAppInfo(
                    spaceId = spaceId,
                    packageName = appInfo.packageName,
                    label = label,
                    versionName = pkgInfo?.versionName.orEmpty(),
                    icon = icon,
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    @Suppress("DEPRECATION")
    fun listHostLaunchableApps(): List<HostAppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            pm.queryIntentActivities(intent, 0)
        }
        val selfPkg = context.packageName
        val seen = HashSet<String>()
        val result = mutableListOf<HostAppInfo>()
        for (ri in resolved) {
            val ai = ri.activityInfo?.applicationInfo ?: continue
            val pkg = ai.packageName
            if (pkg == selfPkg || !seen.add(pkg)) continue
            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg).ifBlank { pkg }
            val ver = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L)).versionName
                } else {
                    pm.getPackageInfo(pkg, 0).versionName
                }
            }.getOrNull().orEmpty()
            val icon = runCatching { ri.loadIcon(pm)?.toBitmap(96) }.getOrNull()
            result += HostAppInfo(
                packageName = pkg,
                label = label,
                versionName = ver,
                isSystem = isSystem,
                icon = icon,
            )
        }
        return result.sortedWith(compareBy<HostAppInfo> { it.isSystem }.thenBy { it.label.lowercase() })
    }

    fun cloneInstalledApp(packageName: String, spaceId: Int): CloneActionResult {
        return runCatching {
            val res = core.installPackageAsUser(packageName, spaceId)
            if (res.success) {
                XposedLogBus.info(TAG, "Cloned $packageName into Space $spaceId")
                CloneActionResult(true, res.packageName ?: packageName, "Cloned $packageName into Space $spaceId")
            } else {
                val err = res.msg ?: "Unknown install error"
                XposedLogBus.error(TAG, "Clone failed for $packageName (Space $spaceId): $err")
                CloneActionResult(false, packageName, err)
            }
        }.getOrElse { t ->
            val msg = "${t.javaClass.simpleName}: ${t.message}"
            XposedLogBus.error(TAG, "Clone exception for $packageName", t)
            CloneActionResult(false, packageName, msg)
        }
    }

    fun cloneFromUri(uri: Uri, spaceId: Int): CloneActionResult {
        return runCatching {
            val res = core.installPackageAsUser(uri, spaceId)
            val pkg = res.packageName.orEmpty()
            if (res.success) {
                XposedLogBus.info(TAG, "Imported APK/APKS ($pkg) into Space $spaceId")
                CloneActionResult(true, pkg, "Imported ${pkg.ifBlank { "APK" }} into Space $spaceId")
            } else {
                val err = res.msg ?: "Failed to import APK/APKS"
                XposedLogBus.error(TAG, "Import failed (Space $spaceId): $err")
                CloneActionResult(false, pkg, err)
            }
        }.getOrElse { t ->
            val msg = "${t.javaClass.simpleName}: ${t.message}"
            XposedLogBus.error(TAG, "Import exception", t)
            CloneActionResult(false, "", msg)
        }
    }

    fun launchApp(packageName: String, spaceId: Int): Boolean {
        XposedLogBus.info(TAG, "Launching $packageName in Space $spaceId...")
        return runCatching { core.launchApk(packageName, spaceId) }
            .onFailure { XposedLogBus.error(TAG, "Launch failed for $packageName", it) }
            .getOrDefault(false)
    }

    fun stopApp(packageName: String, spaceId: Int) {
        runCatching { core.stopPackage(packageName, spaceId) }
            .onSuccess {
                BoxXposedBridgeProvider.clearStatusFor(spaceId, packageName)
                XposedLogBus.info(TAG, "Stopped $packageName in Space $spaceId")
            }
            .onFailure { XposedLogBus.error(TAG, "Stop failed for $packageName", it) }
    }

    fun clearAppData(packageName: String, spaceId: Int) {
        runCatching { core.clearPackage(packageName, spaceId) }
            .onSuccess {
                BoxXposedBridgeProvider.clearStatusFor(spaceId, packageName)
                XposedLogBus.info(TAG, "Cleared data for $packageName in Space $spaceId")
            }
            .onFailure { XposedLogBus.error(TAG, "Clear data failed for $packageName", it) }
    }

    fun uninstallApp(packageName: String, spaceId: Int) {
        runCatching { core.uninstallPackageAsUser(packageName, spaceId) }
            .onSuccess {
                BoxXposedBridgeProvider.clearStatusFor(spaceId, packageName)
                XposedLogBus.info(TAG, "Removed $packageName from Space $spaceId")
            }
            .onFailure { XposedLogBus.error(TAG, "Remove failed for $packageName", it) }
    }

    fun toggleGms(spaceId: Int, install: Boolean): CloneActionResult {
        return runCatching {
            if (install) {
                val res = core.installGms(spaceId)
                CloneActionResult(res.success, "com.google.android.gms", if (res.success) "GMS installed in Space $spaceId" else (res.msg ?: "GMS install failed"))
            } else {
                val ok = core.uninstallGms(spaceId)
                CloneActionResult(ok, "com.google.android.gms", if (ok) "GMS removed from Space $spaceId" else "GMS uninstall failed")
            }
        }.getOrElse { t ->
            CloneActionResult(false, "com.google.android.gms", "${t.javaClass.simpleName}: ${t.message}")
        }
    }

    fun getDeviceProfile(spaceId: Int): DeviceProfileUi {
        val p = runCatching { DeviceSpoofManager.getProfile(spaceId) }.getOrNull()
        return if (p != null) {
            DeviceProfileUi(
                spaceId = spaceId,
                manufacturer = p.manufacturer.orEmpty(),
                brand = p.brand.orEmpty(),
                model = p.model.orEmpty(),
                fingerprint = p.fingerprint.orEmpty(),
                serial = p.serial.orEmpty(),
                androidId = p.androidId.orEmpty(),
            )
        } else {
            DeviceProfileUi(spaceId, "Google", "google", "Pixel 6", "", "", randomAndroidId())
        }
    }

    fun saveDeviceProfile(spaceId: Int, manufacturer: String, model: String, androidId: String): DeviceProfileUi {
        DeviceSpoofManager.saveUserProfile(spaceId, manufacturer.trim(), model.trim(), androidId.trim())
        val updated = getDeviceProfile(spaceId)
        XposedLogBus.info(TAG, "Saved spoof profile for Space $spaceId: ${updated.manufacturer} ${updated.model} (ANDROID_ID=${updated.androidId})")
        return updated
    }

    fun applySamsungPreset(spaceId: Int): DeviceProfileUi {
        val preset = DeviceSpoofManager.getSamsungPreset(spaceId)
        return saveDeviceProfile(spaceId, preset.manufacturer, preset.model, preset.androidId)
    }

    fun resetDeviceProfile(spaceId: Int): DeviceProfileUi {
        DeviceSpoofManager.resetToDefaults(spaceId)
        val updated = getDeviceProfile(spaceId)
        XposedLogBus.info(TAG, "Reset spoof profile for Space $spaceId to defaults")
        return updated
    }

    fun randomAndroidId(): String {
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun Drawable.toBitmap(sizePx: Int): Bitmap {
        if (this is BitmapDrawable && bitmap != null && !bitmap.isRecycled) {
            return Bitmap.createScaledBitmap(bitmap, sizePx, sizePx, true)
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        setBounds(0, 0, sizePx, sizePx)
        draw(canvas)
        return bmp
    }

    companion object {
        private const val TAG = "VirtualBoxRepo"
    }
}
