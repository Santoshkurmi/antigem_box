package ai.antigem.box.mcp.server

import org.json.JSONArray
import org.json.JSONObject

/**
 * Host container & Xposed operations exposed to [BoxMcpToolRouter].
 * Implemented by `:app` on top of `VirtualBoxRepository`, `XposedScopeStore`, and `BoxSelfTestSuite`.
 */
interface BoxMcpBackend {
    fun getBoxStatus(): JSONObject
    fun runSelfTests(): JSONObject
    fun listSpaces(): JSONArray
    fun createSpace(): JSONObject
    fun deleteSpace(spaceId: Int): JSONObject
    fun listHostApps(filter: String, includeSystem: Boolean): JSONArray
    fun cloneHostApp(packageName: String, spaceId: Int): JSONObject
    fun installApkPath(path: String, spaceId: Int): JSONObject
    fun listClonedApps(spaceId: Int): JSONArray
    fun launchApp(packageName: String, spaceId: Int): JSONObject
    fun stopApp(packageName: String, spaceId: Int): JSONObject
    fun uninstallApp(packageName: String, spaceId: Int): JSONObject
    fun listXposedModules(): JSONArray
    fun setXposedConfig(args: JSONObject): JSONObject
    fun getXposedPrefs(modulePackage: String, prefName: String): JSONObject
    fun setXposedPrefs(modulePackage: String, prefName: String, values: JSONObject, merge: Boolean): JSONObject
    fun getXposedLogs(tagFilter: String, limit: Int): JSONArray
    fun getOrSetDeviceProfile(args: JSONObject): JSONObject
    fun pushMedia(args: JSONObject): JSONObject
    fun listMedia(spaceId: Int): JSONObject
}
