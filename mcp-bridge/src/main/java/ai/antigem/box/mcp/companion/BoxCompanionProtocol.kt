package ai.antigem.box.mcp.companion

import android.os.IBinder

/**
 * Binder IPC contract between standalone `ai.antigem.box` and the main AntiGem app
 * (`ai.antigem` / `ai.antidev`).
 *
 * Security model:
 * - Zero `sharedUserId`: the two apps remain strictly isolated Linux UIDs.
 * - `BoxCompanionService` validates `Binder.getCallingUid()` against allowed AntiGem packages
 *   (and checks signing certificate match on release builds) + checks the user's opt-in switch.
 * - On handshake (`TX_ENSURE_MCP`), Box binds its MCP HTTP server to `127.0.0.1` with a fresh
 *   256-bit ephemeral Bearer token and returns `(port, token)` solely to the verified caller.
 */
object BoxCompanionProtocol {
    const val ACTION_COMPANION_BRIDGE = "ai.antigem.box.action.COMPANION_BRIDGE"
    const val INTERFACE_DESCRIPTOR = "ai.antigem.box.IBoxCompanion"

    /** Returns live status JSON without starting the HTTP server. */
    const val TX_PING = IBinder.FIRST_CALL_TRANSACTION + 1

    /** Ensures localhost MCP server is up with an ephemeral Bearer token and returns `{ok, port, token, ...}`. */
    const val TX_ENSURE_MCP = IBinder.FIRST_CALL_TRANSACTION + 2

    /** Notifies Box that AntiGem disabled the bridge; stops server only if started by companion. */
    const val TX_DISCONNECT = IBinder.FIRST_CALL_TRANSACTION + 3

    val ALLOWED_CALLER_PACKAGES = setOf(
        "ai.antigem",
        "ai.antidev",
    )
}
