package ai.antigem.box.mcp.companion

import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import ai.antigem.box.mcp.server.BoxMcpHttpServer
import ai.antigem.box.mcp.server.BoxMcpToolRouter
import ai.antigem.box.xposed.XposedLogBus
import org.json.JSONObject
import java.security.SecureRandom

/**
 * Exported standalone companion Binder service allowing the main AntiGem app
 * (`ai.antigem` / `ai.antidev`) to securely wake AntiGem Box and obtain an ephemeral
 * localhost MCP endpoint (`127.0.0.1:<port>/mcp` + 256-bit Bearer token).
 *
 * Keeps zero `sharedUserId` and enforces:
 * 1. Kernel-verified caller package (`ai.antigem` or `ai.antidev`).
 * 2. Signing certificate match on non-debug builds.
 * 3. Explicit user opt-in switch (`BoxCompanionPrefs.isBridgeEnabled`).
 */
class BoxCompanionService : Service() {

    private val random = SecureRandom()

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(BoxCompanionProtocol.INTERFACE_DESCRIPTOR)
                return true
            }
            if (code !in BoxCompanionProtocol.TX_PING..BoxCompanionProtocol.TX_DISCONNECT) {
                return super.onTransact(code, data, reply, flags)
            }
            data.enforceInterface(BoxCompanionProtocol.INTERFACE_DESCRIPTOR)
            val callerUid = Binder.getCallingUid()
            val response = handleCall(code, callerUid)
            reply?.writeNoException()
            reply?.writeString(response.toString())
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        BoxMcpHttpServer.stopIfStartedByCompanion()
        return false
    }

    override fun onDestroy() {
        BoxMcpHttpServer.stopIfStartedByCompanion()
        super.onDestroy()
    }

    private fun handleCall(code: Int, callerUid: Int): JSONObject {
        val callerPkg = verifyCaller(callerUid)
        if (callerPkg == null) {
            Log.w(TAG, "Rejected unauthorized companion binder call from uid=$callerUid")
            XposedLogBus.warn(TAG, "Blocked unauthorized companion bridge call (uid=$callerUid)")
            return JSONObject().apply {
                put("ok", false)
                put("allowed", false)
                put("error", "Unauthorized caller")
            }
        }

        val bridgeEnabled = BoxCompanionPrefs.isBridgeEnabled(this)
        val state = BoxMcpHttpServer.state.value
        val toolsCount = BoxMcpToolRouter.toolsSchema().length()

        return when (code) {
            BoxCompanionProtocol.TX_PING -> {
                val backend = BoxMcpToolRouter.backend
                val spacesArr = runCatching { backend?.listSpaces() }.getOrNull()
                val spacesCount = spacesArr?.length() ?: 0
                val statusJson = runCatching { backend?.getBoxStatus() }.getOrNull()
                val clonedApps = org.json.JSONArray()
                if (spacesArr != null && backend != null) {
                    for (i in 0 until spacesArr.length()) {
                        val sp = spacesArr.optJSONObject(i) ?: continue
                        val sid = sp.optInt("id", i)
                        val apps = runCatching { backend.listClonedApps(sid) }.getOrNull() ?: continue
                        for (j in 0 until apps.length()) {
                            val app = apps.optJSONObject(j) ?: continue
                            clonedApps.put(
                                JSONObject().apply {
                                    put("space_id", sid)
                                    put("package", app.optString("package"))
                                    put("name", app.optString("name", app.optString("package")))
                                },
                            )
                        }
                    }
                }
                JSONObject().apply {
                    put("ok", true)
                    put("allowed", bridgeEnabled)
                    put("enabled", bridgeEnabled)
                    put("caller_pkg", callerPkg)
                    put("version", BoxMcpToolRouter.SERVER_VERSION)
                    put("protocol", BoxMcpToolRouter.PROTOCOL_VERSION)
                    put("tools_count", toolsCount)
                    put("spaces_count", spacesCount)
                    put("cloned_apps", clonedApps)
                    put("server_running", state.running)
                    put("port", state.port)
                    put("lsplant_active", statusJson?.optJSONObject("lsplant")?.optBoolean("initialized", false) ?: false)
                }
            }

            BoxCompanionProtocol.TX_ENSURE_MCP -> {
                if (!bridgeEnabled) {
                    return JSONObject().apply {
                        put("ok", false)
                        put("allowed", false)
                        put("enabled", false)
                        put("error", "AntiGem Companion Bridge is disabled inside AntiGem Box (open AntiGem Box → MCP tab to enable it).")
                    }
                }
                val current = BoxMcpHttpServer.state.value
                val started = if (current.running) {
                    BoxMcpHttpServer.setCompanionClient(callerPkg)
                    true
                } else {
                    val token = generateEphemeralToken()
                    BoxMcpHttpServer.start(
                        port = BoxMcpHttpServer.DEFAULT_PORT,
                        lanMode = false,
                        authToken = token,
                        startedByCompanion = true,
                        companionClient = callerPkg,
                        allowPortFallback = true,
                    )
                }
                val updated = BoxMcpHttpServer.state.value
                if (!started || !updated.running) {
                    JSONObject().apply {
                        put("ok", false)
                        put("allowed", true)
                        put("error", updated.lastError ?: "Failed to start Box MCP HTTP server")
                    }
                } else {
                    XposedLogBus.info(TAG, "Companion handshake approved for $callerPkg -> 127.0.0.1:${updated.port}")
                    JSONObject().apply {
                        put("ok", true)
                        put("allowed", true)
                        put("caller_pkg", callerPkg)
                        put("port", updated.port)
                        put("token", updated.authToken)
                        put("version", BoxMcpToolRouter.SERVER_VERSION)
                        put("tools_count", toolsCount)
                        put("started_by_companion", updated.startedByCompanion)
                    }
                }
            }

            BoxCompanionProtocol.TX_DISCONNECT -> {
                BoxMcpHttpServer.stopIfStartedByCompanion()
                XposedLogBus.info(TAG, "Companion bridge disconnected by $callerPkg")
                JSONObject().apply {
                    put("ok", true)
                    put("disconnected", true)
                }
            }

            else -> JSONObject().apply {
                put("ok", false)
                put("error", "Unknown companion transaction $code")
            }
        }
    }

    private fun verifyCaller(callerUid: Int): String? {
        val pkgs = runCatching { packageManager.getPackagesForUid(callerUid) }.getOrNull() ?: return null
        val matched = pkgs.firstOrNull { it in BoxCompanionProtocol.ALLOWED_CALLER_PACKAGES } ?: return null
        val isSelfDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!isSelfDebuggable) {
            val sigCheck = runCatching {
                packageManager.checkSignatures(packageName, matched)
            }.getOrDefault(PackageManager.SIGNATURE_NO_MATCH)
            if (sigCheck != PackageManager.SIGNATURE_MATCH) {
                Log.w(TAG, "Signature mismatch for release companion caller $matched (code=$sigCheck)")
                return null
            }
        }
        return matched
    }

    private fun generateEphemeralToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "BoxCompanionSvc"
    }
}
