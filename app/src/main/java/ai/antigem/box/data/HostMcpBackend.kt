package ai.antigem.box.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import ai.antigem.box.lsplant.LSPlantEngine
import ai.antigem.box.mcp.automation.AutomationChannelRegistry
import ai.antigem.box.mcp.server.BoxMcpBackend
import ai.antigem.box.selftest.BoxSelfTestSuite
import ai.antigem.box.xposed.UnifiedHookRegistry
import ai.antigem.box.xposed.XposedLogBus
import ai.antigem.box.xposed.ipc.BoxXposedBridgeProvider
import ai.antigem.box.xposed.manager.ScopeTarget
import ai.antigem.box.xposed.manager.XposedModuleScanner
import ai.antigem.box.xposed.manager.XposedScopeStore
import org.json.JSONArray
import org.json.JSONObject
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.media.BlackBoxMediaContract
import top.niunaijun.blackbox.media.BlackBoxMediaStore
import java.io.File

/**
 * Host implementation of [BoxMcpBackend] connecting PC MCP tool calls to `BlackBoxCore`,
 * `DeviceSpoofManager`, `LSPlantEngine`, `XposedScopeStore`, and `BoxSelfTestSuite`.
 */
class HostMcpBackend(private val context: Context) : BoxMcpBackend {
    private val repo = VirtualBoxRepository(context)
    private val scopeStore = XposedScopeStore(context)

    override fun getBoxStatus(): JSONObject {
        val diag = LSPlantEngine.init()
        val spaces = repo.listSpaces()
        val activeChannels = AutomationChannelRegistry.list()
        return JSONObject().apply {
            put("android_version", diag.androidVersion)
            put("sdk_int", diag.sdkInt)
            put("abi", diag.primaryAbi)
            put("lsplant", JSONObject().apply {
                put("initialized", diag.initialized)
                put("hidden_api_bypassed", diag.hiddenApiBypassed)
                put("art_opened", diag.artOpened)
                put("shadowhook_errno", diag.shadowHookErrno)
                put("resolved_symbols", diag.resolvedSymbolCount)
                put("inline_hooks", diag.inlineHookCount)
                put("init_time_ms", diag.initTimeMs)
                put("message", diag.message)
            })
            put("xposed_enabled", BoxXposedBridgeProvider.isXposedEnabled(context))
            put("builtin_trace_enabled", BoxXposedBridgeProvider.isBuiltinTraceEnabled(context))
            put("host_active_hooks", UnifiedHookRegistry.hookedMethodCount)
            put("space_count", spaces.size)
            put("connected_app_channels", activeChannels.size)
        }
    }

    override fun runSelfTests(): JSONObject {
        val results = BoxSelfTestSuite.runAll(context)
        val arr = JSONArray()
        for (r in results) {
            arr.put(JSONObject().apply {
                put("id", r.id)
                put("name", r.name)
                put("category", r.category)
                put("passed", r.passed)
                put("detail", r.detail)
                put("duration_ms", r.durationMs)
            })
        }
        return JSONObject().apply {
            put("passed", results.count { it.passed })
            put("total", results.size)
            put("all_passed", results.all { it.passed })
            put("tests", arr)
        }
    }

    override fun listSpaces(): JSONArray {
        val arr = JSONArray()
        for (s in repo.ensureDefaultSpace()) {
            arr.put(JSONObject().apply {
                put("space_id", s.id)
                put("name", s.name)
                put("app_count", s.appCount)
                put("gms_installed", s.gmsInstalled)
            })
        }
        return arr
    }

    override fun createSpace(): JSONObject {
        val id = repo.createNextSpace()
        return JSONObject().put("ok", true).put("space_id", id)
    }

    override fun deleteSpace(spaceId: Int): JSONObject {
        if (spaceId == 0) {
            return JSONObject().put("ok", false).put("error", "Cannot delete Space 0")
        }
        repo.deleteSpace(spaceId)
        return JSONObject().put("ok", true).put("deleted_space_id", spaceId)
    }

    override fun listHostApps(filter: String, includeSystem: Boolean): JSONArray {
        val arr = JSONArray()
        val f = filter.trim()
        for (app in repo.listHostLaunchableApps()) {
            if (!includeSystem && app.isSystem) continue
            if (f.isNotEmpty() && !app.label.contains(f, true) && !app.packageName.contains(f, true)) continue
            arr.put(JSONObject().apply {
                put("package", app.packageName)
                put("label", app.label)
                put("version", app.versionName)
                put("system", app.isSystem)
            })
        }
        return arr
    }

    override fun cloneHostApp(packageName: String, spaceId: Int): JSONObject {
        val res = repo.cloneInstalledApp(packageName, spaceId)
        return JSONObject().apply {
            put("ok", res.success)
            put("package", res.packageName)
            put("space_id", spaceId)
            put("message", res.message)
        }
    }

    override fun installApkPath(path: String, spaceId: Int): JSONObject {
        val file = File(path)
        if (!file.isFile) {
            return JSONObject().put("ok", false).put("error", "File not found: $path")
        }
        val res = BlackBoxCore.get().installPackageAsUser(file, spaceId)
        return JSONObject().apply {
            put("ok", res.success)
            put("package", res.packageName.orEmpty())
            put("space_id", spaceId)
            put("message", if (res.success) "Installed ${res.packageName} into Space $spaceId" else (res.msg ?: "Install failed"))
        }
    }

    override fun listClonedApps(spaceId: Int): JSONArray {
        val statuses = BoxXposedBridgeProvider.statuses.value
        val arr = JSONArray()
        for (app in repo.listClonedApps(spaceId)) {
            val st = statuses[ScopeTarget(spaceId, app.packageName)]
            arr.put(JSONObject().apply {
                put("space_id", spaceId)
                put("package", app.packageName)
                put("label", app.label)
                put("version", app.versionName)
                if (st != null) {
                    put("lsplant_ok", st.lsplantOk)
                    put("hook_detail", st.detail)
                }
            })
        }
        return arr
    }

    override fun launchApp(packageName: String, spaceId: Int): JSONObject {
        val ok = repo.launchApp(packageName, spaceId)
        return JSONObject().apply {
            put("ok", ok)
            put("package", packageName)
            put("space_id", spaceId)
            if (!ok) put("error", "launchApk returned false — check that $packageName is cloned in Space $spaceId")
        }
    }

    override fun stopApp(packageName: String, spaceId: Int): JSONObject {
        repo.stopApp(packageName, spaceId)
        AutomationChannelRegistry.unregister(spaceId, packageName)
        return JSONObject().put("ok", true).put("package", packageName).put("space_id", spaceId)
    }

    override fun uninstallApp(packageName: String, spaceId: Int): JSONObject {
        repo.uninstallApp(packageName, spaceId)
        AutomationChannelRegistry.unregister(spaceId, packageName)
        return JSONObject().put("ok", true).put("package", packageName).put("space_id", spaceId)
    }

    override fun listXposedModules(): JSONArray {
        val scanned = XposedModuleScanner.scanInstalledModules(context)
        BoxXposedBridgeProvider.updateModuleCache(scanned)
        val scopes = scopeStore.configs.value
        val arr = JSONArray()
        for (m in scanned) {
            val cfg = scopes[m.packageName]
            arr.put(JSONObject().apply {
                put("package", m.packageName)
                put("label", m.label)
                put("version", m.versionName)
                put("api_kind", m.apiKind.name)
                put("min_api", m.minApi)
                put("target_api", m.targetApi)
                put("description", m.description)
                put("enabled", cfg?.enabled == true)
                put("scopes", JSONArray().apply {
                    cfg?.targets?.forEach { t ->
                        put(JSONObject().put("space_id", t.spaceId).put("package", t.packageName))
                    }
                })
            })
        }
        return arr
    }

    override fun setXposedConfig(args: JSONObject): JSONObject {
        if (args.has("xposed_enabled")) {
            BoxXposedBridgeProvider.setXposedEnabled(context, args.getBoolean("xposed_enabled"))
        }
        if (args.has("builtin_trace")) {
            BoxXposedBridgeProvider.setBuiltinTraceEnabled(context, args.getBoolean("builtin_trace"))
        }
        val modPkg = args.optString("module_package", "").trim()
        if (modPkg.isNotEmpty()) {
            val current = scopeStore.configs.value[modPkg]
            val enabled = if (args.has("module_enabled")) args.getBoolean("module_enabled") else (current?.enabled ?: true)
            val targets = (current?.targets ?: emptyList()).toMutableList()
            val scopePkg = args.optString("scope_package", "").trim()
            if (scopePkg.isNotEmpty()) {
                val sid = args.optInt("space_id", 0)
                val target = ScopeTarget(sid, scopePkg)
                val add = args.optBoolean("scope_enabled", true)
                if (add && target !in targets) targets += target
                if (!add) targets.removeAll { it == target }
            }
            scopeStore.setModuleScope(modPkg, enabled, targets)
        }
        return JSONObject().apply {
            put("ok", true)
            put("xposed_enabled", BoxXposedBridgeProvider.isXposedEnabled(context))
            put("builtin_trace", BoxXposedBridgeProvider.isBuiltinTraceEnabled(context))
        }
    }

    override fun getXposedLogs(tagFilter: String, limit: Int): JSONArray {
        val f = tagFilter.trim()
        val entries = XposedLogBus.logs.value
            .filter { f.isEmpty() || it.tag.contains(f, true) || it.message.contains(f, true) }
            .takeLast(limit)
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("ts", e.timestampMs)
                put("tag", e.tag)
                put("message", e.message)
            })
        }
        return arr
    }

    override fun getOrSetDeviceProfile(args: JSONObject): JSONObject {
        val spaceId = args.optInt("space_id", 0)
        val preset = args.optString("preset", "").lowercase().trim()
        val profile = when {
            preset == "samsung" -> repo.applySamsungPreset(spaceId)
            preset == "default" -> repo.resetDeviceProfile(spaceId)
            args.has("manufacturer") || args.has("model") || args.has("android_id") -> {
                val cur = repo.getDeviceProfile(spaceId)
                val manuf = args.optString("manufacturer", cur.manufacturer)
                val model = args.optString("model", cur.model)
                val rawId = args.optString("android_id", cur.androidId)
                val aid = if (rawId.equals("random", true)) repo.randomAndroidId() else rawId
                repo.saveDeviceProfile(spaceId, manuf, model, aid)
            }
            else -> repo.getDeviceProfile(spaceId)
        }
        return JSONObject().apply {
            put("ok", true)
            put("space_id", profile.spaceId)
            put("manufacturer", profile.manufacturer)
            put("brand", profile.brand)
            put("model", profile.model)
            put("fingerprint", profile.fingerprint)
            put("serial", profile.serial)
            put("android_id", profile.androidId)
        }
    }

    override fun getXposedPrefs(modulePackage: String, prefName: String): JSONObject {
        val (raw, ver) = BoxXposedBridgeProvider.readModulePrefsRaw(context, modulePackage, prefName)
        val values = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        return JSONObject().apply {
            put("ok", true)
            put("module_package", modulePackage)
            put("pref_name", prefName)
            put("version", ver)
            put("values", values)
        }
    }

    override fun setXposedPrefs(
        modulePackage: String,
        prefName: String,
        values: JSONObject,
        merge: Boolean,
    ): JSONObject {
        val ver = BoxXposedBridgeProvider.writeModulePrefsRaw(
            ctx = context,
            modulePkg = modulePackage,
            prefName = prefName,
            jsonStr = values.toString(),
            merge = merge,
        )
        val current = BoxXposedBridgeProvider.readModulePrefsJson(context, modulePackage, prefName)
        return JSONObject().apply {
            put("ok", true)
            put("module_package", modulePackage)
            put("pref_name", prefName)
            put("version", ver)
            put("values", current)
        }
    }

    override fun pushMedia(args: JSONObject): JSONObject {
        val spaceId = args.optInt("space_id", 0)
        val pathArg = args.optString("path", "").trim()
        val b64Arg = args.optString("base64", "").trim()
        val filenameArg = args.optString("filename", "").trim()
        val mimeHint = args.optString("mime_type", "").trim().ifEmpty { null }

        if (pathArg.isEmpty() && b64Arg.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Provide either 'path' (device file path) or 'base64' + 'filename'.")
        }

        var tempFile: File? = null
        return try {
            val sourceFile = if (b64Arg.isNotEmpty()) {
                val safeName = File(filenameArg.ifEmpty { "upload_${System.currentTimeMillis()}.jpg" }).name
                val bytes = Base64.decode(b64Arg, Base64.DEFAULT)
                val tmpDir = File(context.cacheDir, "mcp_media_push").apply { mkdirs() }
                File(tmpDir, safeName).also {
                    it.writeBytes(bytes)
                    tempFile = it
                }
            } else {
                val f = File(pathArg)
                if (!f.isFile || !f.canRead()) {
                    return JSONObject().put("ok", false).put("error", "Source media file not found or unreadable: $pathArg")
                }
                f
            }

            val entry = BlackBoxMediaStore.importMedia(
                context,
                spaceId,
                Uri.fromFile(sourceFile),
                mimeHint ?: BlackBoxMediaContract.inferMimeType(sourceFile),
            )
            val virtualRel = entry.relativePath.orEmpty().trimEnd('/')
            val virtualPath = if (virtualRel.isNotEmpty()) "/sdcard/$virtualRel/${entry.displayName}" else "/sdcard/DCIM/BlackBoxGallery/${entry.displayName}"
            JSONObject().apply {
                put("ok", true)
                put("space_id", spaceId)
                put("id", entry.id)
                put("display_name", entry.displayName)
                put("mime_type", entry.mimeType)
                put("size", entry.size)
                put("width", entry.width)
                put("height", entry.height)
                put("is_video", entry.isVideo)
                put("media_uri", entry.publicUri.toString())
                put("virtual_path", virtualPath)
                put("host_path", entry.filePath)
            }
        } catch (t: Throwable) {
            JSONObject().put("ok", false).put("error", "${t.javaClass.simpleName}: ${t.message}")
        } finally {
            tempFile?.delete()
        }
    }

    override fun listMedia(spaceId: Int): JSONObject {
        val entries = BlackBoxMediaStore.listMediaEntries(spaceId)
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("display_name", e.displayName)
                put("mime_type", e.mimeType)
                put("size", e.size)
                put("width", e.width)
                put("height", e.height)
                put("is_video", e.isVideo)
                put("media_uri", e.publicUri.toString())
                put("relative_path", e.relativePath)
                put("host_path", e.filePath)
            })
        }
        return JSONObject().apply {
            put("ok", true)
            put("space_id", spaceId)
            put("count", arr.length())
            put("items", arr)
        }
    }
}
