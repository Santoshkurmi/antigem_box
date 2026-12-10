package ai.antigem.box

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.antigem.box.data.ClonedAppInfo
import ai.antigem.box.data.DeviceProfileUi
import ai.antigem.box.data.HostAppInfo
import ai.antigem.box.data.VirtualBoxRepository
import ai.antigem.box.data.VirtualSpaceInfo
import ai.antigem.box.lsplant.LSPlantDiagnostics
import ai.antigem.box.lsplant.LSPlantEngine
import ai.antigem.box.mcp.automation.ActiveAppChannel
import ai.antigem.box.mcp.automation.AutomationChannelClient
import ai.antigem.box.mcp.automation.AutomationChannelRegistry
import ai.antigem.box.mcp.automation.AutomationProtocol
import ai.antigem.box.mcp.companion.BoxCompanionPrefs
import ai.antigem.box.mcp.server.BoxMcpHttpServer
import ai.antigem.box.mcp.server.BoxMcpService
import ai.antigem.box.mcp.server.BoxMcpToolRouter
import ai.antigem.box.mcp.server.McpCallLog
import ai.antigem.box.mcp.server.McpServerState
import ai.antigem.box.selftest.BoxSelfTestSuite
import ai.antigem.box.selftest.SelfTestResult
import ai.antigem.box.xposed.UnifiedHookRegistry
import ai.antigem.box.xposed.XposedLogBus
import ai.antigem.box.xposed.XposedLogEntry
import ai.antigem.box.xposed.ipc.BoxXposedBridgeProvider
import ai.antigem.box.xposed.ipc.VirtualProcessHookStatus
import ai.antigem.box.xposed.manager.ModuleScopeConfig
import ai.antigem.box.xposed.manager.ScopeTarget
import ai.antigem.box.xposed.manager.XposedModuleInfo
import ai.antigem.box.xposed.manager.XposedModuleScanner
import ai.antigem.box.xposed.manager.XposedScopeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BoxViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val repo = VirtualBoxRepository(appContext)
    private val scopeStore = XposedScopeStore(appContext)

    private val _diagnostics = MutableStateFlow(LSPlantEngine.diagnostics())
    val diagnostics: StateFlow<LSPlantDiagnostics> = _diagnostics.asStateFlow()

    private val _selfTests = MutableStateFlow<List<SelfTestResult>>(emptyList())
    val selfTests: StateFlow<List<SelfTestResult>> = _selfTests.asStateFlow()

    private val _runningTests = MutableStateFlow(false)
    val runningTests: StateFlow<Boolean> = _runningTests.asStateFlow()

    private val _modules = MutableStateFlow<List<XposedModuleInfo>>(emptyList())
    val modules: StateFlow<List<XposedModuleInfo>> = _modules.asStateFlow()

    private val _scanningModules = MutableStateFlow(false)
    val scanningModules: StateFlow<Boolean> = _scanningModules.asStateFlow()

    private val _xposedEnabled = MutableStateFlow(BoxXposedBridgeProvider.isXposedEnabled(appContext))
    val xposedEnabled: StateFlow<Boolean> = _xposedEnabled.asStateFlow()

    private val _builtinTraceEnabled = MutableStateFlow(BoxXposedBridgeProvider.isBuiltinTraceEnabled(appContext))
    val builtinTraceEnabled: StateFlow<Boolean> = _builtinTraceEnabled.asStateFlow()

    val scopeConfigs: StateFlow<Map<String, ModuleScopeConfig>> = scopeStore.configs
    val runtimeHookStatuses: StateFlow<Map<ScopeTarget, VirtualProcessHookStatus>> = BoxXposedBridgeProvider.statuses
    val logs: StateFlow<List<XposedLogEntry>> = XposedLogBus.logs

    val mcpState: StateFlow<McpServerState> = BoxMcpHttpServer.state
    val companionBridgeEnabled: StateFlow<Boolean> = BoxCompanionPrefs.enabled
    val activeAppChannels: StateFlow<List<ActiveAppChannel>> = AutomationChannelRegistry.activeChannels
    val mcpCallLogs: StateFlow<List<McpCallLog>> = BoxMcpToolRouter.callLogs

    private val _inspectedUiTreeJson = MutableStateFlow<String?>(null)
    val inspectedUiTreeJson: StateFlow<String?> = _inspectedUiTreeJson.asStateFlow()

    private val _spaces = MutableStateFlow<List<VirtualSpaceInfo>>(emptyList())
    val spaces: StateFlow<List<VirtualSpaceInfo>> = _spaces.asStateFlow()

    private val _selectedSpaceId = MutableStateFlow(0)
    val selectedSpaceId: StateFlow<Int> = _selectedSpaceId.asStateFlow()

    private val _clonedApps = MutableStateFlow<List<ClonedAppInfo>>(emptyList())
    val clonedApps: StateFlow<List<ClonedAppInfo>> = _clonedApps.asStateFlow()

    private val _loadingApps = MutableStateFlow(false)
    val loadingApps: StateFlow<Boolean> = _loadingApps.asStateFlow()

    private val _hostApps = MutableStateFlow<List<HostAppInfo>>(emptyList())
    val hostApps: StateFlow<List<HostAppInfo>> = _hostApps.asStateFlow()

    private val _loadingHostApps = MutableStateFlow(false)
    val loadingHostApps: StateFlow<Boolean> = _loadingHostApps.asStateFlow()

    private val _busyMessage = MutableStateFlow<String?>(null)
    val busyMessage: StateFlow<String?> = _busyMessage.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _deviceProfile = MutableStateFlow(repo.getDeviceProfile(0))
    val deviceProfile: StateFlow<DeviceProfileUi> = _deviceProfile.asStateFlow()

    private val _hideRoot = MutableStateFlow(BoxSettings.isHideRoot(appContext))
    val hideRoot: StateFlow<Boolean> = _hideRoot.asStateFlow()

    private val _disableFlagSecure = MutableStateFlow(BoxSettings.isDisableFlagSecure(appContext))
    val disableFlagSecure: StateFlow<Boolean> = _disableFlagSecure.asStateFlow()

    private val _hookStats = MutableStateFlow(0 to 0L)
    val hookStats: StateFlow<Pair<Int, Long>> = _hookStats.asStateFlow()

    init {
        refreshDiagnostics()
        scanXposedModules()
        refreshSpacesAndApps(ensureDefault = true)
    }

    fun dismissBanner() {
        _statusBanner.value = null
    }

    fun refreshDiagnostics() {
        _diagnostics.value = LSPlantEngine.init()
        _hookStats.value = UnifiedHookRegistry.hookedMethodCount to UnifiedHookRegistry.totalInvocations
    }

    fun runSelfTests() {
        if (_runningTests.value) return
        viewModelScope.launch {
            _runningTests.value = true
            _diagnostics.value = LSPlantEngine.init()
            val results = withContext(Dispatchers.Default) {
                BoxSelfTestSuite.runAll(appContext)
            }
            _selfTests.value = results
            _hookStats.value = UnifiedHookRegistry.hookedMethodCount to UnifiedHookRegistry.totalInvocations
            _runningTests.value = false
        }
    }

    fun scanXposedModules() {
        if (_scanningModules.value) return
        viewModelScope.launch {
            _scanningModules.value = true
            val found = withContext(Dispatchers.IO) {
                XposedModuleScanner.scanInstalledModules(appContext)
            }
            BoxXposedBridgeProvider.updateModuleCache(found)
            _modules.value = found
            XposedLogBus.info("ModuleScanner", "Scanned device: found ${found.size} Xposed/libxposed module(s)")
            _scanningModules.value = false
        }
    }

    fun setXposedEnabled(enabled: Boolean) {
        BoxXposedBridgeProvider.setXposedEnabled(appContext, enabled)
        _xposedEnabled.value = enabled
        XposedLogBus.info("XposedMgr", "Virtual Xposed (LSPlant) = ${if (enabled) "ENABLED" else "DISABLED"}")
    }

    fun setBuiltinTraceEnabled(enabled: Boolean) {
        BoxXposedBridgeProvider.setBuiltinTraceEnabled(appContext, enabled)
        _builtinTraceEnabled.value = enabled
        XposedLogBus.info("XposedMgr", "Built-in Activity.onResume trace hook = ${if (enabled) "ON" else "OFF"}")
    }

    fun setModuleEnabled(modulePkg: String, enabled: Boolean) {
        scopeStore.setModuleEnabled(modulePkg, enabled)
    }

    fun toggleModuleScope(modulePkg: String, spaceId: Int, targetPkg: String) {
        scopeStore.toggleScopeTarget(modulePkg, spaceId, targetPkg)
    }

    // ---------------- Virtual Spaces & App Cloning (Bcore) ----------------

    fun refreshSpacesAndApps(ensureDefault: Boolean = false) {
        viewModelScope.launch {
            _loadingApps.value = true
            val spacesList = withContext(Dispatchers.IO) {
                if (ensureDefault) repo.ensureDefaultSpace() else repo.listSpaces()
            }
            _spaces.value = spacesList
            val activeId = if (spacesList.any { it.id == _selectedSpaceId.value }) {
                _selectedSpaceId.value
            } else {
                spacesList.firstOrNull()?.id ?: 0
            }
            _selectedSpaceId.value = activeId
            val apps = withContext(Dispatchers.IO) { repo.listClonedApps(activeId) }
            _clonedApps.value = apps
            _deviceProfile.value = withContext(Dispatchers.IO) { repo.getDeviceProfile(activeId) }
            _loadingApps.value = false
        }
    }

    fun selectSpace(id: Int) {
        if (_selectedSpaceId.value == id) return
        _selectedSpaceId.value = id
        refreshSpacesAndApps()
    }

    fun createSpace() {
        viewModelScope.launch {
            _busyMessage.value = "Creating new virtual space..."
            val newId = withContext(Dispatchers.IO) { repo.createNextSpace() }
            _selectedSpaceId.value = newId
            _busyMessage.value = null
            _statusBanner.value = "Created Space $newId"
            refreshSpacesAndApps()
        }
    }

    fun deleteSpace(spaceId: Int) {
        if (spaceId == 0) return
        viewModelScope.launch {
            _busyMessage.value = "Deleting Space $spaceId..."
            withContext(Dispatchers.IO) { repo.deleteSpace(spaceId) }
            _selectedSpaceId.value = 0
            _busyMessage.value = null
            _statusBanner.value = "Deleted Space $spaceId"
            refreshSpacesAndApps()
        }
    }

    fun loadHostAppsForCloning() {
        if (_loadingHostApps.value) return
        viewModelScope.launch {
            _loadingHostApps.value = true
            _hostApps.value = withContext(Dispatchers.IO) { repo.listHostLaunchableApps() }
            _loadingHostApps.value = false
        }
    }

    fun cloneInstalledApp(pkg: String, label: String) {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            _busyMessage.value = "Cloning $label into Space $spaceId..."
            val res = withContext(Dispatchers.IO) { repo.cloneInstalledApp(pkg, spaceId) }
            _busyMessage.value = null
            _statusBanner.value = res.message
            refreshSpacesAndApps()
        }
    }

    fun importApkUri(uri: Uri) {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            _busyMessage.value = "Importing APK/APKS into Space $spaceId..."
            val res = withContext(Dispatchers.IO) { repo.cloneFromUri(uri, spaceId) }
            _busyMessage.value = null
            _statusBanner.value = res.message
            refreshSpacesAndApps()
        }
    }

    fun launchClonedApp(pkg: String) {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { repo.launchApp(pkg, spaceId) }
            if (!ok) {
                _statusBanner.value = "Failed to launch $pkg in Space $spaceId (check Logs tab)"
            }
        }
    }

    fun stopClonedApp(pkg: String) {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repo.stopApp(pkg, spaceId) }
            _statusBanner.value = "Stopped $pkg (Space $spaceId)"
        }
    }

    fun clearClonedAppData(pkg: String) {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repo.clearAppData(pkg, spaceId) }
            _statusBanner.value = "Cleared data for $pkg (Space $spaceId)"
        }
    }

    fun uninstallClonedApp(pkg: String) {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            _busyMessage.value = "Removing $pkg from Space $spaceId..."
            withContext(Dispatchers.IO) { repo.uninstallApp(pkg, spaceId) }
            _busyMessage.value = null
            _statusBanner.value = "Removed $pkg from Space $spaceId"
            refreshSpacesAndApps()
        }
    }

    fun toggleGms(install: Boolean) {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            _busyMessage.value = if (install) "Installing GMS in Space $spaceId..." else "Removing GMS from Space $spaceId..."
            val res = withContext(Dispatchers.IO) { repo.toggleGms(spaceId, install) }
            _busyMessage.value = null
            _statusBanner.value = res.message
            refreshSpacesAndApps()
        }
    }

    fun saveDeviceProfile(manufacturer: String, model: String, androidId: String) {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { repo.saveDeviceProfile(spaceId, manufacturer, model, androidId) }
            _deviceProfile.value = saved
            _statusBanner.value = "Saved spoof profile for Space $spaceId (restart cloned apps to apply)"
        }
    }

    fun applySamsungPreset() {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            _deviceProfile.value = withContext(Dispatchers.IO) { repo.applySamsungPreset(spaceId) }
            _statusBanner.value = "Applied Samsung Galaxy S26+ preset to Space $spaceId"
        }
    }

    fun resetDeviceProfile() {
        val spaceId = _selectedSpaceId.value
        viewModelScope.launch {
            _deviceProfile.value = withContext(Dispatchers.IO) { repo.resetDeviceProfile(spaceId) }
            _statusBanner.value = "Reset Space $spaceId device profile to defaults"
        }
    }

    fun generateRandomAndroidId(): String = repo.randomAndroidId()

    fun setHideRoot(on: Boolean) {
        BoxSettings.setHideRoot(appContext, on)
        _hideRoot.value = on
    }

    fun setDisableFlagSecure(on: Boolean) {
        BoxSettings.setDisableFlagSecure(appContext, on)
        _disableFlagSecure.value = on
    }

    fun clearLogs() {
        XposedLogBus.clear()
    }

    // ---------------- Standalone PC MCP Bridge ----------------

    fun startMcpServer(port: Int, lanMode: Boolean) {
        val token = if (lanMode) {
            java.util.UUID.randomUUID().toString().replace("-", "").take(24)
        } else {
            ""
        }
        BoxMcpService.start(appContext, port, lanMode, token)
    }

    fun stopMcpServer() {
        BoxMcpService.stop(appContext)
    }

    fun setCompanionBridgeEnabled(enabled: Boolean) {
        BoxCompanionPrefs.setBridgeEnabled(appContext, enabled)
        if (!enabled) {
            BoxMcpHttpServer.stopIfStartedByCompanion()
        }
    }

    fun inspectActiveChannel(channel: ActiveAppChannel) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                AutomationChannelClient.call(channel, AutomationProtocol.TX_GET_UI_TREE)
            }
            _inspectedUiTreeJson.value = result.toString(2)
        }
    }

    fun dismissInspectedUiTree() {
        _inspectedUiTreeJson.value = null
    }

    fun clearMcpCallLogs() {
        BoxMcpToolRouter.clearCallLogs()
    }
}
