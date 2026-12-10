package ai.antigem.box.xposed.ipc

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import ai.antigem.box.xposed.XposedLogBus
import ai.antigem.box.xposed.manager.ScopeTarget
import ai.antigem.box.xposed.manager.XposedModuleInfo
import ai.antigem.box.xposed.manager.XposedModuleScanner
import ai.antigem.box.xposed.manager.XposedScopeStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Host-process non-exported Binder IPC bridge (`content://<hostPkg>.xposed.bridge`).
 *
 * Cloned app processes (`:p0..:p49`) call this provider during `beforeCreateApplication` to fetch
 * their exact scoped Xposed modules (API 82 & API 102), report live LSPlant hook status, and stream
 * hook logs back to the host UI.
 */
class BoxXposedBridgeProvider : ContentProvider() {

    private val json = Json { ignoreUnknownKeys = true }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return Bundle()
        val data = extras ?: Bundle()
        return when (method) {
            BoxXposedIpc.METHOD_GET_ACTIVE_MODULES -> handleGetActiveModules(ctx, data)
            BoxXposedIpc.METHOD_PUSH_LOG -> handlePushLog(data)
            BoxXposedIpc.METHOD_REPORT_STATUS -> handleReportStatus(data)
            BoxXposedIpc.METHOD_GET_MODULE_PREFS -> handleGetModulePrefs(ctx, data)
            BoxXposedIpc.METHOD_SET_MODULE_PREFS -> handleSetModulePrefs(ctx, data)
            else -> Bundle()
        }
    }

    private fun handleGetActiveModules(ctx: Context, data: Bundle): Bundle {
        val spaceId = data.getInt(BoxXposedIpc.EXTRA_SPACE_ID, 0)
        val targetPkg = data.getString(BoxXposedIpc.EXTRA_TARGET_PKG).orEmpty()

        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val xposedEnabled = prefs.getBoolean(KEY_XPOSED_ENABLED, true)
        val builtinTrace = prefs.getBoolean(KEY_BUILTIN_TRACE, true)

        val activeSpecs = if (xposedEnabled && targetPkg.isNotEmpty()) {
            val store = XposedScopeStore(ctx)
            val activePkgs = store.activeModulesFor(spaceId, targetPkg).toSet()
            if (activePkgs.isNotEmpty()) {
                val installed = cachedModules.ifEmpty {
                    XposedModuleScanner.scanInstalledModules(ctx).also { cachedModules = it }
                }
                installed
                    .filter { it.packageName in activePkgs }
                    .map {
                        ActiveModuleSpec(
                            packageName = it.packageName,
                            label = it.label,
                            apkPath = it.apkPath,
                            apiKind = it.apiKind,
                            legacyInitClasses = it.legacyInitClasses,
                            modernInitClasses = it.modernInitClasses,
                        )
                    }
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        return Bundle().apply {
            putBoolean(BoxXposedIpc.EXTRA_XPOSED_ENABLED, xposedEnabled)
            putBoolean(BoxXposedIpc.EXTRA_BUILTIN_TRACE, builtinTrace)
            putString(BoxXposedIpc.EXTRA_MODULES_JSON, json.encodeToString(activeSpecs))
        }
    }

    private fun handlePushLog(data: Bundle): Bundle {
        val level = data.getInt(BoxXposedIpc.EXTRA_LOG_LEVEL, android.util.Log.INFO)
        val tag = data.getString(BoxXposedIpc.EXTRA_LOG_TAG) ?: "VirtualXposed"
        val msg = data.getString(BoxXposedIpc.EXTRA_LOG_MSG).orEmpty()
        val spaceId = data.getInt(BoxXposedIpc.EXTRA_SPACE_ID, -1)
        val pkg = data.getString(BoxXposedIpc.EXTRA_TARGET_PKG).orEmpty()
        val prefix = if (pkg.isNotEmpty()) "[S$spaceId:$pkg] " else ""
        XposedLogBus.log(level, tag, prefix + msg)
        return Bundle()
    }

    private fun handleReportStatus(data: Bundle): Bundle {
        val spaceId = data.getInt(BoxXposedIpc.EXTRA_SPACE_ID, 0)
        val pkg = data.getString(BoxXposedIpc.EXTRA_TARGET_PKG).orEmpty()
        if (pkg.isEmpty()) return Bundle()
        val status = VirtualProcessHookStatus(
            spaceId = spaceId,
            packageName = pkg,
            processName = data.getString(BoxXposedIpc.EXTRA_PROCESS_NAME).orEmpty(),
            lsplantOk = data.getBoolean(BoxXposedIpc.EXTRA_LSPLANT_OK, false),
            loadedModules = data.getStringArrayList(BoxXposedIpc.EXTRA_LOADED_MODULES)?.toList().orEmpty(),
            builtinTraceActive = data.getBoolean(BoxXposedIpc.EXTRA_BUILTIN_TRACE, false),
            detail = data.getString(BoxXposedIpc.EXTRA_DETAIL).orEmpty(),
            updatedAtMs = System.currentTimeMillis(),
        )
        runtimeStatuses[ScopeTarget(spaceId, pkg)] = status
        _statuses.value = runtimeStatuses.toMap()
        return Bundle()
    }

    private fun handleGetModulePrefs(ctx: Context, data: Bundle): Bundle {
        val modPkg = data.getString(BoxXposedIpc.EXTRA_MODULE_PKG).orEmpty().trim()
        val prefName = data.getString(BoxXposedIpc.EXTRA_PREF_NAME).orEmpty().trim()
        if (modPkg.isEmpty() || prefName.isEmpty()) return Bundle()
        val (jsonStr, ver) = readModulePrefsRaw(ctx, modPkg, prefName)
        return Bundle().apply {
            putString(BoxXposedIpc.EXTRA_PREFS_JSON, jsonStr)
            putLong(BoxXposedIpc.EXTRA_PREF_VERSION, ver)
        }
    }

    private fun handleSetModulePrefs(ctx: Context, data: Bundle): Bundle {
        val modPkg = data.getString(BoxXposedIpc.EXTRA_MODULE_PKG).orEmpty().trim()
        val prefName = data.getString(BoxXposedIpc.EXTRA_PREF_NAME).orEmpty().trim()
        val prefsJson = data.getString(BoxXposedIpc.EXTRA_PREFS_JSON).orEmpty()
        if (modPkg.isEmpty() || prefName.isEmpty()) return Bundle()
        val ver = writeModulePrefsRaw(ctx, modPkg, prefName, prefsJson, merge = true)
        return Bundle().apply {
            putLong(BoxXposedIpc.EXTRA_PREF_VERSION, ver)
        }
    }

    override fun query(u: Uri, p: Array<out String>?, s: String?, sa: Array<out String>?, so: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val PREFS_NAME = "antigem_box_xposed_settings"
        private const val KEY_XPOSED_ENABLED = "xposed_enabled"
        private const val KEY_BUILTIN_TRACE = "builtin_trace"

        @Volatile private var cachedModules: List<XposedModuleInfo> = emptyList()
        private val runtimeStatuses = ConcurrentHashMap<ScopeTarget, VirtualProcessHookStatus>()
        private val _statuses = MutableStateFlow<Map<ScopeTarget, VirtualProcessHookStatus>>(emptyMap())
        val statuses: StateFlow<Map<ScopeTarget, VirtualProcessHookStatus>> = _statuses.asStateFlow()

        fun updateModuleCache(modules: List<XposedModuleInfo>) {
            cachedModules = modules
        }

        fun isXposedEnabled(ctx: Context): Boolean =
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_XPOSED_ENABLED, true)

        fun setXposedEnabled(ctx: Context, enabled: Boolean) {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_XPOSED_ENABLED, enabled).apply()
        }

        fun isBuiltinTraceEnabled(ctx: Context): Boolean =
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_BUILTIN_TRACE, true)

        fun setBuiltinTraceEnabled(ctx: Context, enabled: Boolean) {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_BUILTIN_TRACE, enabled).apply()
        }

        fun clearStatusFor(spaceId: Int, pkg: String) {
            runtimeStatuses.remove(ScopeTarget(spaceId, pkg))
            _statuses.value = runtimeStatuses.toMap()
        }

        private val prefsLock = Any()
        private val prefVersionSeq = AtomicLong(1L)
        private val prefVersions = ConcurrentHashMap<String, Long>()

        private fun safeSegment(raw: String): String =
            raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "default" }

        private fun prefsFile(ctx: Context, modulePkg: String, prefName: String): File {
            val dir = File(File(ctx.filesDir, "xposed_prefs"), safeSegment(modulePkg))
            if (!dir.exists()) dir.mkdirs()
            return File(dir, "${safeSegment(prefName)}.json")
        }

        fun readModulePrefsRaw(ctx: Context, modulePkg: String, prefName: String): Pair<String, Long> {
            val key = "$modulePkg:$prefName"
            synchronized(prefsLock) {
                val f = prefsFile(ctx, modulePkg, prefName)
                val text = if (f.isFile) runCatching { f.readText() }.getOrDefault("{}") else "{}"
                val ver = prefVersions.getOrPut(key) {
                    if (f.isFile) f.lastModified().coerceAtLeast(1L) else 0L
                }
                return text to ver
            }
        }

        fun readModulePrefsJson(ctx: Context, modulePkg: String, prefName: String): JSONObject {
            val (raw, _) = readModulePrefsRaw(ctx, modulePkg, prefName)
            return runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        }

        fun writeModulePrefsRaw(
            ctx: Context,
            modulePkg: String,
            prefName: String,
            jsonStr: String,
            merge: Boolean = true,
        ): Long {
            val key = "$modulePkg:$prefName"
            synchronized(prefsLock) {
                val f = prefsFile(ctx, modulePkg, prefName)
                val incoming = runCatching { JSONObject(jsonStr) }.getOrElse { JSONObject() }
                val target = if (merge && f.isFile) {
                    runCatching { JSONObject(f.readText()) }.getOrElse { JSONObject() }
                } else {
                    JSONObject()
                }
                val keys = incoming.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = incoming.opt(k)
                    if (v == null || v === JSONObject.NULL) {
                        target.remove(k)
                    } else {
                        target.put(k, v)
                    }
                }
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(target.toString(2))
                if (!tmp.renameTo(f)) {
                    f.writeText(target.toString(2))
                    tmp.delete()
                }
                val ver = prefVersionSeq.incrementAndGet() + System.currentTimeMillis()
                prefVersions[key] = ver
                return ver
            }
        }
    }
}
