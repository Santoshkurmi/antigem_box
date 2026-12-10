package ai.antigem.box.xposed.modern

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import ai.antigem.box.xposed.ipc.BoxXposedIpc
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Cross-process [SharedPreferences] implementation for `libxposed` API 102
 * `XposedInterface.getRemotePreferences(group)`, backed by [ai.antigem.box.xposed.ipc.BoxXposedBridgeProvider].
 */
class RemoteBridgeSharedPreferences(
    private val hostContext: Context,
    private val modulePackage: String,
    private val group: String,
) : SharedPreferences {

    private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()

    private fun authorityUri(): Uri =
        Uri.parse("content://${BoxXposedIpc.authority(hostContext.packageName)}")

    private fun fetchMap(): Map<String, Any?> {
        val extras = Bundle().apply {
            putString(BoxXposedIpc.EXTRA_MODULE_PKG, modulePackage)
            putString(BoxXposedIpc.EXTRA_PREF_NAME, group)
        }
        val reply = runCatching {
            hostContext.contentResolver.call(authorityUri(), BoxXposedIpc.METHOD_GET_MODULE_PREFS, null, extras)
        }.getOrNull() ?: return emptyMap()
        val raw = reply.getString(BoxXposedIpc.EXTRA_PREFS_JSON).orEmpty()
        if (raw.isBlank()) return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, Any?>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.opt(k)
            if (v == null || v === JSONObject.NULL) continue
            out[k] = when (v) {
                is JSONArray -> buildSet {
                    for (i in 0 until v.length()) add(v.optString(i))
                }
                is Double -> v.toFloat()
                else -> v
            }
        }
        return out
    }

    override fun getAll(): Map<String, *> = fetchMap()

    override fun getString(key: String?, defValue: String?): String? {
        if (key == null) return defValue
        return fetchMap()[key] as? String ?: defValue
    }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
        if (key == null) return defValues
        val v = fetchMap()[key] as? Set<String> ?: return defValues
        return LinkedHashSet(v)
    }

    override fun getInt(key: String?, defValue: Int): Int {
        if (key == null) return defValue
        return (fetchMap()[key] as? Number)?.toInt() ?: defValue
    }

    override fun getLong(key: String?, defValue: Long): Long {
        if (key == null) return defValue
        return (fetchMap()[key] as? Number)?.toLong() ?: defValue
    }

    override fun getFloat(key: String?, defValue: Float): Float {
        if (key == null) return defValue
        return (fetchMap()[key] as? Number)?.toFloat() ?: defValue
    }

    override fun getBoolean(key: String?, defValue: Boolean): Boolean {
        if (key == null) return defValue
        return fetchMap()[key] as? Boolean ?: defValue
    }

    override fun contains(key: String?): Boolean = key != null && fetchMap().containsKey(key)

    override fun edit(): SharedPreferences.Editor = RemoteEditor()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (listener != null) listeners += listener
    }

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (listener != null) listeners -= listener
    }

    private inner class RemoteEditor : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, Any?>()
        private var clearRequested = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = values?.let { JSONArray(it.toList()) }
        }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value.toDouble()
        }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = value
        }

        override fun remove(key: String?): SharedPreferences.Editor = apply {
            if (key != null) pending[key] = JSONObject.NULL
        }

        override fun clear(): SharedPreferences.Editor = apply {
            clearRequested = true
            pending.clear()
        }

        override fun commit(): Boolean {
            val payload = JSONObject()
            if (clearRequested) {
                for (k in fetchMap().keys) payload.put(k, JSONObject.NULL)
            }
            for ((k, v) in pending) {
                payload.put(k, v ?: JSONObject.NULL)
            }
            val extras = Bundle().apply {
                putString(BoxXposedIpc.EXTRA_MODULE_PKG, modulePackage)
                putString(BoxXposedIpc.EXTRA_PREF_NAME, group)
                putString(BoxXposedIpc.EXTRA_PREFS_JSON, payload.toString())
            }
            val ok = runCatching {
                hostContext.contentResolver.call(authorityUri(), BoxXposedIpc.METHOD_SET_MODULE_PREFS, null, extras)
                true
            }.getOrDefault(false)
            if (ok) {
                for (k in pending.keys) {
                    listeners.forEach { it.onSharedPreferenceChanged(this@RemoteBridgeSharedPreferences, k) }
                }
            }
            return ok
        }

        override fun apply() {
            commit()
        }
    }
}
