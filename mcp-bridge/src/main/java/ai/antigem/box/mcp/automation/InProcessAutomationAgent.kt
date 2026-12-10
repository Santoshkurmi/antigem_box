package ai.antigem.box.mcp.automation

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.Checkable
import android.widget.EditText
import android.widget.TextView
import ai.antigem.box.lsplant.LSPlantEngine
import ai.antigem.box.xposed.UnifiedHookRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * In-process isolated automation agent attached inside each cloned virtual app process (`:p0..:p49`).
 *
 * Exposes View + Jetpack Compose UI tree inspection, `PixelCopy` window screenshots, and direct
 * `MotionEvent` / `EditText` / `KeyEvent` input injection over Binder — with ZERO global
 * AccessibilityService, ZERO Root, and ZERO visibility into any other app on the phone.
 */
object InProcessAutomationAgent {
    private const val TAG = "InProcessAuto"

    private val attached = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ipcExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "box-auto-ipc").apply { isDaemon = true }
    }
    private val pixelCopyThread by lazy {
        HandlerThread("box-pixelcopy").apply { start() }
    }
    private val pixelCopyHandler by lazy { Handler(pixelCopyThread.looper) }

    @Volatile private var spaceId: Int = 0
    @Volatile private var packageName: String = ""
    @Volatile private var processName: String = ""
    @Volatile private var hostAppContext: Context? = null
    @Volatile private var guestAppContext: Context? = null
    @Volatile private var resumedActivityRef: WeakReference<Activity>? = null

    private val cachedViews = ConcurrentHashMap<String, WeakReference<View>>()
    private val cachedBounds = ConcurrentHashMap<String, Rect>()

    private val channelBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in AutomationProtocol.TX_INSPECT..AutomationProtocol.TX_PRESS_KEY) {
                return super.onTransact(code, data, reply, flags)
            }
            data.enforceInterface(AutomationProtocol.DESCRIPTOR)
            val argJson = data.readString().orEmpty()
            val response = try {
                val args = if (argJson.isBlank()) JSONObject() else JSONObject(argJson)
                when (code) {
                    AutomationProtocol.TX_INSPECT -> handleInspect()
                    AutomationProtocol.TX_GET_UI_TREE -> handleGetUiTree(args)
                    AutomationProtocol.TX_SCREENSHOT -> handleScreenshot(args)
                    AutomationProtocol.TX_TAP -> handleTap(args)
                    AutomationProtocol.TX_TYPE_TEXT -> handleTypeText(args)
                    AutomationProtocol.TX_SWIPE -> handleSwipe(args)
                    AutomationProtocol.TX_PRESS_KEY -> handlePressKey(args)
                    else -> err("Unsupported transaction $code")
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Transaction $code failed", t)
                err("${t.javaClass.simpleName}: ${t.message}")
            }
            reply?.writeNoException()
            reply?.writeString(response.toString())
            return true
        }
    }

    fun attach(
        hostContext: Context,
        guestContext: Context,
        pkg: String,
        proc: String,
        userId: Int,
    ) {
        hostAppContext = hostContext
        guestAppContext = guestContext
        packageName = pkg
        processName = proc
        spaceId = userId

        if (attached.compareAndSet(false, true)) {
            registerChannelWithHost(hostContext)
        }
    }

    fun bindApplication(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                resumedActivityRef = WeakReference(activity)
                notifyResumed(activity.javaClass.name)
            }

            override fun onActivityStarted(activity: Activity) {
                if (resumedActivityRef?.get() == null) {
                    resumedActivityRef = WeakReference(activity)
                }
            }

            override fun onActivityDestroyed(activity: Activity) {
                if (resumedActivityRef?.get() === activity) {
                    resumedActivityRef = null
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        })
    }

    private fun registerChannelWithHost(hostCtx: Context) {
        ipcExecutor.execute {
            runCatching {
                val uri = Uri.parse("content://${AutomationProtocol.authority(hostCtx.packageName)}")
                val extras = Bundle().apply {
                    putInt(AutomationProtocol.EXTRA_SPACE_ID, spaceId)
                    putString(AutomationProtocol.EXTRA_PACKAGE, packageName)
                    putString(AutomationProtocol.EXTRA_PROCESS, processName)
                    putInt(AutomationProtocol.EXTRA_PID, Process.myPid())
                    putBinder(AutomationProtocol.EXTRA_CHANNEL, channelBinder)
                }
                hostCtx.contentResolver.call(uri, AutomationProtocol.METHOD_REGISTER_CHANNEL, null, extras)
            }.onFailure {
                Log.w(TAG, "Failed registering automation channel: ${it.message}")
            }
        }
    }

    private fun notifyResumed(activityName: String) {
        val hostCtx = hostAppContext ?: return
        ipcExecutor.execute {
            runCatching {
                val uri = Uri.parse("content://${AutomationProtocol.authority(hostCtx.packageName)}")
                val extras = Bundle().apply {
                    putInt(AutomationProtocol.EXTRA_SPACE_ID, spaceId)
                    putString(AutomationProtocol.EXTRA_PACKAGE, packageName)
                    putString(AutomationProtocol.EXTRA_PROCESS, processName)
                    putInt(AutomationProtocol.EXTRA_PID, Process.myPid())
                    putString(AutomationProtocol.EXTRA_ACTIVITY, activityName)
                    putBinder(AutomationProtocol.EXTRA_CHANNEL, channelBinder)
                }
                hostCtx.contentResolver.call(uri, AutomationProtocol.METHOD_NOTIFY_RESUMED, null, extras)
            }
        }
    }

    // ---------------- Handlers ----------------

    private fun handleInspect(): JSONObject {
        val activity = currentActivity()
        val roots = onMainSync(3_000) { findRootViews() }.orEmpty()
        val androidId = runCatching {
            val ctx = activity ?: guestAppContext
            if (ctx != null) Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) else null
        }.getOrNull().orEmpty()

        return JSONObject().apply {
            put("ok", true)
            put("space_id", spaceId)
            put("package", packageName)
            put("process", processName)
            put("pid", Process.myPid())
            put("top_activity", activity?.javaClass?.name ?: "")
            put("window_count", roots.size)
            put("lsplant_ready", LSPlantEngine.isReady)
            put("active_hooks", UnifiedHookRegistry.hookedMethodCount)
            put("hook_dispatches", UnifiedHookRegistry.totalInvocations)
            put("build_manufacturer", Build.MANUFACTURER)
            put("build_model", Build.MODEL)
            put("android_id", androidId)
        }
    }

    private fun handleGetUiTree(args: JSONObject): JSONObject {
        val filter = args.optString("filter", "").trim()
        val allWindows = args.optBoolean("all_windows", false)
        val maxElements = args.optInt("max_elements", 250).coerceIn(10, 1000)

        return onMainSync(5_000) {
            val roots = findRootViews()
            if (roots.isEmpty()) {
                return@onMainSync err("No active windows found inside $packageName (Space $spaceId). Launch or foreground the app first.")
            }

            cachedViews.clear()
            cachedBounds.clear()

            val targetRoots = if (allWindows) roots else listOf(roots.last())
            val elements = JSONArray()
            val counter = AtomicInteger(0)

            for ((winIdx, root) in targetRoots.withIndex()) {
                walkViewTree(
                    view = root,
                    windowIndex = winIdx,
                    filter = filter,
                    maxElements = maxElements,
                    counter = counter,
                    out = elements,
                )
            }

            val topRoot = roots.last()
            val loc = IntArray(2)
            topRoot.getLocationOnScreen(loc)

            JSONObject().apply {
                put("ok", true)
                put("space_id", spaceId)
                put("package", packageName)
                put("activity", currentActivity()?.javaClass?.name ?: "")
                put("window_count", roots.size)
                put("screen_width", topRoot.width)
                put("screen_height", topRoot.height)
                put("element_count", elements.length())
                put("elements", elements)
            }
        } ?: err("Timed out reading UI tree on main thread")
    }

    private fun walkViewTree(
        view: View,
        windowIndex: Int,
        filter: String,
        maxElements: Int,
        counter: AtomicInteger,
        out: JSONArray,
    ) {
        if (out.length() >= maxElements) return
        if (!view.isShown || view.width <= 0 || view.height <= 0) return

        // Detect Jetpack Compose AndroidComposeView and dump its SemanticsNode tree directly!
        if (view.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView") {
            val before = out.length()
            val addedCompose = walkComposeSemantics(view, windowIndex, filter, maxElements, counter, out)
            if (addedCompose && out.length() > before) return
        }
        // Universal fallback for R8-minified Compose, Flutter, WebView, and custom virtual view trees
        if (view.accessibilityNodeProvider != null) {
            if (walkVirtualNodeProvider(view, windowIndex, filter, maxElements, counter, out)) return
        }

        val text = (view as? TextView)?.text?.toString()?.trim().orEmpty()
        val hint = (view as? TextView)?.hint?.toString()?.trim().orEmpty()
        val desc = view.contentDescription?.toString()?.trim().orEmpty()
        val resId = resolveResourceName(view)
        val clickable = view.isClickable
        val editable = view is EditText
        val scrollable = view.canScrollVertically(1) || view.canScrollVertically(-1) ||
            view.canScrollHorizontally(1) || view.canScrollHorizontally(-1)
        val checked = (view as? Checkable)?.isChecked
        val isInteresting = clickable || editable || scrollable ||
            text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() || resId.isNotEmpty()

        if (isInteresting) {
            val matchesFilter = filter.isEmpty() ||
                text.contains(filter, true) ||
                hint.contains(filter, true) ||
                desc.contains(filter, true) ||
                resId.contains(filter, true) ||
                view.javaClass.simpleName.contains(filter, true)

            if (matchesFilter) {
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                val rect = Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
                val id = "e${counter.incrementAndGet()}"
                cachedViews[id] = WeakReference(view)
                cachedBounds[id] = rect

                out.put(JSONObject().apply {
                    put("id", id)
                    put("type", view.javaClass.simpleName)
                    if (resId.isNotEmpty()) put("res_id", resId)
                    if (text.isNotEmpty()) put("text", text.take(200))
                    if (hint.isNotEmpty()) put("hint", hint.take(120))
                    if (desc.isNotEmpty()) put("desc", desc.take(200))
                    put("cx", rect.centerX())
                    put("cy", rect.centerY())
                    put("bounds", JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom)))
                    if (clickable) put("clickable", true)
                    if (editable) put("editable", true)
                    if (scrollable) put("scrollable", true)
                    if (checked != null) put("checked", checked)
                    if (view.isFocused) put("focused", true)
                    if (windowIndex > 0) put("window", windowIndex)
                })
            }
        }

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (out.length() >= maxElements) break
                walkViewTree(view.getChildAt(i), windowIndex, filter, maxElements, counter, out)
            }
        }
    }

    /**
     * Reflects Jetpack Compose's `SemanticsOwner` inside `AndroidComposeView` so cloned Compose apps
     * expose full text, labels, roles, and bounds with zero AccessibilityService.
     */
    private fun walkComposeSemantics(
        composeView: View,
        windowIndex: Int,
        filter: String,
        maxElements: Int,
        counter: AtomicInteger,
        out: JSONArray,
    ): Boolean {
        return runCatching {
            val owner = composeView.javaClass.getMethod("getSemanticsOwner").invoke(composeView) ?: return false
            val rootNode = owner.javaClass.getMethod("getUnmergedRootSemanticsNode").invoke(owner) ?: return false
            val viewLoc = IntArray(2)
            composeView.getLocationOnScreen(viewLoc)

            fun visit(node: Any) {
                if (out.length() >= maxElements) return
                val config = runCatching { node.javaClass.getMethod("getConfig").invoke(node) }.getOrNull()
                val textList = mutableListOf<String>()
                var desc = ""
                var testTag = ""
                var clickable = false
                var editable = false
                var scrollable = false

                if (config is Iterable<*>) {
                    for (entry in config) {
                        val pair = entry as? Map.Entry<*, *> ?: continue
                        val keyName = runCatching { pair.key?.javaClass?.getMethod("getName")?.invoke(pair.key)?.toString() }
                            .getOrNull() ?: pair.key?.toString().orEmpty()
                        val value = pair.value
                        when (keyName) {
                            "Text" -> {
                                if (value is Iterable<*>) {
                                    value.forEach { item -> item?.toString()?.takeIf { it.isNotBlank() }?.let { textList += it } }
                                }
                            }
                            "EditableText" -> {
                                editable = true
                                value?.toString()?.takeIf { it.isNotBlank() }?.let { textList += it }
                            }
                            "ContentDescription" -> {
                                if (value is Iterable<*>) {
                                    desc = value.joinToString(", ") { it?.toString().orEmpty() }.trim()
                                }
                            }
                            "TestTag" -> testTag = value?.toString().orEmpty()
                            "OnClick" -> clickable = true
                            "SetText" -> editable = true
                            "ScrollBy" -> scrollable = true
                        }
                    }
                }

                val text = textList.joinToString(" ").trim()
                val isInteresting = clickable || editable || scrollable || text.isNotEmpty() || desc.isNotEmpty() || testTag.isNotEmpty()
                if (isInteresting) {
                    val matchesFilter = filter.isEmpty() ||
                        text.contains(filter, true) ||
                        desc.contains(filter, true) ||
                        testTag.contains(filter, true)
                    if (matchesFilter) {
                        val rectObj = runCatching { node.javaClass.getMethod("getBoundsInRoot").invoke(node) }.getOrNull()
                        if (rectObj != null) {
                            val left = (rectObj.javaClass.getMethod("getLeft").invoke(rectObj) as Float).roundToInt() + viewLoc[0]
                            val top = (rectObj.javaClass.getMethod("getTop").invoke(rectObj) as Float).roundToInt() + viewLoc[1]
                            val right = (rectObj.javaClass.getMethod("getRight").invoke(rectObj) as Float).roundToInt() + viewLoc[0]
                            val bottom = (rectObj.javaClass.getMethod("getBottom").invoke(rectObj) as Float).roundToInt() + viewLoc[1]
                            if (right > left && bottom > top) {
                                val rect = Rect(left, top, right, bottom)
                                val id = "e${counter.incrementAndGet()}"
                                cachedViews[id] = WeakReference(composeView)
                                cachedBounds[id] = rect
                                out.put(JSONObject().apply {
                                    put("id", id)
                                    put("type", "ComposeNode")
                                    if (testTag.isNotEmpty()) put("res_id", testTag)
                                    if (text.isNotEmpty()) put("text", text.take(200))
                                    if (desc.isNotEmpty()) put("desc", desc.take(200))
                                    put("cx", rect.centerX())
                                    put("cy", rect.centerY())
                                    put("bounds", JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom)))
                                    if (clickable) put("clickable", true)
                                    if (editable) put("editable", true)
                                    if (scrollable) put("scrollable", true)
                                    if (windowIndex > 0) put("window", windowIndex)
                                })
                            }
                        }
                    }
                }

                val children = runCatching { node.javaClass.getMethod("getChildren").invoke(node) as? List<*> }.getOrNull().orEmpty()
                for (child in children) {
                    if (child != null) visit(child)
                }
            }

            visit(rootNode)
            true
        }.getOrDefault(false)
    }

    /**
     * Walks any in-process [android.view.accessibility.AccessibilityNodeProvider] (e.g. R8-minified
     * Jetpack Compose `AndroidComposeView`, Flutter, WebView) with ZERO system AccessibilityService.
     */
    private fun walkVirtualNodeProvider(
        hostView: View,
        windowIndex: Int,
        filter: String,
        maxElements: Int,
        counter: AtomicInteger,
        out: JSONArray,
    ): Boolean {
        val provider = hostView.accessibilityNodeProvider ?: return false
        return runCatching {
            val rootInfo = provider.createAccessibilityNodeInfo(
                android.view.accessibility.AccessibilityNodeProvider.HOST_VIEW_ID
            ) ?: return false
            val infoCls = android.view.accessibility.AccessibilityNodeInfo::class.java
            val getChildIdMethod = infoCls.getMethod("getChildId", Int::class.javaPrimitiveType)
            val getVirtualIdMethod = runCatching {
                infoCls.getMethod("getVirtualDescendantId", Long::class.javaPrimitiveType)
            }.getOrNull()

            val beforeCount = out.length()
            val visited = HashSet<Int>()

            fun visit(info: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
                if (out.length() >= maxElements || depth > 48) return
                val text = info.text?.toString()?.trim().orEmpty()
                val desc = info.contentDescription?.toString()?.trim().orEmpty()
                val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    info.hintText?.toString()?.trim().orEmpty()
                } else ""
                val resId = info.viewIdResourceName?.substringAfter('/', "") ?: ""
                val clickable = info.isClickable
                val editable = info.isEditable
                val scrollable = info.isScrollable
                val checkable = info.isCheckable
                val isInteresting = clickable || editable || scrollable ||
                    text.isNotEmpty() || desc.isNotEmpty() || hint.isNotEmpty() || resId.isNotEmpty()

                if (isInteresting && depth > 0) {
                    val matchesFilter = filter.isEmpty() ||
                        text.contains(filter, true) ||
                        hint.contains(filter, true) ||
                        desc.contains(filter, true) ||
                        resId.contains(filter, true)
                    if (matchesFilter) {
                        val rect = Rect()
                        info.getBoundsInScreen(rect)
                        if (rect.width() > 0 && rect.height() > 0) {
                            val id = "e${counter.incrementAndGet()}"
                            cachedViews[id] = WeakReference(hostView)
                            cachedBounds[id] = rect
                            val shortType = info.className?.toString()?.substringAfterLast('.') ?: "VirtualNode"
                            out.put(JSONObject().apply {
                                put("id", id)
                                put("type", shortType)
                                if (resId.isNotEmpty()) put("res_id", resId)
                                if (text.isNotEmpty()) put("text", text.take(200))
                                if (hint.isNotEmpty()) put("hint", hint.take(120))
                                if (desc.isNotEmpty()) put("desc", desc.take(200))
                                put("cx", rect.centerX())
                                put("cy", rect.centerY())
                                put("bounds", JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom)))
                                if (clickable) put("clickable", true)
                                if (editable) put("editable", true)
                                if (scrollable) put("scrollable", true)
                                if (checkable) put("checked", info.isChecked)
                                if (info.isFocused) put("focused", true)
                                if (windowIndex > 0) put("window", windowIndex)
                            })
                        }
                    }
                }

                val childCount = info.childCount
                for (i in 0 until childCount) {
                    if (out.length() >= maxElements) break
                    val childNodeId = (getChildIdMethod.invoke(info, i) as? Long) ?: continue
                    val virtualId = if (getVirtualIdMethod != null) {
                        (getVirtualIdMethod.invoke(null, childNodeId) as? Int) ?: continue
                    } else {
                        (childNodeId ushr 32).toInt()
                    }
                    if (virtualId == -1 || virtualId == Int.MAX_VALUE || !visited.add(virtualId)) continue
                    val childInfo = runCatching { provider.createAccessibilityNodeInfo(virtualId) }.getOrNull() ?: continue
                    visit(childInfo, depth + 1)
                }
            }

            visit(rootInfo, 0)
            out.length() > beforeCount
        }.getOrDefault(false)
    }

    private fun handleScreenshot(args: JSONObject): JSONObject {
        val maxWidth = args.optInt("max_width", 720).coerceIn(240, 1440)
        val quality = args.optInt("quality", 70).coerceIn(10, 100)

        val captureInfo = onMainSync(4_000) {
            val activity = currentActivity()
            val window: Window? = activity?.window
            val root = window?.decorView ?: findRootViews().lastOrNull()
                ?: return@onMainSync null
            Triple(window, root, root.width to root.height)
        } ?: return err("No active window to screenshot in $packageName (Space $spaceId)")

        val (window, root, dims) = captureInfo
        val (w, h) = dims
        if (w <= 0 || h <= 0) return err("Window has zero size (${w}x$h)")

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        var captured = false

        if (window != null) {
            val latch = CountDownLatch(1)
            val resultRef = AtomicInteger(-1)
            runCatching {
                PixelCopy.request(window, bitmap, { copyResult ->
                    resultRef.set(copyResult)
                    latch.countDown()
                }, pixelCopyHandler)
                latch.await(3, TimeUnit.SECONDS)
                captured = (resultRef.get() == PixelCopy.SUCCESS)
            }
        }

        if (!captured) {
            captured = onMainSync(3_000) {
                runCatching {
                    val canvas = Canvas(bitmap)
                    root.draw(canvas)
                    true
                }.getOrDefault(false)
            } ?: false
        }

        if (!captured) {
            bitmap.recycle()
            return err("Failed capturing window screenshot via PixelCopy and View.draw")
        }

        val scaled = if (w > maxWidth) {
            val newH = (h.toFloat() * maxWidth / w).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, maxWidth, newH, true).also { bitmap.recycle() }
        } else {
            bitmap
        }

        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        val sw = scaled.width
        val sh = scaled.height
        scaled.recycle()

        return JSONObject().apply {
            put("ok", true)
            put("mime_type", "image/jpeg")
            put("base64", b64)
            put("width", sw)
            put("height", sh)
            put("screen_width", w)
            put("screen_height", h)
            put("space_id", spaceId)
            put("package", packageName)
        }
    }

    private fun handleTap(args: JSONObject): JSONObject {
        val elementId = args.optString("element_id", "").trim()
        val longPress = args.optBoolean("long_press", false)
        val hasCoords = args.has("x") && args.has("y")

        val targetPoint: Pair<Float, Float>
        var targetView: View? = null

        if (elementId.isNotEmpty()) {
            val rect = cachedBounds[elementId]
                ?: return err("Unknown element_id '$elementId'. Call app_get_ui_tree first.")
            targetView = cachedViews[elementId]?.get()
            targetPoint = rect.centerX().toFloat() to rect.centerY().toFloat()
        } else if (hasCoords) {
            targetPoint = args.getDouble("x").toFloat() to args.getDouble("y").toFloat()
        } else {
            return err("Provide either element_id or x and y coordinates.")
        }

        val root = onMainSync(3_000) { findRootViews().lastOrNull() }
            ?: return err("No active window in $packageName")

        val downTime = SystemClock.uptimeMillis()
        val loc = IntArray(2)
        onMainSync(2_000) {
            root.getLocationOnScreen(loc)
            val lx = targetPoint.first - loc[0]
            val ly = targetPoint.second - loc[1]
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, lx, ly, 0)
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            root.dispatchTouchEvent(down)
            down.recycle()
        }

        Thread.sleep(if (longPress) 650L else 45L)

        onMainSync(2_000) {
            val lx = targetPoint.first - loc[0]
            val ly = targetPoint.second - loc[1]
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, lx, ly, 0)
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            val handled = root.dispatchTouchEvent(up)
            up.recycle()
            if (!handled && targetView != null && targetView.isAttachedToWindow) {
                if (longPress) targetView.performLongClick() else targetView.performClick()
            }
        }

        return JSONObject().apply {
            put("ok", true)
            put("action", if (longPress) "long_press" else "tap")
            if (elementId.isNotEmpty()) put("element_id", elementId)
            put("x", targetPoint.first.roundToInt())
            put("y", targetPoint.second.roundToInt())
        }
    }

    private fun handleTypeText(args: JSONObject): JSONObject {
        val text = args.optString("text", "")
        val elementId = args.optString("element_id", "").trim()
        val append = args.optBoolean("append", false)
        val submit = args.optBoolean("submit", false)

        // If targeting a non-EditText element (e.g. Jetpack Compose BasicTextField / OutlinedTextField),
        // tap it first so Compose focuses the field and binds its InputConnection session.
        if (elementId.isNotEmpty()) {
            val cachedView = cachedViews[elementId]?.get()
            val cachedRect = cachedBounds[elementId]
            if (cachedView !is EditText && cachedRect != null) {
                handleTap(JSONObject().put("x", cachedRect.centerX()).put("y", cachedRect.centerY()))
                Thread.sleep(150L)
            }
        }

        return onMainSync(4_000) {
            val root = findRootViews().lastOrNull() ?: return@onMainSync err("No active window")
            val explicitView = if (elementId.isNotEmpty()) cachedViews[elementId]?.get() else null
            val editText = (explicitView as? EditText)
                ?: (root.findFocus() as? EditText)
                ?: if (elementId.isEmpty()) findFirstEditText(root) else null

            if (editText != null && editText.isAttachedToWindow) {
                editText.requestFocus()
                if (append) {
                    editText.append(text)
                } else {
                    editText.setText(text)
                }
                editText.setSelection(editText.text?.length ?: 0)
                if (submit) {
                    editText.onEditorAction(EditorInfo.IME_ACTION_DONE)
                    editText.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    editText.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
                return@onMainSync JSONObject().apply {
                    put("ok", true)
                    put("mode", "EditText")
                    put("length", text.length)
                    put("submitted", submit)
                }
            }

            // Jetpack Compose BasicTextField / OutlinedTextField / WebView: InputConnection.commitText
            val candidateViews = listOfNotNull(
                explicitView,
                root.findFocus(),
                findFirstComposeOrInputView(root),
                root,
            ).distinct()

            for (candidate in candidateViews) {
                if (!candidate.isAttachedToWindow) continue
                val editorInfo = EditorInfo()
                val ic = runCatching { candidate.onCreateInputConnection(editorInfo) }.getOrNull()
                if (ic != null) {
                    ic.beginBatchEdit()
                    if (!append) {
                        val before = runCatching { ic.getTextBeforeCursor(4096, 0)?.length ?: 0 }.getOrDefault(0)
                        val after = runCatching { ic.getTextAfterCursor(4096, 0)?.length ?: 0 }.getOrDefault(0)
                        if (before > 0 || after > 0) {
                            ic.deleteSurroundingText(before, after)
                        } else {
                            runCatching { ic.performContextMenuAction(android.R.id.selectAll) }
                        }
                    }
                    ic.commitText(text, 1)
                    ic.endBatchEdit()
                    if (submit) {
                        val action = (editorInfo.imeOptions and EditorInfo.IME_MASK_ACTION)
                            .takeIf { it != EditorInfo.IME_ACTION_NONE && it != EditorInfo.IME_ACTION_UNSPECIFIED }
                            ?: EditorInfo.IME_ACTION_DONE
                        ic.performEditorAction(action)
                    }
                    return@onMainSync JSONObject().apply {
                        put("ok", true)
                        put("mode", "InputConnection")
                        put("length", text.length)
                        put("submitted", submit)
                    }
                }
            }

            // Final fallback: dispatch KeyEvents via KeyCharacterMap
            val targetView = explicitView ?: root.findFocus() ?: root
            targetView.requestFocus()
            val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
            val events = kcm.getEvents(text.toCharArray()) ?: emptyArray()
            for (ev in events) {
                root.dispatchKeyEvent(ev)
            }
            if (submit) {
                root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            }
            JSONObject().apply {
                put("ok", true)
                put("mode", "KeyEvents")
                put("length", text.length)
                put("submitted", submit)
            }
        } ?: err("Timed out typing text")
    }

    private fun findFirstComposeOrInputView(v: View): View? {
        if (v.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView" || v.accessibilityNodeProvider != null) {
            return v
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                findFirstComposeOrInputView(v.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun handleSwipe(args: JSONObject): JSONObject {
        val rootInfo = onMainSync(3_000) {
            val r = findRootViews().lastOrNull() ?: return@onMainSync null
            val loc = IntArray(2)
            r.getLocationOnScreen(loc)
            Triple(r, loc, r.width to r.height)
        } ?: return err("No active window in $packageName")

        val (root, loc, dims) = rootInfo
        val (w, h) = dims
        val direction = args.optString("direction", "").lowercase().trim()
        val distance = args.optDouble("distance", 0.55).coerceIn(0.1, 0.9).toFloat()
        val durationMs = args.optLong("duration_ms", 320L).coerceIn(80L, 3000L)

        val (x1, y1, x2, y2) = if (direction.isNotEmpty()) {
            val cx = loc[0] + w * 0.5f
            val cy = loc[1] + h * 0.5f
            val dx = w * distance * 0.5f
            val dy = h * distance * 0.5f
            when (direction) {
                "down" -> listOf(cx, cy + dy, cx, cy - dy)
                "up" -> listOf(cx, cy - dy, cx, cy + dy)
                "left" -> listOf(cx - dx, cy, cx + dx, cy)
                "right" -> listOf(cx + dx, cy, cx - dx, cy)
                else -> return err("Invalid direction '$direction' (use up, down, left, right)")
            }
        } else {
            listOf(
                args.getDouble("x1").toFloat(),
                args.getDouble("y1").toFloat(),
                args.getDouble("x2").toFloat(),
                args.getDouble("y2").toFloat(),
            )
        }

        val steps = 12
        val stepDelay = (durationMs / steps).coerceAtLeast(8L)
        val downTime = SystemClock.uptimeMillis()

        onMainSync(2_000) {
            val ev = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x1 - loc[0], y1 - loc[1], 0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            root.dispatchTouchEvent(ev)
            ev.recycle()
        }

        for (i in 1..steps) {
            Thread.sleep(stepDelay)
            val f = i.toFloat() / steps
            val cx = x1 + (x2 - x1) * f
            val cy = y1 + (y2 - y1) * f
            onMainSync(2_000) {
                val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, cx - loc[0], cy - loc[1], 0)
                ev.source = InputDevice.SOURCE_TOUCHSCREEN
                root.dispatchTouchEvent(ev)
                ev.recycle()
            }
        }

        onMainSync(2_000) {
            val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2 - loc[0], y2 - loc[1], 0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            root.dispatchTouchEvent(ev)
            ev.recycle()
        }

        return JSONObject().apply {
            put("ok", true)
            put("from", JSONArray(listOf(x1.roundToInt(), y1.roundToInt())))
            put("to", JSONArray(listOf(x2.roundToInt(), y2.roundToInt())))
            put("duration_ms", durationMs)
        }
    }

    private fun handlePressKey(args: JSONObject): JSONObject {
        val raw = args.optString("key", "").trim().uppercase()
        if (raw.isEmpty()) return err("key is required (e.g. BACK, ENTER, DEL)")

        val keyCode = raw.toIntOrNull() ?: run {
            val normalized = if (raw.startsWith("KEYCODE_")) raw else "KEYCODE_$raw"
            KeyEvent.keyCodeFromString(normalized)
        }
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            return err("Unknown key '$raw'")
        }

        return onMainSync(3_000) {
            val activity = currentActivity()
            if (keyCode == KeyEvent.KEYCODE_BACK && activity != null) {
                @Suppress("DEPRECATION")
                activity.onBackPressed()
                return@onMainSync JSONObject().apply {
                    put("ok", true)
                    put("key", "BACK")
                    put("mode", "onBackPressed")
                }
            }
            val root = activity?.window?.decorView ?: findRootViews().lastOrNull()
                ?: return@onMainSync err("No active window")
            root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            root.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            JSONObject().apply {
                put("ok", true)
                put("key", KeyEvent.keyCodeToString(keyCode))
                put("mode", "dispatchKeyEvent")
            }
        } ?: err("Timed out pressing key")
    }

    // ---------------- Window & View Reflection Helpers ----------------

    private fun currentActivity(): Activity? {
        resumedActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }?.let { return it }
        // Fallback: inspect ActivityThread.mActivities via reflection
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val thread = atClass.getMethod("currentActivityThread").invoke(null) ?: return null
            val field = atClass.getDeclaredField("mActivities").apply { isAccessible = true }
            val activities = field.get(thread) as? Map<*, *> ?: return null
            var fallback: Activity? = null
            for (record in activities.values) {
                if (record == null) continue
                val actField = record.javaClass.getDeclaredField("activity").apply { isAccessible = true }
                val act = actField.get(record) as? Activity ?: continue
                if (act.isFinishing || act.isDestroyed) continue
                fallback = act
                val pausedField = record.javaClass.getDeclaredField("paused").apply { isAccessible = true }
                if (!pausedField.getBoolean(record)) return act
            }
            fallback
        }.getOrNull()
    }

    private fun findRootViews(): List<View> {
        val fromWmg = runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val wmg = wmgClass.getMethod("getInstance").invoke(null) ?: return emptyList()
            val viewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            val raw = viewsField.get(wmg)
            val list = when (raw) {
                is List<*> -> raw.filterIsInstance<View>()
                is Array<*> -> raw.filterIsInstance<View>()
                else -> emptyList()
            }
            list.filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrDefault(emptyList())

        if (fromWmg.isNotEmpty()) return fromWmg
        val actView = currentActivity()?.window?.decorView
        return if (actView != null && actView.isShown) listOf(actView) else emptyList()
    }

    private fun findFirstEditText(view: View): EditText? {
        if (view is EditText && view.isShown) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findFirstEditText(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun resolveResourceName(view: View): String {
        val id = view.id
        if (id == View.NO_ID || id <= 0) return ""
        return runCatching { view.resources.getResourceEntryName(id) }.getOrDefault("")
    }

    private fun <T> onMainSync(timeoutMs: Long, block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return block()
        }
        val ref = AtomicReference<T?>()
        val errRef = AtomicReference<Throwable?>()
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                ref.set(block())
            } catch (t: Throwable) {
                errRef.set(t)
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) return null
        errRef.get()?.let { throw it }
        return ref.get()
    }

    private fun err(message: String): JSONObject = JSONObject().apply {
        put("ok", false)
        put("error", message)
    }
}
