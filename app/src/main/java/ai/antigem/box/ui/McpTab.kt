package ai.antigem.box.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.box.mcp.automation.ActiveAppChannel
import ai.antigem.box.mcp.server.BoxMcpToolRouter
import ai.antigem.box.mcp.server.McpCallLog
import ai.antigem.box.mcp.server.McpServerState
import ai.antigem.box.ui.theme.BoxAccent
import ai.antigem.box.ui.theme.BoxAccentSecondary
import ai.antigem.box.ui.theme.BoxError
import ai.antigem.box.ui.theme.BoxOutline
import ai.antigem.box.ui.theme.BoxSuccess
import ai.antigem.box.ui.theme.BoxSurface
import ai.antigem.box.ui.theme.BoxSurfaceVariant
import ai.antigem.box.ui.theme.BoxWarning
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun McpTabScreen(
    serverState: McpServerState,
    companionBridgeEnabled: Boolean,
    activeChannels: List<ActiveAppChannel>,
    callLogs: List<McpCallLog>,
    inspectedJson: String?,
    onToggleCompanionBridge: (Boolean) -> Unit,
    onStartServer: (port: Int, lanMode: Boolean) -> Unit,
    onStopServer: () -> Unit,
    onInspectChannel: (ActiveAppChannel) -> Unit,
    onDismissInspect: () -> Unit,
    onClearCallLogs: () -> Unit,
) {
    val context = LocalContext.current
    var portInput by rememberSaveable { mutableStateOf(serverState.port.toString()) }
    var lanMode by rememberSaveable { mutableStateOf(serverState.bindHost == "0.0.0.0") }

    val activePort = if (serverState.running) serverState.port else (portInput.toIntOrNull() ?: 8790)
    val forwardCmd = "adb forward tcp:$activePort tcp:$activePort"
    val healthCmd = "curl -s http://127.0.0.1:$activePort/health"
    val mcpConfigJson = buildString {
        append("{\n  \"mcpServers\": {\n    \"antigem-box\": {\n")
        append("      \"url\": \"http://127.0.0.1:$activePort/mcp\"")
        if (serverState.authToken.isNotBlank()) {
            append(",\n      \"headers\": { \"Authorization\": \"Bearer ${serverState.authToken}\" }")
        }
        append("\n    }\n  }\n}")
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // AntiGem main app companion bridge card
        item {
            val connectedPkg = serverState.companionClient
            val companionColor = when {
                !companionBridgeEnabled -> BoxWarning
                connectedPkg != null -> BoxSuccess
                else -> BoxAccentSecondary
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = BoxSurface),
                border = BorderStroke(
                    1.dp,
                    if (connectedPkg != null && companionBridgeEnabled) BoxSuccess.copy(alpha = 0.5f) else BoxOutline,
                ),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Outlined.Link, contentDescription = null, tint = companionColor)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("AntiGem Companion Bridge", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                Text(
                                    text = if (connectedPkg != null) {
                                        "Paired with $connectedPkg (ephemeral Bearer token · separate UID)"
                                    } else {
                                        "Lets AntiGem (ai.antigem / ai.antidev) wake Box & route /box MCP"
                                    },
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        McpStatusPill(
                            text = when {
                                !companionBridgeEnabled -> "DISABLED"
                                connectedPkg != null -> "PAIRED"
                                else -> "READY"
                            },
                            color = companionColor,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow AntiGem App Connection", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = "Zero sharedUserId · verified caller UID + 256-bit ephemeral token",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = companionBridgeEnabled,
                            onCheckedChange = onToggleCompanionBridge,
                        )
                    }
                }
            }
        }

        // Server control card
        item {
            val statusColor = if (serverState.running) BoxSuccess else BoxWarning
            Card(
                colors = CardDefaults.cardColors(containerColor = BoxSurface),
                border = BorderStroke(1.dp, if (serverState.running) BoxSuccess.copy(alpha = 0.5f) else BoxOutline),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Hub, contentDescription = null, tint = statusColor)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("PC MCP Server Bridge", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                Text(
                                    text = "${BoxMcpToolRouter.toolsSchema().length()} tools · Streamable HTTP + SSE",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        McpStatusPill(
                            text = if (serverState.running) "RUNNING :${serverState.port}" else "STOPPED",
                            color = statusColor,
                        )
                    }

                    if (serverState.lastError != null) {
                        Text(
                            text = "Error: ${serverState.lastError}",
                            fontSize = 12.sp,
                            color = BoxError,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = portInput,
                            onValueChange = { portInput = it.filter(Char::isDigit).take(5) },
                            label = { Text("Port", fontSize = 11.sp) },
                            enabled = !serverState.running,
                            singleLine = true,
                            modifier = Modifier.width(108.dp),
                        )

                        if (serverState.running) {
                            Button(
                                onClick = onStopServer,
                                colors = ButtonDefaults.buttonColors(containerColor = BoxError),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Stop Server")
                            }
                        } else {
                            Button(
                                onClick = {
                                    val p = portInput.toIntOrNull()?.coerceIn(1024, 65535) ?: 8790
                                    portInput = p.toString()
                                    onStartServer(p, lanMode)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = BoxAccent),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Start MCP Server")
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow LAN / Wi-Fi Connections (0.0.0.0)", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = if (lanMode) "Generates a Bearer token automatically" else "Loopback 127.0.0.1 only (recommended via adb forward)",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = lanMode,
                            onCheckedChange = { lanMode = it },
                            enabled = !serverState.running,
                        )
                    }

                    if (serverState.running && serverState.authToken.isNotBlank() && !serverState.startedByCompanion) {
                        McpCopyBox(label = "LAN Bearer Token", code = serverState.authToken, context = context)
                    }

                    HorizontalDivider(color = BoxOutline)

                    McpCopyBox(label = "1. Forward Port from PC (USB or Wireless ADB)", code = forwardCmd, context = context)
                    McpCopyBox(label = "2. Quick Health Check", code = healthCmd, context = context)
                    McpCopyBox(label = "3. PC MCP Client Config (Antigravity / Claude / Cursor)", code = mcpConfigJson, context = context)
                }
            }
        }

        // Connected cloned-app in-process automation channels
        item {
            Text(
                text = "Connected Cloned App Channels (${activeChannels.size})",
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            )
        }

        if (activeChannels.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = BoxSurface,
                    border = BorderStroke(1.dp, BoxOutline),
                ) {
                    Text(
                        text = "No cloned apps running right now. Launch a cloned app from the Spaces tab (or call box_launch_app from PC) and its isolated in-process automation channel will appear here automatically.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                    )
                }
            }
        } else {
            items(activeChannels, key = { "${it.spaceId}:${it.packageName}:${it.pid}" }) { ch ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = BoxSurface),
                    border = BorderStroke(1.dp, BoxAccent.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Space ${ch.spaceId} · ${ch.packageName}",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "pid=${ch.pid} · ${ch.topActivity.substringAfterLast('.').ifBlank { "ready" }}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = BoxAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { onInspectChannel(ch) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("UI Tree", fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // Live MCP tool call feed
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Live MCP Tool Calls (${callLogs.size})",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                IconButton(onClick = onClearCallLogs) {
                    Icon(Icons.Outlined.DeleteSweep, contentDescription = "Clear tool calls")
                }
            }
        }

        if (callLogs.isEmpty()) {
            item {
                Text(
                    text = "No PC MCP calls received yet.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(callLogs.asReversed().take(50), key = { it.id }) { call ->
                val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(call.timestampMs))
                val c = if (call.isError) BoxError else BoxSuccess
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = BoxSurface,
                    border = BorderStroke(1.dp, c.copy(alpha = 0.3f)),
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "$ts · ${call.toolName}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                color = BoxAccentSecondary,
                            )
                            McpStatusPill(
                                text = "${if (call.isError) "ERR" else "OK"} · ${call.durationMs}ms",
                                color = c,
                            )
                        }
                        if (call.argsSummary != "{}") {
                            Text(
                                text = "args: ${call.argsSummary}",
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (call.resultPreview.isNotBlank()) {
                            Text(
                                text = call.resultPreview,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    if (inspectedJson != null) {
        AlertDialog(
            onDismissRequest = onDismissInspect,
            containerColor = BoxSurface,
            title = { Text("Live In-Process UI Tree") },
            text = {
                Text(
                    text = inspectedJson,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = onDismissInspect) { Text("Close") }
            },
        )
    }
}

@Composable
private fun McpCopyBox(label: String, code: String, context: Context) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = BoxSurfaceVariant,
            border = BorderStroke(1.dp, BoxOutline),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = code,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = BoxAccent,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(label, code))
                        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun McpStatusPill(text: String, color: Color) {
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
