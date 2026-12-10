package ai.antigem.box.ui

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.box.BoxViewModel
import ai.antigem.box.BuildConfig
import ai.antigem.box.data.ClonedAppInfo
import ai.antigem.box.data.VirtualSpaceInfo
import ai.antigem.box.lsplant.LSPlantDiagnostics
import ai.antigem.box.selftest.SelfTestResult
import ai.antigem.box.ui.theme.BoxAccent
import ai.antigem.box.ui.theme.BoxAccentSecondary
import ai.antigem.box.ui.theme.BoxBackground
import ai.antigem.box.ui.theme.BoxError
import ai.antigem.box.ui.theme.BoxOutline
import ai.antigem.box.ui.theme.BoxSuccess
import ai.antigem.box.ui.theme.BoxSurface
import ai.antigem.box.ui.theme.BoxSurfaceVariant
import ai.antigem.box.ui.theme.BoxWarning
import ai.antigem.box.xposed.XposedLogEntry
import ai.antigem.box.xposed.manager.ModuleScopeConfig
import ai.antigem.box.xposed.manager.ScopeTarget
import ai.antigem.box.xposed.manager.XposedApiKind
import ai.antigem.box.xposed.manager.XposedModuleInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class BoxTab(val label: String, val icon: ImageVector) {
    SPACES("Spaces", Icons.Outlined.Apps),
    XPOSED("Xposed", Icons.Outlined.Extension),
    DIAGNOSTICS("Engine", Icons.Outlined.BugReport),
    MCP("MCP", Icons.Outlined.Hub),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AntiGemBoxApp(viewModel: BoxViewModel) {
    var activeTab by rememberSaveable { mutableStateOf(BoxTab.SPACES) }

    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    val selfTests by viewModel.selfTests.collectAsStateWithLifecycle()
    val runningTests by viewModel.runningTests.collectAsStateWithLifecycle()
    val modules by viewModel.modules.collectAsStateWithLifecycle()
    val scanningModules by viewModel.scanningModules.collectAsStateWithLifecycle()
    val xposedEnabled by viewModel.xposedEnabled.collectAsStateWithLifecycle()
    val builtinTraceEnabled by viewModel.builtinTraceEnabled.collectAsStateWithLifecycle()
    val scopeConfigs by viewModel.scopeConfigs.collectAsStateWithLifecycle()
    val runtimeStatuses by viewModel.runtimeHookStatuses.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val spaces by viewModel.spaces.collectAsStateWithLifecycle()
    val selectedSpaceId by viewModel.selectedSpaceId.collectAsStateWithLifecycle()
    val clonedApps by viewModel.clonedApps.collectAsStateWithLifecycle()
    val loadingApps by viewModel.loadingApps.collectAsStateWithLifecycle()
    val hostApps by viewModel.hostApps.collectAsStateWithLifecycle()
    val loadingHostApps by viewModel.loadingHostApps.collectAsStateWithLifecycle()
    val busyMessage by viewModel.busyMessage.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val deviceProfile by viewModel.deviceProfile.collectAsStateWithLifecycle()
    val hideRoot by viewModel.hideRoot.collectAsStateWithLifecycle()
    val disableFlagSecure by viewModel.disableFlagSecure.collectAsStateWithLifecycle()
    val hookStats by viewModel.hookStats.collectAsStateWithLifecycle()
    val mcpState by viewModel.mcpState.collectAsStateWithLifecycle()
    val companionBridgeEnabled by viewModel.companionBridgeEnabled.collectAsStateWithLifecycle()
    val activeAppChannels by viewModel.activeAppChannels.collectAsStateWithLifecycle()
    val mcpCallLogs by viewModel.mcpCallLogs.collectAsStateWithLifecycle()
    val inspectedUiTree by viewModel.inspectedUiTreeJson.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = BoxBackground,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = BoxBackground,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (diagnostics.initialized) BoxSuccess else BoxError)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "AntiGem Box",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 18.sp,
                            )
                            Text(
                                text = "Bcore + LSPlant + Dual Xposed + MCP · v${BuildConfig.VERSION_NAME}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    when (activeTab) {
                        BoxTab.SPACES -> IconButton(onClick = { viewModel.refreshSpacesAndApps() }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Refresh spaces")
                        }
                        BoxTab.XPOSED -> IconButton(onClick = { viewModel.scanXposedModules() }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Rescan modules")
                        }
                        BoxTab.DIAGNOSTICS -> IconButton(onClick = { viewModel.refreshDiagnostics() }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Refresh telemetry")
                        }
                        BoxTab.MCP -> {}
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = BoxSurface) {
                BoxTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label, fontSize = 11.sp) },
                    )
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (activeTab) {
                BoxTab.SPACES -> SpacesTabScreen(
                    spaces = spaces,
                    selectedSpaceId = selectedSpaceId,
                    clonedApps = clonedApps,
                    loadingApps = loadingApps,
                    hostApps = hostApps,
                    loadingHostApps = loadingHostApps,
                    busyMessage = busyMessage,
                    statusBanner = statusBanner,
                    deviceProfile = deviceProfile,
                    hideRoot = hideRoot,
                    disableFlagSecure = disableFlagSecure,
                    runtimeStatuses = runtimeStatuses,
                    onDismissBanner = viewModel::dismissBanner,
                    onSelectSpace = viewModel::selectSpace,
                    onCreateSpace = viewModel::createSpace,
                    onDeleteSpace = viewModel::deleteSpace,
                    onOpenClonePicker = viewModel::loadHostAppsForCloning,
                    onCloneHostApp = viewModel::cloneInstalledApp,
                    onImportApkUri = viewModel::importApkUri,
                    onLaunchApp = viewModel::launchClonedApp,
                    onStopApp = viewModel::stopClonedApp,
                    onClearAppData = viewModel::clearClonedAppData,
                    onRemoveApp = viewModel::uninstallClonedApp,
                    onToggleGms = viewModel::toggleGms,
                    onSaveSpoof = viewModel::saveDeviceProfile,
                    onSamsungPreset = viewModel::applySamsungPreset,
                    onResetSpoof = viewModel::resetDeviceProfile,
                    onRandomAndroidId = viewModel::generateRandomAndroidId,
                    onToggleHideRoot = viewModel::setHideRoot,
                    onToggleDisableFlagSecure = viewModel::setDisableFlagSecure,
                )

                BoxTab.XPOSED -> XposedScreen(
                    diagnostics = diagnostics,
                    xposedEnabled = xposedEnabled,
                    builtinTraceEnabled = builtinTraceEnabled,
                    modules = modules,
                    scanning = scanningModules,
                    scopeConfigs = scopeConfigs,
                    spaces = spaces,
                    selectedSpaceId = selectedSpaceId,
                    clonedApps = clonedApps,
                    onSelectSpace = viewModel::selectSpace,
                    onSetXposedEnabled = viewModel::setXposedEnabled,
                    onSetBuiltinTraceEnabled = viewModel::setBuiltinTraceEnabled,
                    onRescan = viewModel::scanXposedModules,
                    onToggleEnabled = viewModel::setModuleEnabled,
                    onToggleScope = viewModel::toggleModuleScope,
                )

                BoxTab.DIAGNOSTICS -> DiagnosticsScreen(
                    diagnostics = diagnostics,
                    selfTests = selfTests,
                    runningTests = runningTests,
                    hookStats = hookStats,
                    logs = logs,
                    onRunTests = viewModel::runSelfTests,
                    onClearLogs = viewModel::clearLogs,
                )

                BoxTab.MCP -> McpTabScreen(
                    serverState = mcpState,
                    companionBridgeEnabled = companionBridgeEnabled,
                    activeChannels = activeAppChannels,
                    callLogs = mcpCallLogs,
                    inspectedJson = inspectedUiTree,
                    onToggleCompanionBridge = viewModel::setCompanionBridgeEnabled,
                    onStartServer = viewModel::startMcpServer,
                    onStopServer = viewModel::stopMcpServer,
                    onInspectChannel = viewModel::inspectActiveChannel,
                    onDismissInspect = viewModel::dismissInspectedUiTree,
                    onClearCallLogs = viewModel::clearMcpCallLogs,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsScreen(
    diagnostics: LSPlantDiagnostics,
    selfTests: List<SelfTestResult>,
    runningTests: Boolean,
    hookStats: Pair<Int, Long>,
    logs: List<XposedLogEntry>,
    onRunTests: () -> Unit,
    onClearLogs: () -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            EngineTelemetryCard(diagnostics = diagnostics, hookStats = hookStats)
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ART Hooking Verification Suite",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    )
                    Text(
                        text = "Tests LSPlant, Xposed API 82, libxposed API 102, dual coexistence & Android framework hooks",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Button(
                    onClick = onRunTests,
                    enabled = !runningTests,
                    colors = ButtonDefaults.buttonColors(containerColor = BoxAccent),
                ) {
                    if (runningTests) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color(0xFF042F2E),
                        )
                    } else {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (runningTests) "Running" else "Run 6 Tests")
                }
            }
        }

        if (selfTests.isNotEmpty()) {
            val passCount = selfTests.count { it.passed }
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (passCount == selfTests.size) BoxSuccess.copy(alpha = 0.14f) else BoxError.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, if (passCount == selfTests.size) BoxSuccess.copy(alpha = 0.4f) else BoxError.copy(alpha = 0.4f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (passCount == selfTests.size) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = if (passCount == selfTests.size) BoxSuccess else BoxError,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "Verification Result: $passCount / ${selfTests.size} passed",
                            fontWeight = FontWeight.SemiBold,
                            color = if (passCount == selfTests.size) BoxSuccess else BoxError,
                        )
                    }
                }
            }

            items(selfTests, key = { it.id }) { res ->
                TestResultCard(res)
            }
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Live Host & Cloned-App Logs (${logs.size})",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                IconButton(onClick = onClearLogs) {
                    Icon(Icons.Outlined.DeleteSweep, contentDescription = "Clear logs")
                }
            }
        }

        if (logs.isEmpty()) {
            item {
                Text(
                    text = "No log entries yet.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
        } else {
            items(logs.asReversed().take(100), key = { it.id }) { entry ->
                LogRow(entry)
            }
        }
    }
}

@Composable
private fun EngineTelemetryCard(
    diagnostics: LSPlantDiagnostics,
    hookStats: Pair<Int, Long>,
) {
    val statusColor = if (diagnostics.initialized) BoxSuccess else BoxError
    Card(
        colors = CardDefaults.cardColors(containerColor = BoxSurface),
        border = BorderStroke(1.dp, BoxOutline),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Shield, contentDescription = null, tint = statusColor)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "LSPlant + Bcore Engine",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                    )
                }
                StatusBadge(
                    text = if (diagnostics.initialized) "ACTIVE" else "FAILED",
                    color = statusColor,
                )
            }

            Text(
                text = diagnostics.message,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile("Android", "${diagnostics.androidVersion} (API ${diagnostics.sdkInt})", Modifier.weight(1f))
                MetricTile("ABI", diagnostics.primaryAbi, Modifier.weight(1f))
                MetricTile("Init Time", "${diagnostics.initTimeMs} ms", Modifier.weight(1f))
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile("HiddenAPI", if (diagnostics.hiddenApiBypassed) "Bypassed" else "Blocked", Modifier.weight(1f))
                MetricTile("ART Syms", "${diagnostics.resolvedSymbolCount}", Modifier.weight(1f))
                MetricTile("Inline Hooks", "${diagnostics.inlineHookCount}", Modifier.weight(1f))
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricTile("ShadowHook", if (diagnostics.shadowHookErrno == 0) "OK (0)" else "err=${diagnostics.shadowHookErrno}", Modifier.weight(1f))
                MetricTile("Active Hooks", "${hookStats.first}", Modifier.weight(1f))
                MetricTile("Dispatches", "${hookStats.second}", Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = BoxSurfaceVariant,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TestResultCard(res: SelfTestResult) {
    val accent = if (res.passed) BoxSuccess else BoxError
    Card(
        colors = CardDefaults.cardColors(containerColor = BoxSurface),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = if (res.passed) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "#${res.id} ${res.name}",
                        fontWeight = FontWeight.Medium,
                        fontSize = 13.sp,
                    )
                }
                StatusBadge("${res.category} · ${res.durationMs}ms", accent)
            }
            Text(
                text = res.detail,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LogRow(entry: XposedLogEntry) {
    val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(entry.timestampMs))
    val levelColor = when (entry.level) {
        Log.ERROR, Log.ASSERT -> BoxError
        Log.WARN -> BoxWarning
        else -> BoxAccent
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = BoxSurface,
        border = BorderStroke(1.dp, BoxOutline.copy(alpha = 0.6f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(time, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(entry.tag, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = levelColor)
            }
            Text(
                text = entry.message,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun XposedScreen(
    diagnostics: LSPlantDiagnostics,
    xposedEnabled: Boolean,
    builtinTraceEnabled: Boolean,
    modules: List<XposedModuleInfo>,
    scanning: Boolean,
    scopeConfigs: Map<String, ModuleScopeConfig>,
    spaces: List<VirtualSpaceInfo>,
    selectedSpaceId: Int,
    clonedApps: List<ClonedAppInfo>,
    onSelectSpace: (Int) -> Unit,
    onSetXposedEnabled: (Boolean) -> Unit,
    onSetBuiltinTraceEnabled: (Boolean) -> Unit,
    onRescan: () -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onToggleScope: (String, Int, String) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = BoxSurface),
                border = BorderStroke(1.dp, BoxOutline),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Virtual Xposed (LSPlant)", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        StatusBadge(
                            text = if (diagnostics.initialized) "API 82 + 102" else "INIT FAILED",
                            color = if (diagnostics.initialized) BoxSuccess else BoxError,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Enable Xposed in Cloned Apps", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("Injects LSPlant + scoped modules before guest Application.onCreate()", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = xposedEnabled, onCheckedChange = onSetXposedEnabled)
                    }

                    HorizontalDivider(color = BoxOutline)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Built-in LSPlant Activity Trace Hook", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text("Hooks Activity.onResume in every cloned app & streams logs to Engine tab", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = builtinTraceEnabled, onCheckedChange = onSetBuiltinTraceEnabled, enabled = xposedEnabled)
                    }
                }
            }
        }

        if (spaces.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Scope Space:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    spaces.forEach { space ->
                        FilterChip(
                            selected = space.id == selectedSpaceId,
                            onClick = { onSelectSpace(space.id) },
                            label = { Text("Space ${space.id}") },
                        )
                    }
                }
            }
        }

        if (scanning) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = BoxAccent)
                }
            }
        } else if (modules.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = BoxSurface),
                    border = BorderStroke(1.dp, BoxOutline),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Outlined.Extension, contentDescription = null, tint = BoxAccentSecondary, modifier = Modifier.size(36.dp))
                        Text("No Third-Party Xposed Modules Found", fontWeight = FontWeight.Medium)
                        Text(
                            text = "Install any Legacy Xposed (API 82) or Modern libxposed (API 100–102) APK on your phone and tap Rescan. Meanwhile, the Built-in Activity Trace Hook above works immediately on every cloned app.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(onClick = onRescan) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Rescan Device")
                        }
                    }
                }
            }
        } else {
            items(modules, key = { it.packageName }) { mod ->
                val cfg = scopeConfigs[mod.packageName] ?: ModuleScopeConfig()
                XposedModuleCard(
                    module = mod,
                    config = cfg,
                    selectedSpaceId = selectedSpaceId,
                    clonedApps = clonedApps,
                    onToggleEnabled = { onToggleEnabled(mod.packageName, it) },
                    onToggleScope = { spaceId, pkg -> onToggleScope(mod.packageName, spaceId, pkg) },
                )
            }
        }
    }
}

@Composable
private fun XposedModuleCard(
    module: XposedModuleInfo,
    config: ModuleScopeConfig,
    selectedSpaceId: Int,
    clonedApps: List<ClonedAppInfo>,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleScope: (Int, String) -> Unit,
) {
    val badgeColor = when (module.apiKind) {
        XposedApiKind.MODERN_LIBXPOSED -> BoxAccent
        XposedApiKind.HYBRID -> BoxAccentSecondary
        XposedApiKind.LEGACY_82 -> BoxWarning
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = BoxSurface),
        border = BorderStroke(1.dp, if (config.enabled) badgeColor.copy(alpha = 0.5f) else BoxOutline),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(module.label, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(
                        text = "${module.packageName} · v${module.versionName}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = config.enabled, onCheckedChange = onToggleEnabled)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusBadge(module.apiKind.label, badgeColor)
                StatusBadge("minAPI ${module.minApi}", MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (module.description.isNotBlank()) {
                Text(module.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (config.enabled) {
                Text("Scope in Space $selectedSpaceId (cloned apps):", fontSize = 11.sp, color = BoxAccent)
                if (clonedApps.isEmpty()) {
                    Text(
                        text = "Clone an app into Space $selectedSpaceId first to scope this module.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        clonedApps.forEach { app ->
                            val selected = ScopeTarget(selectedSpaceId, app.packageName) in config.targets
                            FilterChip(
                                selected = selected,
                                onClick = { onToggleScope(selectedSpaceId, app.packageName) },
                                label = { Text(app.label, fontSize = 11.sp) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.4f)),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
