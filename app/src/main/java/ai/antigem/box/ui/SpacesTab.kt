package ai.antigem.box.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.box.data.ClonedAppInfo
import ai.antigem.box.data.DeviceProfileUi
import ai.antigem.box.data.HostAppInfo
import ai.antigem.box.data.VirtualSpaceInfo
import ai.antigem.box.ui.theme.BoxAccent
import ai.antigem.box.ui.theme.BoxAccentSecondary
import ai.antigem.box.ui.theme.BoxError
import ai.antigem.box.ui.theme.BoxOutline
import ai.antigem.box.ui.theme.BoxSuccess
import ai.antigem.box.ui.theme.BoxSurface
import ai.antigem.box.ui.theme.BoxSurfaceVariant
import ai.antigem.box.ui.theme.BoxWarning
import ai.antigem.box.xposed.ipc.VirtualProcessHookStatus
import ai.antigem.box.xposed.manager.ScopeTarget

@Composable
fun SpacesTabScreen(
    spaces: List<VirtualSpaceInfo>,
    selectedSpaceId: Int,
    clonedApps: List<ClonedAppInfo>,
    loadingApps: Boolean,
    hostApps: List<HostAppInfo>,
    loadingHostApps: Boolean,
    busyMessage: String?,
    statusBanner: String?,
    deviceProfile: DeviceProfileUi,
    hideRoot: Boolean,
    disableFlagSecure: Boolean,
    runtimeStatuses: Map<ScopeTarget, VirtualProcessHookStatus>,
    onDismissBanner: () -> Unit,
    onSelectSpace: (Int) -> Unit,
    onCreateSpace: () -> Unit,
    onDeleteSpace: (Int) -> Unit,
    onOpenClonePicker: () -> Unit,
    onCloneHostApp: (String, String) -> Unit,
    onImportApkUri: (android.net.Uri) -> Unit,
    onLaunchApp: (String) -> Unit,
    onStopApp: (String) -> Unit,
    onClearAppData: (String) -> Unit,
    onRemoveApp: (String) -> Unit,
    onToggleGms: (Boolean) -> Unit,
    onSaveSpoof: (String, String, String) -> Unit,
    onSamsungPreset: () -> Unit,
    onResetSpoof: () -> Unit,
    onRandomAndroidId: () -> String,
    onToggleHideRoot: (Boolean) -> Unit,
    onToggleDisableFlagSecure: (Boolean) -> Unit,
) {
    var showCloneDialog by rememberSaveable { mutableStateOf(false) }
    var spoofExpanded by rememberSaveable { mutableStateOf(false) }

    val apkPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportApkUri(uri)
    }

    val activeSpace = spaces.firstOrNull { it.id == selectedSpaceId }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (busyMessage != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = BoxSurfaceVariant),
                    border = BorderStroke(1.dp, BoxAccent.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(busyMessage, fontSize = 13.sp, color = BoxAccent, fontWeight = FontWeight.Medium)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = BoxAccent)
                    }
                }
            }
        }

        if (statusBanner != null) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = BoxSurfaceVariant,
                    border = BorderStroke(1.dp, BoxOutline),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(statusBanner, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        IconButton(onClick = onDismissBanner, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        // Space selector bar
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                spaces.forEach { space ->
                    FilterChip(
                        selected = space.id == selectedSpaceId,
                        onClick = { onSelectSpace(space.id) },
                        label = { Text("${space.name} (${space.appCount})") },
                    )
                }
                OutlinedButton(
                    onClick = onCreateSpace,
                    enabled = busyMessage == null,
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("New Space")
                }
            }
        }

        // Primary clone/import actions
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        onOpenClonePicker()
                        showCloneDialog = true
                    },
                    enabled = busyMessage == null,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = BoxAccent),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Clone App")
                }

                OutlinedButton(
                    onClick = { apkPicker.launch(arrayOf("*/*")) },
                    enabled = busyMessage == null,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import .apk/.apks")
                }
            }
        }

        // Collapsible Device Spoofer & Container settings card
        item {
            SpaceSpoofCard(
                space = activeSpace,
                profile = deviceProfile,
                expanded = spoofExpanded,
                hideRoot = hideRoot,
                disableFlagSecure = disableFlagSecure,
                onToggleExpanded = { spoofExpanded = !spoofExpanded },
                onSave = onSaveSpoof,
                onSamsungPreset = onSamsungPreset,
                onReset = onResetSpoof,
                onRandomAndroidId = onRandomAndroidId,
                onToggleGms = onToggleGms,
                onToggleHideRoot = onToggleHideRoot,
                onToggleDisableFlagSecure = onToggleDisableFlagSecure,
                onDeleteSpace = {
                    if (selectedSpaceId != 0) onDeleteSpace(selectedSpaceId)
                },
            )
        }

        // Cloned apps list header
        item {
            Text(
                text = "Cloned Apps in Space $selectedSpaceId (${clonedApps.size})",
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            )
        }

        if (loadingApps) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = BoxAccent)
                }
            }
        } else if (clonedApps.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = BoxSurface),
                    border = BorderStroke(1.dp, BoxOutline),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Outlined.Apps, contentDescription = null, tint = BoxAccentSecondary, modifier = Modifier.size(34.dp))
                        Text("No Apps Cloned in Space $selectedSpaceId Yet", fontWeight = FontWeight.Medium)
                        Text(
                            text = "Tap Clone App to duplicate an installed app into this isolated space, or Import .apk/.apks to sideload a bundle.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(clonedApps, key = { "${it.spaceId}:${it.packageName}" }) { app ->
                val liveStatus = runtimeStatuses[ScopeTarget(app.spaceId, app.packageName)]
                ClonedAppCard(
                    app = app,
                    liveStatus = liveStatus,
                    onLaunch = { onLaunchApp(app.packageName) },
                    onStop = { onStopApp(app.packageName) },
                    onClearData = { onClearAppData(app.packageName) },
                    onRemove = { onRemoveApp(app.packageName) },
                )
            }
        }
    }

    if (showCloneDialog) {
        CloneHostAppDialog(
            spaceId = selectedSpaceId,
            hostApps = hostApps,
            loading = loadingHostApps,
            alreadyCloned = clonedApps.map { it.packageName }.toSet(),
            onDismiss = { showCloneDialog = false },
            onSelect = { hostApp ->
                showCloneDialog = false
                onCloneHostApp(hostApp.packageName, hostApp.label)
            },
        )
    }
}

@Composable
private fun ClonedAppCard(
    app: ClonedAppInfo,
    liveStatus: VirtualProcessHookStatus?,
    onLaunch: () -> Unit,
    onStop: () -> Unit,
    onClearData: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = BoxSurface),
        border = BorderStroke(
            1.dp,
            if (liveStatus?.lsplantOk == true) BoxSuccess.copy(alpha = 0.45f) else BoxOutline,
        ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (app.icon != null) {
                    Image(
                        bitmap = app.icon.asImageBitmap(),
                        contentDescription = app.label,
                        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(BoxSurfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Apps, contentDescription = null, tint = BoxAccent)
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(app.label, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = buildString {
                            append(app.packageName)
                            if (app.versionName.isNotBlank()) append(" · v${app.versionName}")
                        },
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Button(
                    onClick = onLaunch,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BoxAccent),
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Launch", fontSize = 12.sp)
                }
            }

            if (liveStatus != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (liveStatus.lsplantOk) BoxSuccess.copy(alpha = 0.12f) else BoxWarning.copy(alpha = 0.12f),
                ) {
                    Text(
                        text = liveStatus.detail,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (liveStatus.lsplantOk) BoxSuccess else BoxWarning,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onStop,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.StopCircle, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Stop", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = onClearData,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Clear Data", fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = onRemove,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    border = BorderStroke(1.dp, BoxError.copy(alpha = 0.5f)),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = BoxError, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Remove", fontSize = 11.sp, color = BoxError)
                }
            }
        }
    }
}

@Composable
private fun SpaceSpoofCard(
    space: VirtualSpaceInfo?,
    profile: DeviceProfileUi,
    expanded: Boolean,
    hideRoot: Boolean,
    disableFlagSecure: Boolean,
    onToggleExpanded: () -> Unit,
    onSave: (String, String, String) -> Unit,
    onSamsungPreset: () -> Unit,
    onReset: () -> Unit,
    onRandomAndroidId: () -> String,
    onToggleGms: (Boolean) -> Unit,
    onToggleHideRoot: (Boolean) -> Unit,
    onToggleDisableFlagSecure: (Boolean) -> Unit,
    onDeleteSpace: () -> Unit,
) {
    var manufacturer by remember(profile) { mutableStateOf(profile.manufacturer) }
    var model by remember(profile) { mutableStateOf(profile.model) }
    var androidId by remember(profile) { mutableStateOf(profile.androidId) }

    LaunchedEffect(profile) {
        manufacturer = profile.manufacturer
        model = profile.model
        androidId = profile.androidId
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = BoxSurface),
        border = BorderStroke(1.dp, BoxOutline),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleExpanded() },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Smartphone, contentDescription = null, tint = BoxAccentSecondary)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text("Space ${profile.spaceId} Identity & Options", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            text = "${profile.manufacturer} ${profile.model} · ID ${profile.androidId}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = "Expand",
                )
            }

            if (expanded) {
                HorizontalDivider(color = BoxOutline)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = manufacturer,
                        onValueChange = { manufacturer = it },
                        label = { Text("Manufacturer", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("Model", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                OutlinedTextField(
                    value = androidId,
                    onValueChange = { androidId = it },
                    label = { Text("Virtual ANDROID_ID (16 hex chars)", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        IconButton(onClick = { androidId = onRandomAndroidId() }) {
                            Icon(Icons.Outlined.Casino, contentDescription = "Randomize")
                        }
                    },
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { onSave(manufacturer, model, androidId) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = BoxAccent),
                    ) {
                        Text("Save Profile", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = onSamsungPreset) {
                        Text("S26+ Preset", fontSize = 12.sp)
                    }
                    OutlinedButton(onClick = onReset) {
                        Text("Reset", fontSize = 12.sp)
                    }
                }

                HorizontalDivider(color = BoxOutline)

                ToggleOptionRow(
                    title = "Google Services (GMS) in Space ${profile.spaceId}",
                    subtitle = "Install/remove GMS inside this space",
                    checked = space?.gmsInstalled == true,
                    onCheckedChange = onToggleGms,
                )
                ToggleOptionRow(
                    title = "Disable FLAG_SECURE",
                    subtitle = "Allows screenshots/MCP inspection on protected screens",
                    checked = disableFlagSecure,
                    onCheckedChange = onToggleDisableFlagSecure,
                )
                ToggleOptionRow(
                    title = "Hide Root inside Virtual Space",
                    subtitle = "Hides su/Magisk binaries from cloned apps",
                    checked = hideRoot,
                    onCheckedChange = onToggleHideRoot,
                )

                if (profile.spaceId != 0) {
                    OutlinedButton(
                        onClick = onDeleteSpace,
                        border = BorderStroke(1.dp, BoxError.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = BoxError, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Delete Space ${profile.spaceId}", color = BoxError)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleOptionRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun CloneHostAppDialog(
    spaceId: Int,
    hostApps: List<HostAppInfo>,
    loading: Boolean,
    alreadyCloned: Set<String>,
    onDismiss: () -> Unit,
    onSelect: (HostAppInfo) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }

    val filtered = remember(hostApps, query, showSystem) {
        hostApps.filter { app ->
            (showSystem || !app.isSystem) &&
                (query.isBlank() || app.label.contains(query, true) || app.packageName.contains(query, true))
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BoxSurface,
        title = { Text("Clone App into Space $spaceId") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search installed apps...") },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Include system apps (${hostApps.size})", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Switch(checked = showSystem, onCheckedChange = { showSystem = it })
                }

                if (loading) {
                    Box(modifier = Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = BoxAccent)
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(filtered, key = { it.packageName }) { app ->
                            val isCloned = app.packageName in alreadyCloned
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = BoxSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(app) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    if (app.icon != null) {
                                        Image(
                                            bitmap = app.icon.asImageBitmap(),
                                            contentDescription = app.label,
                                            modifier = Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(app.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(app.packageName, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (isCloned) {
                                        Text("Cloned", fontSize = 10.sp, color = BoxSuccess, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
