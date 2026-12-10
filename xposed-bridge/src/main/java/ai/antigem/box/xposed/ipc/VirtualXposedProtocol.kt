package ai.antigem.box.xposed.ipc

import ai.antigem.box.xposed.manager.XposedApiKind
import ai.antigem.box.xposed.manager.XposedModuleInfo
import kotlinx.serialization.Serializable

@Serializable
data class ActiveModuleSpec(
    val packageName: String,
    val label: String,
    val apkPath: String,
    val apiKind: XposedApiKind,
    val legacyInitClasses: List<String>,
    val modernInitClasses: List<String>,
) {
    fun toModuleInfo(): XposedModuleInfo = XposedModuleInfo(
        packageName = packageName,
        label = label,
        versionName = "",
        apkPath = apkPath,
        apiKind = apiKind,
        minApi = "",
        targetApi = "",
        description = "",
        legacyInitClasses = legacyInitClasses,
        modernInitClasses = modernInitClasses,
        suggestedScope = emptyList(),
    )
}

@Serializable
data class VirtualProcessHookStatus(
    val spaceId: Int,
    val packageName: String,
    val processName: String,
    val lsplantOk: Boolean,
    val loadedModules: List<String>,
    val builtinTraceActive: Boolean,
    val detail: String,
    val updatedAtMs: Long,
)

object BoxXposedIpc {
    const val METHOD_GET_ACTIVE_MODULES = "get_active_modules"
    const val METHOD_PUSH_LOG = "push_log"
    const val METHOD_REPORT_STATUS = "report_status"
    const val METHOD_GET_MODULE_PREFS = "get_module_prefs"
    const val METHOD_SET_MODULE_PREFS = "set_module_prefs"

    const val EXTRA_SPACE_ID = "space_id"
    const val EXTRA_TARGET_PKG = "target_pkg"
    const val EXTRA_PROCESS_NAME = "process_name"
    const val EXTRA_XPOSED_ENABLED = "xposed_enabled"
    const val EXTRA_BUILTIN_TRACE = "builtin_trace"
    const val EXTRA_MODULES_JSON = "modules_json"

    const val EXTRA_LOG_LEVEL = "log_level"
    const val EXTRA_LOG_TAG = "log_tag"
    const val EXTRA_LOG_MSG = "log_msg"

    const val EXTRA_LSPLANT_OK = "lsplant_ok"
    const val EXTRA_LOADED_MODULES = "loaded_modules"
    const val EXTRA_DETAIL = "detail"

    const val EXTRA_MODULE_PKG = "module_pkg"
    const val EXTRA_PREF_NAME = "pref_name"
    const val EXTRA_PREFS_JSON = "prefs_json"
    const val EXTRA_PREF_VERSION = "pref_version"

    fun authority(hostPackageName: String): String = "$hostPackageName.xposed.bridge"
}
