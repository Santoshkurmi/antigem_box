package ai.antigem.box.mcp.automation

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import ai.antigem.box.xposed.XposedLogBus

/**
 * Host-process non-exported ContentProvider accepting in-process automation Binder registrations
 * from cloned virtual app processes (`:p0..:p49`).
 */
class BoxAutomationProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val data = extras ?: return Bundle()
        when (method) {
            AutomationProtocol.METHOD_REGISTER_CHANNEL -> {
                val spaceId = data.getInt(AutomationProtocol.EXTRA_SPACE_ID, 0)
                val pkg = data.getString(AutomationProtocol.EXTRA_PACKAGE).orEmpty()
                val proc = data.getString(AutomationProtocol.EXTRA_PROCESS).orEmpty()
                val pid = data.getInt(AutomationProtocol.EXTRA_PID, -1)
                val binder = data.getBinder(AutomationProtocol.EXTRA_CHANNEL)
                if (pkg.isNotEmpty() && binder != null) {
                    AutomationChannelRegistry.register(spaceId, pkg, proc, pid, binder)
                    XposedLogBus.info("McpChannel", "Registered in-process automation channel for [S$spaceId:$pkg] (pid=$pid)")
                }
            }

            AutomationProtocol.METHOD_NOTIFY_RESUMED -> {
                val spaceId = data.getInt(AutomationProtocol.EXTRA_SPACE_ID, 0)
                val pkg = data.getString(AutomationProtocol.EXTRA_PACKAGE).orEmpty()
                val act = data.getString(AutomationProtocol.EXTRA_ACTIVITY).orEmpty()
                val proc = data.getString(AutomationProtocol.EXTRA_PROCESS).orEmpty()
                val pid = data.getInt(AutomationProtocol.EXTRA_PID, -1)
                val binder = data.getBinder(AutomationProtocol.EXTRA_CHANNEL)
                if (pkg.isNotEmpty()) {
                    AutomationChannelRegistry.markResumed(spaceId, pkg, act, proc, pid, binder)
                }
            }
        }
        return Bundle()
    }

    override fun query(u: Uri, p: Array<out String>?, s: String?, sa: Array<out String>?, so: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
