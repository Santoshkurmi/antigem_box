package ai.antigem.box

import android.app.Application
import android.content.Context
import android.util.Log
import ai.antigem.box.data.HostMcpBackend
import ai.antigem.box.lsplant.LSPlantEngine
import ai.antigem.box.mcp.automation.InProcessAutomationAgent
import ai.antigem.box.mcp.server.BoxMcpToolRouter
import ai.antigem.box.xposed.XposedLogBus
import ai.antigem.box.xposed.ipc.VirtualXposedClient
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.configuration.AppLifecycleCallback
import top.niunaijun.blackbox.app.configuration.ClientConfiguration
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager
import java.io.File

class BoxApplication : Application() {

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        val ctx = base ?: return
        appBaseContext = ctx

        runCatching { BlackBoxCore.get().closeCodeInit() }
            .onFailure { Log.e(TAG, "closeCodeInit failed", it) }

        runCatching { BlackBoxCore.get().onBeforeMainApplicationAttach(this, ctx) }
            .onFailure { Log.e(TAG, "onBeforeMainApplicationAttach failed", it) }

        runCatching {
            BlackBoxCore.get().doAttachBaseContext(ctx, createClientConfig(ctx))
            registerVirtualLifecycleCallbacks()
        }.onFailure {
            Log.e(TAG, "BlackBoxCore doAttachBaseContext failed", it)
        }

        runCatching { BlackBoxCore.get().onAfterMainApplicationAttach(this, ctx) }
            .onFailure { Log.e(TAG, "onAfterMainApplicationAttach failed", it) }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { BlackBoxCore.get().doCreate() }
            .onFailure { Log.e(TAG, "BlackBoxCore doCreate failed", it) }

        // Bind DaemonService (:black) with BIND_IMPORTANT from host UI and virtual app processes
        // so Android 14-16's Cached App Freezer never freezes :black while the app or a cloned app is foreground.
        val isServer = runCatching { BlackBoxCore.get().isServerProcess() }.getOrDefault(false)
        if (!isServer) {
            bindBlackKeepAlive()
        }

        // Only pre-initialize LSPlant in the host main UI process (virtual app processes :p0..:p49
        // initialize LSPlant on-demand inside beforeCreateApplication when Xposed/trace is enabled).
        val isMain = runCatching { BlackBoxCore.get().isMainProcess() }.getOrDefault(true)
        if (isMain) {
            ai.antigem.box.mcp.companion.BoxCompanionPrefs.init(this)
            BoxMcpToolRouter.backend = HostMcpBackend(this)
            val diag = LSPlantEngine.init()
            XposedLogBus.info(
                TAG,
                "Host startup LSPlant init=${diag.initialized} (Android ${diag.androidVersion} API ${diag.sdkInt}, " +
                    "ABI=${diag.primaryAbi}, symbols=${diag.resolvedSymbolCount}, inlineHooks=${diag.inlineHookCount}, " +
                    "${diag.initTimeMs}ms) · Bcore + MCP backend ready"
            )
        }
    }

    private fun bindBlackKeepAlive() {
        runCatching {
            val intent = android.content.Intent(this, top.niunaijun.blackbox.core.system.DaemonService::class.java)
            bindService(
                intent,
                blackKeepAliveConnection,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT,
            )
        }.onFailure {
            Log.w(TAG, "bindBlackKeepAlive failed: ${it.message}")
        }
    }

    private val blackKeepAliveConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
            Log.d(TAG, "Bound to :black keep-alive service")
        }

        override fun onServiceDisconnected(name: android.content.ComponentName?) {
            Log.w(TAG, ":black keep-alive service disconnected; rebinding")
            bindBlackKeepAlive()
        }
    }

    private fun createClientConfig(ctx: Context): ClientConfiguration = object : ClientConfiguration() {
        override fun getHostPackageName(): String = ctx.packageName

        override fun isHideRoot(): Boolean = BoxSettings.isHideRoot(ctx)

        override fun isDisableFlagSecure(): Boolean = BoxSettings.isDisableFlagSecure(ctx)

        override fun isEnableDaemonService(): Boolean = BoxSettings.isDaemonEnabled(ctx)

        override fun isUseVpnNetwork(): Boolean = false

        override fun getLogSenderChatId(): String = ""

        override fun requestInstallPackage(file: File?, userId: Int): Boolean = false
    }

    private fun registerVirtualLifecycleCallbacks() {
        BlackBoxCore.get().addAppLifecycleCallback(object : AppLifecycleCallback() {
            override fun beforeCreateApplication(
                packageName: String?,
                processName: String?,
                context: Context?,
                userId: Int,
            ) {
                val pkg = packageName ?: return
                val proc = processName ?: pkg
                val guestCtx = context ?: return

                // 1. Apply per-space device identity & Build/native property spoofing
                runCatching { DeviceSpoofManager.applyToCurrentProcess(userId) }
                    .onFailure { Log.w(TAG, "DeviceSpoofManager apply failed for $pkg (space $userId)", it) }

                // 2. Boot LSPlant + scoped Dual Xposed (API 82 & API 102) BEFORE guest Application.onCreate()
                runCatching {
                    val hostCtx = BlackBoxCore.getContext() ?: appBaseContext ?: guestCtx
                    VirtualXposedClient.attachForVirtualApp(
                        hostContext = hostCtx,
                        guestContext = guestCtx,
                        packageName = pkg,
                        processName = proc,
                        spaceId = userId,
                    )
                    // 3. Register in-process isolated MCP automation channel for this cloned app
                    InProcessAutomationAgent.attach(
                        hostContext = hostCtx,
                        guestContext = guestCtx,
                        pkg = pkg,
                        proc = proc,
                        userId = userId,
                    )
                }.onFailure {
                    Log.e(TAG, "VirtualXposed/Automation attach failed for $pkg (space $userId)", it)
                }
            }

            override fun beforeApplicationOnCreate(
                packageName: String?,
                processName: String?,
                application: Application?,
                userId: Int,
            ) {
                if (application != null) {
                    runCatching { InProcessAutomationAgent.bindApplication(application) }
                        .onFailure { Log.w(TAG, "InProcessAutomationAgent.bindApplication failed", it) }
                }
            }
        })
    }

    companion object {
        private const val TAG = "BoxApplication"
        @Volatile private var appBaseContext: Context? = null
    }
}

object BoxSettings {
    private const val PREFS = "antigem_box_core_prefs"
    private const val KEY_HIDE_ROOT = "hide_root"
    private const val KEY_DISABLE_FLAG_SECURE = "disable_flag_secure"
    private const val KEY_DAEMON = "daemon_service"

    @Suppress("DEPRECATION")
    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE or Context.MODE_MULTI_PROCESS)

    fun isHideRoot(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_HIDE_ROOT, false)
    fun setHideRoot(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_HIDE_ROOT, on).commit()
    }

    fun isDisableFlagSecure(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_DISABLE_FLAG_SECURE, true)
    fun setDisableFlagSecure(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_DISABLE_FLAG_SECURE, on).commit()
    }

    fun isDaemonEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_DAEMON, false)
    fun setDaemonEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_DAEMON, on).commit()
    }
}
