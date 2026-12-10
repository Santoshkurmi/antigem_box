package ai.antigem.box.xposed.ipc

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import ai.antigem.box.lsplant.LSPlantEngine
import ai.antigem.box.xposed.XposedLogBus
import ai.antigem.box.xposed.manager.XposedModuleLoader
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import kotlinx.serialization.json.Json
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs inside cloned virtual app processes (`:p0..:p49`) right before the guest app creates its
 * `Application` instance.
 */
object VirtualXposedClient {
    private const val TAG = "VirtualXposedClient"

    private val json = Json { ignoreUnknownKeys = true }
    private val logForwarder = Executors.newSingleThreadExecutor { r ->
        Thread(r, "xposed-log-ipc").apply { isDaemon = true }
    }
    private val forwarderAttached = AtomicBoolean(false)
    private val builtinHookInstalled = AtomicBoolean(false)

    fun attachForVirtualApp(
        hostContext: Context,
        guestContext: Context,
        packageName: String,
        processName: String,
        spaceId: Int,
    ) {
        val authority = BoxXposedIpc.authority(hostContext.packageName)
        val uri = Uri.parse("content://$authority")
        de.robv.android.xposed.XSharedPreferences.attachBridgeContext(hostContext)

        if (forwarderAttached.compareAndSet(false, true)) {
            XposedLogBus.addListener { entry ->
                logForwarder.execute {
                    runCatching {
                        val extras = Bundle().apply {
                            putInt(BoxXposedIpc.EXTRA_LOG_LEVEL, entry.level)
                            putString(BoxXposedIpc.EXTRA_LOG_TAG, entry.tag)
                            putString(BoxXposedIpc.EXTRA_LOG_MSG, entry.message)
                            putInt(BoxXposedIpc.EXTRA_SPACE_ID, spaceId)
                            putString(BoxXposedIpc.EXTRA_TARGET_PKG, packageName)
                        }
                        hostContext.contentResolver.call(uri, BoxXposedIpc.METHOD_PUSH_LOG, null, extras)
                    }
                }
            }
        }

        val queryArgs = Bundle().apply {
            putInt(BoxXposedIpc.EXTRA_SPACE_ID, spaceId)
            putString(BoxXposedIpc.EXTRA_TARGET_PKG, packageName)
        }
        val reply = runCatching {
            hostContext.contentResolver.call(uri, BoxXposedIpc.METHOD_GET_ACTIVE_MODULES, null, queryArgs)
        }.onFailure {
            Log.w(TAG, "Failed querying BoxXposedBridgeProvider: ${it.message}")
        }.getOrNull() ?: return

        val xposedEnabled = reply.getBoolean(BoxXposedIpc.EXTRA_XPOSED_ENABLED, false)
        val builtinTrace = reply.getBoolean(BoxXposedIpc.EXTRA_BUILTIN_TRACE, false)
        val modulesJson = reply.getString(BoxXposedIpc.EXTRA_MODULES_JSON).orEmpty()
        val modules: List<ActiveModuleSpec> = runCatching {
            if (modulesJson.isBlank()) emptyList() else json.decodeFromString<List<ActiveModuleSpec>>(modulesJson)
        }.getOrDefault(emptyList())

        if (!xposedEnabled || (modules.isEmpty() && !builtinTrace)) {
            reportStatus(hostContext, uri, spaceId, packageName, processName, false, emptyList(), false, "Xposed idle (no scoped modules)")
            return
        }

        val diag = LSPlantEngine.init()
        if (!diag.initialized) {
            XposedLogBus.error(TAG, "LSPlant failed inside virtual app ($packageName): ${diag.message}")
            reportStatus(hostContext, uri, spaceId, packageName, processName, false, emptyList(), false, "LSPlant init failed: ${diag.message}")
            return
        }

        if (builtinTrace && builtinHookInstalled.compareAndSet(false, true)) {
            installBuiltinActivityTraceHook(spaceId, packageName)
        }

        val loaded = mutableListOf<String>()
        val errors = mutableListOf<String>()
        for (spec in modules) {
            val res = XposedModuleLoader.loadIntoPackage(
                hostContext = hostContext,
                module = spec.toModuleInfo(),
                targetPackage = packageName,
                targetProcess = processName,
                targetAppInfo = guestContext.applicationInfo,
                targetClassLoader = guestContext.classLoader,
            )
            if (res.loadedEntryPoints.isNotEmpty()) {
                loaded += "${spec.label} (${spec.apiKind.label})"
            }
            errors += res.errors
        }

        val detail = buildString {
            append("LSPlant active (${diag.initTimeMs}ms)")
            if (builtinTrace) append(" · ActivityTrace ON")
            if (loaded.isNotEmpty()) append(" · ${loaded.size} module(s) loaded")
            if (errors.isNotEmpty()) append(" · ${errors.size} error(s)")
        }
        XposedLogBus.info(TAG, detail)
        reportStatus(hostContext, uri, spaceId, packageName, processName, true, loaded, builtinTrace, detail)
    }

    private fun installBuiltinActivityTraceHook(spaceId: Int, packageName: String) {
        runCatching {
            val onResume = Activity::class.java.getDeclaredMethod("onResume")
            XposedBridge.hookMethod(
                onResume,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        XposedLogBus.info(
                            "LSPlantTrace",
                            "Activity.onResume intercepted in Space $spaceId: ${act.javaClass.name} (pkg=$packageName)"
                        )
                    }
                }
            )
            XposedLogBus.info(TAG, "Built-in LSPlant Activity.onResume verification hook attached")
        }.onFailure { t ->
            XposedLogBus.error(TAG, "Failed attaching built-in Activity.onResume hook", t)
        }
    }

    private fun reportStatus(
        hostContext: Context,
        uri: Uri,
        spaceId: Int,
        packageName: String,
        processName: String,
        lsplantOk: Boolean,
        loadedModules: List<String>,
        builtinTrace: Boolean,
        detail: String,
    ) {
        logForwarder.execute {
            runCatching {
                val extras = Bundle().apply {
                    putInt(BoxXposedIpc.EXTRA_SPACE_ID, spaceId)
                    putString(BoxXposedIpc.EXTRA_TARGET_PKG, packageName)
                    putString(BoxXposedIpc.EXTRA_PROCESS_NAME, processName)
                    putBoolean(BoxXposedIpc.EXTRA_LSPLANT_OK, lsplantOk)
                    putStringArrayList(BoxXposedIpc.EXTRA_LOADED_MODULES, ArrayList(loadedModules))
                    putBoolean(BoxXposedIpc.EXTRA_BUILTIN_TRACE, builtinTrace)
                    putString(BoxXposedIpc.EXTRA_DETAIL, detail)
                }
                hostContext.contentResolver.call(uri, BoxXposedIpc.METHOD_REPORT_STATUS, null, extras)
            }
        }
    }
}
