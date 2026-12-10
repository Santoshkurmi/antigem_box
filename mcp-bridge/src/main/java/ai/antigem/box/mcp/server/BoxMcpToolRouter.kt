package ai.antigem.box.mcp.server

import ai.antigem.box.mcp.automation.AutomationChannelClient
import ai.antigem.box.mcp.automation.AutomationChannelRegistry
import ai.antigem.box.mcp.automation.AutomationProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

data class McpCallLog(
    val id: Long,
    val timestampMs: Long,
    val toolName: String,
    val argsSummary: String,
    val durationMs: Long,
    val isError: Boolean,
    val resultPreview: String,
)

/**
 * MCP JSON-RPC 2.0 protocol router exposing 29 tools across container management,
 * virtual media gallery, Virtual Xposed (LSPlant + API 82/102 + remote prefs),
 * device spoofing, and isolated in-process app UI automation.
 */
object BoxMcpToolRouter {
    const val PROTOCOL_VERSION = "2025-03-26"
    const val SERVER_NAME = "antigem-box-mcp"
    const val SERVER_VERSION = "0.4.0-m4"

    const val INSTRUCTIONS =
        "Controls AntiGem Box: an isolated Android Virtual Space container with built-in LSPlant Virtual Xposed " +
            "(Legacy API 82 + Modern libxposed API 102) and in-process UI automation inside cloned apps only. " +
            "Workflow: use box_list_spaces / box_clone_app / box_launch_app to start a cloned app, then use " +
            "app_list_active, app_get_ui_tree, app_wait_for, app_screenshot, app_tap, app_type_text, app_scroll, app_press_key " +
            "to inspect and control ONLY that cloned app without AccessibilityService or full-phone access. " +
            "Use box_push_media / box_list_media to inject images/videos into a space's virtual MediaStore gallery, and " +
            "box_list_xposed_modules, box_set_xposed_config, box_set_xposed_prefs, box_get_xposed_logs to manage Xposed hooks."

    @Volatile var backend: BoxMcpBackend? = null

    private const val MAX_LOG_ITEMS = 120
    private val callSeq = AtomicLong(0L)
    private val callBuffer = ArrayDeque<McpCallLog>(MAX_LOG_ITEMS)
    private val logLock = Any()

    private val _callLogs = MutableStateFlow<List<McpCallLog>>(emptyList())
    val callLogs: StateFlow<List<McpCallLog>> = _callLogs.asStateFlow()

    fun clearCallLogs() {
        synchronized(logLock) { callBuffer.clear() }
        _callLogs.value = emptyList()
    }

    fun handleJsonRpc(request: JSONObject): JSONObject? {
        val method = request.optString("method", "")
        val id = request.opt("id")
        val params = request.optJSONObject("params") ?: JSONObject()

        // JSON-RPC notifications (no id) require no response
        if (id == null || id == JSONObject.NULL) {
            return null
        }

        return when (method) {
            "initialize" -> okResponse(id, JSONObject().apply {
                put("protocolVersion", PROTOCOL_VERSION)
                put("capabilities", JSONObject().apply {
                    put("tools", JSONObject().put("listChanged", false))
                })
                put("serverInfo", JSONObject().apply {
                    put("name", SERVER_NAME)
                    put("version", SERVER_VERSION)
                })
                put("instructions", INSTRUCTIONS)
            })

            "ping" -> okResponse(id, JSONObject())

            "tools/list" -> okResponse(id, JSONObject().put("tools", toolsSchema()))

            "tools/call" -> {
                val toolName = params.optString("name", "")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                val t0 = System.currentTimeMillis()
                val result = executeTool(toolName, args)
                val dt = System.currentTimeMillis() - t0
                recordCall(toolName, args, dt, result)
                okResponse(id, result)
            }

            else -> errorResponse(id, -32601, "Method not found: $method")
        }
    }

    fun toolsSchema(): JSONArray = JSONArray().apply {
        // Engine & diagnostics
        put(tool("box_status", "Returns AntiGem Box status: LSPlant ART engine diagnostics, Android version, active spaces, and connected cloned-app automation channels."))
        put(tool("box_run_self_tests", "Runs the 6-test on-device LSPlant + Xposed API 82 + libxposed API 102 + Android framework hooking verification suite."))

        // Spaces & Cloning
        put(tool("box_list_spaces", "Lists all virtual spaces with cloned app counts and GMS status."))
        put(tool("box_create_space", "Creates a new isolated virtual space and returns its space_id."))
        put(tool("box_delete_space", "Deletes a virtual space (space_id > 0) and all cloned apps inside it.", listOf("space_id"),
            "space_id" to prop("integer", "Space ID to delete (cannot delete Space 0)")
        ))
        put(tool("box_list_host_apps", "Lists launchable apps installed on the host phone that can be cloned into a virtual space.", emptyList(),
            "filter" to prop("string", "Optional substring filter on app label or package name"),
            "include_system" to prop("boolean", "Include system apps (default false)")
        ))
        put(tool("box_clone_app", "Clones an installed host app into the given virtual space.", listOf("package"),
            "package" to prop("string", "Android package name to clone, e.g. com.instagram.android"),
            "space_id" to prop("integer", "Target virtual space ID (default 0)")
        ))
        put(tool("box_install_apk", "Installs an .apk or split .apks bundle from a file path on the phone into a virtual space.", listOf("path"),
            "path" to prop("string", "Absolute file path on device storage, e.g. /sdcard/Download/app.apk"),
            "space_id" to prop("integer", "Target virtual space ID (default 0)")
        ))
        put(tool("box_list_cloned_apps", "Lists all apps cloned inside a virtual space.", emptyList(),
            "space_id" to prop("integer", "Virtual space ID (default 0)")
        ))
        put(tool("box_launch_app", "Launches a cloned app inside a virtual space.", listOf("package"),
            "package" to prop("string", "Cloned app package name"),
            "space_id" to prop("integer", "Virtual space ID (default 0)")
        ))
        put(tool("box_stop_app", "Force-stops a running cloned app inside a virtual space.", listOf("package"),
            "package" to prop("string", "Cloned app package name"),
            "space_id" to prop("integer", "Virtual space ID (default 0)")
        ))
        put(tool("box_uninstall_app", "Removes a cloned app and its virtual data from a virtual space.", listOf("package"),
            "package" to prop("string", "Cloned app package name"),
            "space_id" to prop("integer", "Virtual space ID (default 0)")
        ))

        // Virtual Xposed & Spoofing
        put(tool("box_list_xposed_modules", "Lists all detected Legacy Xposed (API 82) and Modern libxposed (API 100–102) modules, their API type, enabled state, and per-space scopes."))
        put(tool("box_set_xposed_config", "Updates global Virtual Xposed settings or enables/scopes a specific Xposed module.", emptyList(),
            "xposed_enabled" to prop("boolean", "Toggle global LSPlant Virtual Xposed engine"),
            "builtin_trace" to prop("boolean", "Toggle built-in Activity.onResume LSPlant trace hook"),
            "module_package" to prop("string", "Xposed module package name to configure"),
            "module_enabled" to prop("boolean", "Enable/disable module_package"),
            "space_id" to prop("integer", "Space ID when adding/removing scope_package (default 0)"),
            "scope_package" to prop("string", "Target cloned app package name to add/remove from module scope"),
            "scope_enabled" to prop("boolean", "true to add scope_package, false to remove (default true)")
        ))
        put(tool("box_get_xposed_logs", "Returns live host and cloned-app Xposed / LSPlant hook logs.", emptyList(),
            "tag" to prop("string", "Optional case-insensitive tag or text filter"),
            "limit" to prop("integer", "Maximum number of recent log lines (default 60, max 300)")
        ))
        put(tool("box_set_device_profile", "Reads or updates per-space virtual device identity spoofing (Manufacturer, Model, ANDROID_ID).", emptyList(),
            "space_id" to prop("integer", "Virtual space ID (default 0)"),
            "manufacturer" to prop("string", "Spoofed Build.MANUFACTURER (e.g. Samsung, Google)"),
            "model" to prop("string", "Spoofed Build.MODEL (e.g. Galaxy S26+, Pixel 9)"),
            "android_id" to prop("string", "16-char hex ANDROID_ID, or \"random\" to generate a fresh one"),
            "preset" to prop("string", "Optional preset: samsung or default", listOf("samsung", "default"))
        ))
        put(tool("box_get_xposed_prefs", "Reads cross-process Xposed module preferences (shared with API 82 XSharedPreferences and API 102 getRemotePreferences).", listOf("module_package"),
            "module_package" to prop("string", "Xposed module package name"),
            "pref_name" to prop("string", "Preference file/group name (default <module_package>_preferences)")
        ))
        put(tool("box_set_xposed_prefs", "Writes cross-process Xposed module preferences visible to API 82 XSharedPreferences.reload() and API 102 getRemotePreferences().", listOf("module_package", "values"),
            "module_package" to prop("string", "Xposed module package name"),
            "pref_name" to prop("string", "Preference file/group name (default <module_package>_preferences)"),
            "values" to prop("object", "Key-value JSON map to write (null value removes key)"),
            "merge" to prop("boolean", "Merge into existing prefs instead of replacing all keys (default true)")
        ))

        // Virtual Media Gallery (per-space MediaStore pass-through)
        put(tool("box_push_media", "Pushes an image or video into a virtual space's isolated MediaStore gallery (DCIM/BlackBoxGallery or Movies/BlackBoxGallery) from either a device file path or base64 data.", emptyList(),
            "space_id" to prop("integer", "Target virtual space ID (default 0)"),
            "path" to prop("string", "Absolute path to an image/video file on device storage"),
            "base64" to prop("string", "Base64-encoded image/video bytes (alternative to path for direct PC upload)"),
            "filename" to prop("string", "Display filename including extension, e.g. sample.jpg or clip.mp4 (required when using base64)"),
            "mime_type" to prop("string", "Optional MIME type hint, e.g. image/jpeg, image/png, video/mp4")
        ))
        put(tool("box_list_media", "Lists all images and videos stored in a virtual space's isolated MediaStore gallery.", emptyList(),
            "space_id" to prop("integer", "Target virtual space ID (default 0)")
        ))

        // In-process Isolated App Automation (ZERO AccessibilityService!)
        val pkgProp = "package" to prop("string", "Target cloned app package (omit to use the most recently active cloned app)")
        val spProp = "space_id" to prop("integer", "Target virtual space ID (optional if package is unambiguous)")

        put(tool("app_list_active", "Lists running cloned apps connected to the in-process isolated automation bridge."))
        put(tool("app_inspect", "Inspects live runtime state inside a running cloned app: top Activity, window count, PID, LSPlant status, hook count, and spoofed device identity.", emptyList(),
            pkgProp, spProp
        ))
        put(tool("app_get_ui_tree", "Reads on-screen UI elements (classic Views + Jetpack Compose Semantics) directly inside a cloned app process without AccessibilityService. Returns element IDs (e1, e2...) and bounds.", emptyList(),
            pkgProp, spProp,
            "filter" to prop("string", "Only include elements whose text, desc, hint, or resource id contains this"),
            "all_windows" to prop("boolean", "Include all app windows/dialogs instead of only the top window (default false)"),
            "max_elements" to prop("integer", "Max elements to return (default 250)")
        ))
        put(tool("app_screenshot", "Captures a screenshot of the cloned app's own window in-process via PixelCopy (JPEG image). Never sees any other app on the phone.", emptyList(),
            pkgProp, spProp,
            "max_width" to prop("integer", "Scale width down to at most this many pixels (default 720)"),
            "quality" to prop("integer", "JPEG quality 10-100 (default 70)")
        ))
        put(tool("app_tap", "Taps or long-presses an element by element_id (from app_get_ui_tree) or screen coordinates inside the cloned app.", emptyList(),
            pkgProp, spProp,
            "element_id" to prop("string", "Element id from latest app_get_ui_tree, e.g. e5"),
            "x" to prop("number", "Screen X coordinate when not using element_id"),
            "y" to prop("number", "Screen Y coordinate when not using element_id"),
            "long_press" to prop("boolean", "Long-press instead of tap (default false)")
        ))
        put(tool("app_type_text", "Types text into a focused or specified EditText / Compose input inside the cloned app.", listOf("text"),
            pkgProp, spProp,
            "text" to prop("string", "Text to enter"),
            "element_id" to prop("string", "Optional element_id of the input field"),
            "append" to prop("boolean", "Append to existing text instead of replacing (default false)"),
            "submit" to prop("boolean", "Trigger IME submit / ENTER after typing (default false)")
        ))
        put(tool("app_scroll", "Scrolls or swipes inside the cloned app window by direction (up, down, left, right) or explicit pixel coordinates.", emptyList(),
            pkgProp, spProp,
            "direction" to prop("string", "Direction to scroll content", listOf("up", "down", "left", "right")),
            "distance" to prop("number", "Fraction of window height/width to swipe, 0.1-0.9 (default 0.55)"),
            "x1" to prop("number", "Start X (when omitting direction)"),
            "y1" to prop("number", "Start Y (when omitting direction)"),
            "x2" to prop("number", "End X (when omitting direction)"),
            "y2" to prop("number", "End Y (when omitting direction)"),
            "duration_ms" to prop("integer", "Swipe duration in ms (default 320)")
        ))
        put(tool("app_press_key", "Dispatches a key press inside the cloned app (e.g. BACK, ENTER, DEL, TAB).", listOf("key"),
            pkgProp, spProp,
            "key" to prop("string", "Key name (BACK, ENTER, DEL, TAB, etc.) or Android keycode number")
        ))
        put(tool("app_wait_for", "Polls the cloned app's in-process UI tree until an element matching text, desc, or res_id appears (or disappears when gone=true).", emptyList(),
            pkgProp, spProp,
            "text" to prop("string", "Case-insensitive substring to match on element text or hint"),
            "desc" to prop("string", "Case-insensitive substring to match on element content-desc"),
            "res_id" to prop("string", "Case-insensitive substring to match on resource/testTag id"),
            "gone" to prop("boolean", "Wait until NO element matches instead of waiting for appearance (default false)"),
            "timeout_ms" to prop("integer", "Maximum wait time in ms, 500-60000 (default 10000)"),
            "poll_ms" to prop("integer", "Polling interval in ms, 100-2000 (default 300)"),
            "all_windows" to prop("boolean", "Search across all app windows/dialogs (default true)")
        ))
    }

    private fun executeTool(name: String, args: JSONObject): JSONObject {
        val b = backend ?: return toolError("AntiGem Box host backend is not initialized yet.")
        return try {
            when (name) {
                "box_status" -> toolJson(b.getBoxStatus())
                "box_run_self_tests" -> toolJson(b.runSelfTests())
                "box_list_spaces" -> toolJson(JSONObject().put("spaces", b.listSpaces()))
                "box_create_space" -> toolJson(b.createSpace())
                "box_delete_space" -> toolJson(b.deleteSpace(args.getInt("space_id")))
                "box_list_host_apps" -> toolJson(
                    JSONObject().put(
                        "apps",
                        b.listHostApps(args.optString("filter", ""), args.optBoolean("include_system", false)),
                    )
                )
                "box_clone_app" -> toolJson(b.cloneHostApp(args.getString("package"), args.optInt("space_id", 0)))
                "box_install_apk" -> toolJson(b.installApkPath(args.getString("path"), args.optInt("space_id", 0)))
                "box_list_cloned_apps" -> {
                    val sid = args.optInt("space_id", 0)
                    toolJson(JSONObject().put("space_id", sid).put("apps", b.listClonedApps(sid)))
                }
                "box_launch_app" -> toolJson(b.launchApp(args.getString("package"), args.optInt("space_id", 0)))
                "box_stop_app" -> toolJson(b.stopApp(args.getString("package"), args.optInt("space_id", 0)))
                "box_uninstall_app" -> toolJson(b.uninstallApp(args.getString("package"), args.optInt("space_id", 0)))
                "box_list_xposed_modules" -> toolJson(JSONObject().put("modules", b.listXposedModules()))
                "box_set_xposed_config" -> toolJson(b.setXposedConfig(args))
                "box_get_xposed_logs" -> toolJson(
                    JSONObject().put(
                        "logs",
                        b.getXposedLogs(args.optString("tag", ""), args.optInt("limit", 60).coerceIn(1, 300)),
                    )
                )
                "box_set_device_profile" -> toolJson(b.getOrSetDeviceProfile(args))
                "box_get_xposed_prefs" -> {
                    val modPkg = args.getString("module_package")
                    val prefName = args.optString("pref_name", "").ifBlank { "${modPkg}_preferences" }
                    toolJson(b.getXposedPrefs(modPkg, prefName))
                }
                "box_set_xposed_prefs" -> {
                    val modPkg = args.getString("module_package")
                    val prefName = args.optString("pref_name", "").ifBlank { "${modPkg}_preferences" }
                    val values = args.getJSONObject("values")
                    val merge = args.optBoolean("merge", true)
                    toolJson(b.setXposedPrefs(modPkg, prefName, values, merge))
                }
                "box_push_media" -> toolJson(b.pushMedia(args))
                "box_list_media" -> toolJson(b.listMedia(args.optInt("space_id", 0)))

                "app_list_active" -> {
                    val arr = JSONArray()
                    for (ch in AutomationChannelRegistry.list()) {
                        arr.put(JSONObject().apply {
                            put("space_id", ch.spaceId)
                            put("package", ch.packageName)
                            put("process", ch.processName)
                            put("pid", ch.pid)
                            put("top_activity", ch.topActivity)
                            put("last_active_ms", ch.lastActiveMs)
                        })
                    }
                    toolJson(JSONObject().put("active_apps", arr))
                }

                "app_inspect" -> dispatchToApp(args, AutomationProtocol.TX_INSPECT)
                "app_get_ui_tree" -> dispatchToApp(args, AutomationProtocol.TX_GET_UI_TREE)
                "app_screenshot" -> dispatchScreenshot(args)
                "app_tap" -> dispatchToApp(args, AutomationProtocol.TX_TAP)
                "app_type_text" -> dispatchToApp(args, AutomationProtocol.TX_TYPE_TEXT)
                "app_scroll" -> dispatchToApp(args, AutomationProtocol.TX_SWIPE)
                "app_press_key" -> dispatchToApp(args, AutomationProtocol.TX_PRESS_KEY)
                "app_wait_for" -> dispatchWaitFor(args)

                else -> toolError("Unknown tool: $name")
            }
        } catch (t: Throwable) {
            toolError("${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun resolveChannel(args: JSONObject) = AutomationChannelRegistry.resolve(
        packageName = args.optString("package", "").ifBlank { null },
        spaceId = if (args.has("space_id") && !args.isNull("space_id")) args.optInt("space_id") else null,
    )

    private fun dispatchToApp(args: JSONObject, txCode: Int): JSONObject {
        val ch = resolveChannel(args)
            ?: return toolError("No active cloned app connected. Launch a cloned app first with box_launch_app, or check app_list_active.")
        val res = AutomationChannelClient.call(ch, txCode, args)
        return if (res.optBoolean("ok", false)) toolJson(res) else toolError(res.optString("error", res.toString()))
    }

    private fun dispatchWaitFor(args: JSONObject): JSONObject {
        val textQ = args.optString("text", "").trim()
        val descQ = args.optString("desc", "").trim()
        val resIdQ = args.optString("res_id", "").trim()
        if (textQ.isEmpty() && descQ.isEmpty() && resIdQ.isEmpty()) {
            return toolError("Provide at least one of: text, desc, or res_id.")
        }
        val waitGone = args.optBoolean("gone", false)
        val timeoutMs = args.optLong("timeout_ms", 10_000L).coerceIn(500L, 60_000L)
        val pollMs = args.optLong("poll_ms", 300L).coerceIn(100L, 2_000L)
        val treeArgs = JSONObject().apply {
            put("all_windows", args.optBoolean("all_windows", true))
            put("max_elements", 300)
        }

        val startMs = System.currentTimeMillis()
        var lastActivity = ""
        var polls = 0

        while (true) {
            val ch = resolveChannel(args)
            if (ch != null) {
                polls++
                val res = AutomationChannelClient.call(ch, AutomationProtocol.TX_GET_UI_TREE, treeArgs)
                if (res.optBoolean("ok", false)) {
                    lastActivity = res.optString("activity", lastActivity)
                    val elems = res.optJSONArray("elements") ?: JSONArray()
                    val matched = JSONArray()
                    for (i in 0 until elems.length()) {
                        val el = elems.optJSONObject(i) ?: continue
                        val textOk = textQ.isEmpty() ||
                            el.optString("text", "").contains(textQ, ignoreCase = true) ||
                            el.optString("hint", "").contains(textQ, ignoreCase = true)
                        val descOk = descQ.isEmpty() ||
                            el.optString("desc", "").contains(descQ, ignoreCase = true)
                        val resOk = resIdQ.isEmpty() ||
                            el.optString("res_id", "").contains(resIdQ, ignoreCase = true)
                        if (textOk && descOk && resOk) {
                            matched.put(el)
                        }
                    }
                    val elapsed = System.currentTimeMillis() - startMs
                    if (!waitGone && matched.length() > 0) {
                        return toolJson(JSONObject().apply {
                            put("ok", true)
                            put("matched", true)
                            put("gone", false)
                            put("elapsed_ms", elapsed)
                            put("polls", polls)
                            put("space_id", ch.spaceId)
                            put("package", ch.packageName)
                            put("activity", lastActivity)
                            put("match_count", matched.length())
                            put("matches", matched)
                        })
                    }
                    if (waitGone && matched.length() == 0) {
                        return toolJson(JSONObject().apply {
                            put("ok", true)
                            put("matched", false)
                            put("gone", true)
                            put("elapsed_ms", elapsed)
                            put("polls", polls)
                            put("space_id", ch.spaceId)
                            put("package", ch.packageName)
                            put("activity", lastActivity)
                        })
                    }
                }
            }
            val elapsed = System.currentTimeMillis() - startMs
            if (elapsed >= timeoutMs) {
                val targetDesc = listOfNotNull(
                    textQ.takeIf { it.isNotEmpty() }?.let { "text='$it'" },
                    descQ.takeIf { it.isNotEmpty() }?.let { "desc='$it'" },
                    resIdQ.takeIf { it.isNotEmpty() }?.let { "res_id='$it'" },
                ).joinToString(", ")
                val mode = if (waitGone) "disappear" else "appear"
                return toolError("Timed out after ${elapsed}ms waiting for ($targetDesc) to $mode (polls=$polls, activity=$lastActivity)")
            }
            Thread.sleep(minOf(pollMs, timeoutMs - elapsed))
        }
    }

    private fun dispatchScreenshot(args: JSONObject): JSONObject {
        val ch = resolveChannel(args)
            ?: return toolError("No active cloned app connected. Launch a cloned app first with box_launch_app.")
        val res = AutomationChannelClient.call(ch, AutomationProtocol.TX_SCREENSHOT, args)
        if (!res.optBoolean("ok", false)) {
            return toolError(res.optString("error", "Screenshot failed"))
        }
        val b64 = res.optString("base64", "")
        val mime = res.optString("mime_type", "image/jpeg")
        val meta = "Screenshot of ${res.optString("package")} (Space ${res.optInt("space_id")}): " +
            "image=${res.optInt("width")}x${res.optInt("height")}, screen=${res.optInt("screen_width")}x${res.optInt("screen_height")}"
        return JSONObject().put(
            "content",
            JSONArray()
                .put(JSONObject().put("type", "image").put("data", b64).put("mimeType", mime))
                .put(JSONObject().put("type", "text").put("text", meta)),
        )
    }

    private fun recordCall(name: String, args: JSONObject, durationMs: Long, result: JSONObject) {
        val isErr = result.optBoolean("isError", false)
        val preview = runCatching {
            val content = result.optJSONArray("content")
            if (content != null && content.length() > 0) {
                val first = content.getJSONObject(content.length() - 1)
                first.optString("text", "[${first.optString("type")}]").take(140)
            } else ""
        }.getOrDefault("")
        val entry = McpCallLog(
            id = callSeq.incrementAndGet(),
            timestampMs = System.currentTimeMillis(),
            toolName = name,
            argsSummary = args.toString().take(120),
            durationMs = durationMs,
            isError = isErr,
            resultPreview = preview,
        )
        val snap: List<McpCallLog>
        synchronized(logLock) {
            if (callBuffer.size >= MAX_LOG_ITEMS) callBuffer.removeFirst()
            callBuffer.addLast(entry)
            snap = callBuffer.toList()
        }
        _callLogs.value = snap
    }

    private fun okResponse(id: Any, result: JSONObject) = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun errorResponse(id: Any, code: Int, message: String) = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", JSONObject().put("code", code).put("message", message))
    }

    private fun toolJson(obj: JSONObject) = JSONObject().put(
        "content",
        JSONArray().put(JSONObject().put("type", "text").put("text", obj.toString(2))),
    )

    private fun toolError(message: String) = JSONObject().apply {
        put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
        put("isError", true)
    }

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type)
        put("description", description)
        if (enum != null) put("enum", JSONArray(enum))
    }

    private fun tool(
        name: String,
        description: String,
        required: List<String> = emptyList(),
        vararg props: Pair<String, JSONObject>,
    ) = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            if (required.isNotEmpty()) put("required", JSONArray(required))
        })
    }
}
