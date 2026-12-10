package ai.antigem.box.mcp.automation

import android.os.IBinder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

object AutomationProtocol {
    const val DESCRIPTOR = "ai.antigem.box.mcp.IInProcessAutomation"
    const val METHOD_REGISTER_CHANNEL = "register_channel"
    const val METHOD_NOTIFY_RESUMED = "notify_resumed"

    const val EXTRA_SPACE_ID = "space_id"
    const val EXTRA_PACKAGE = "package"
    const val EXTRA_PROCESS = "process"
    const val EXTRA_PID = "pid"
    const val EXTRA_ACTIVITY = "activity"
    const val EXTRA_CHANNEL = "channel"

    const val TX_INSPECT = IBinder.FIRST_CALL_TRANSACTION + 1
    const val TX_GET_UI_TREE = IBinder.FIRST_CALL_TRANSACTION + 2
    const val TX_SCREENSHOT = IBinder.FIRST_CALL_TRANSACTION + 3
    const val TX_TAP = IBinder.FIRST_CALL_TRANSACTION + 4
    const val TX_TYPE_TEXT = IBinder.FIRST_CALL_TRANSACTION + 5
    const val TX_SWIPE = IBinder.FIRST_CALL_TRANSACTION + 6
    const val TX_PRESS_KEY = IBinder.FIRST_CALL_TRANSACTION + 7

    fun authority(hostPackageName: String): String = "$hostPackageName.mcp.automation"
}

data class ActiveAppChannel(
    val spaceId: Int,
    val packageName: String,
    val processName: String,
    val pid: Int,
    val topActivity: String,
    val lastActiveMs: Long,
    val binder: IBinder,
)

/**
 * Host-process registry of live in-process automation Binder channels from running cloned apps (`:p0..:p49`).
 */
object AutomationChannelRegistry {
    private val channels = ConcurrentHashMap<String, ActiveAppChannel>()
    private val _activeChannels = MutableStateFlow<List<ActiveAppChannel>>(emptyList())
    val activeChannels: StateFlow<List<ActiveAppChannel>> = _activeChannels.asStateFlow()

    @Volatile private var lastFocusedKey: String? = null

    private fun key(spaceId: Int, packageName: String) = "$spaceId:$packageName"

    fun register(
        spaceId: Int,
        packageName: String,
        processName: String,
        pid: Int,
        binder: IBinder,
    ) {
        val k = key(spaceId, packageName)
        val existing = channels[k]
        val isSecondaryProcess = processName.isNotEmpty() && processName != packageName && processName.contains(':')
        if (existing != null && existing.binder.isBinderAlive && existing.pid != pid && isSecondaryProcess) {
            // Never let headless child processes (e.g. Chromium :privileged_process0 / :sandboxed_process0)
            // overwrite a live main UI process channel. If a secondary process hosts an Activity,
            // markResumed() promotes its channel automatically.
            return
        }
        val entry = ActiveAppChannel(
            spaceId = spaceId,
            packageName = packageName,
            processName = processName,
            pid = pid,
            topActivity = if (existing != null && existing.pid == pid) existing.topActivity else "",
            lastActiveMs = System.currentTimeMillis(),
            binder = binder,
        )
        channels[k] = entry
        if (!isSecondaryProcess || lastFocusedKey == null) {
            lastFocusedKey = k
        }
        registerBinderDeath(k, binder)
        publish()
    }

    fun markResumed(
        spaceId: Int,
        packageName: String,
        activityName: String,
        processName: String = "",
        pid: Int = -1,
        binder: IBinder? = null,
    ) {
        val k = key(spaceId, packageName)
        val existing = channels[k]
        val entry = when {
            existing != null && (binder == null || existing.binder === binder) -> existing.copy(
                topActivity = activityName,
                lastActiveMs = System.currentTimeMillis(),
            )
            binder != null && binder.isBinderAlive -> {
                registerBinderDeath(k, binder)
                ActiveAppChannel(
                    spaceId = spaceId,
                    packageName = packageName,
                    processName = processName.ifEmpty { packageName },
                    pid = pid,
                    topActivity = activityName,
                    lastActiveMs = System.currentTimeMillis(),
                    binder = binder,
                )
            }
            else -> return
        }
        channels[k] = entry
        lastFocusedKey = k
        publish()
    }

    private fun registerBinderDeath(k: String, binder: IBinder) {
        runCatching {
            binder.linkToDeath({
                val current = channels[k]
                if (current != null && current.binder === binder) {
                    channels.remove(k)
                    if (lastFocusedKey == k) lastFocusedKey = channels.keys.firstOrNull()
                    publish()
                }
            }, 0)
        }
    }

    fun unregister(spaceId: Int, packageName: String) {
        val k = key(spaceId, packageName)
        channels.remove(k)
        if (lastFocusedKey == k) lastFocusedKey = channels.keys.firstOrNull()
        publish()
    }

    fun resolve(packageName: String?, spaceId: Int?): ActiveAppChannel? {
        pruneDead()
        if (!packageName.isNullOrBlank()) {
            if (spaceId != null) {
                return channels[key(spaceId, packageName)]
            }
            return channels.values
                .filter { it.packageName == packageName }
                .maxByOrNull { it.lastActiveMs }
        }
        lastFocusedKey?.let { k -> channels[k]?.let { return it } }
        return channels.values.maxByOrNull { it.lastActiveMs }
    }

    fun list(): List<ActiveAppChannel> {
        pruneDead()
        return channels.values.sortedByDescending { it.lastActiveMs }
    }

    private fun pruneDead() {
        var changed = false
        for ((k, ch) in channels.entries) {
            if (!ch.binder.isBinderAlive) {
                channels.remove(k)
                changed = true
            }
        }
        if (changed) publish()
    }

    private fun publish() {
        _activeChannels.value = channels.values
            .filter { it.binder.isBinderAlive }
            .sortedByDescending { it.lastActiveMs }
    }
}
