package ai.antigem.box.xposed.manager

import kotlinx.serialization.Serializable

enum class XposedApiKind(val label: String) {
    LEGACY_82("Xposed API 82"),
    MODERN_LIBXPOSED("libxposed API 100+"),
    HYBRID("Hybrid (API 82 + 100+)"),
}

@Serializable
data class ScopeTarget(
    val spaceId: Int,
    val packageName: String,
)

@Serializable
data class ModuleScopeConfig(
    val enabled: Boolean = false,
    val targets: List<ScopeTarget> = emptyList(),
)

data class XposedModuleInfo(
    val packageName: String,
    val label: String,
    val versionName: String,
    val apkPath: String,
    val apiKind: XposedApiKind,
    val minApi: String,
    val targetApi: String,
    val description: String,
    val legacyInitClasses: List<String>,
    val modernInitClasses: List<String>,
    val suggestedScope: List<String>,
)
