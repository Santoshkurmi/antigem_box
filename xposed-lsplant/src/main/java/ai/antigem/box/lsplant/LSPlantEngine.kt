package ai.antigem.box.lsplant

import android.os.Build
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-level JNI bindings to `libantigem_lsplant.so` (LSPlant master + ShadowHook + xDL).
 */
internal object LSPlantNative {
    @JvmStatic external fun isInitialized(): Boolean
    @JvmStatic external fun isArtOpened(): Boolean
    @JvmStatic external fun getShadowHookErrno(): Int
    @JvmStatic external fun getInlineHookCount(): Int
    @JvmStatic external fun getResolvedSymbolCount(): Int
    @JvmStatic external fun getInitTimeMs(): Long
    @JvmStatic external fun getInitMessage(): String

    @JvmStatic external fun nativeHook(targetMethod: Member, hookerObject: Any, callbackMethod: Method): Method?
    @JvmStatic external fun nativeUnhook(targetMethod: Member): Boolean
    @JvmStatic external fun nativeIsHooked(method: Member): Boolean
    @JvmStatic external fun nativeDeoptimize(method: Member): Boolean
    @JvmStatic external fun nativeMakeClassInheritable(targetClass: Class<*>): Boolean
    @JvmStatic external fun nativeMakeDexFileTrusted(cookie: Any): Boolean
}

data class LSPlantDiagnostics(
    val initialized: Boolean,
    val hiddenApiBypassed: Boolean,
    val libraryLoaded: Boolean,
    val artOpened: Boolean,
    val shadowHookErrno: Int,
    val inlineHookCount: Int,
    val resolvedSymbolCount: Int,
    val initTimeMs: Long,
    val androidVersion: String,
    val sdkInt: Int,
    val primaryAbi: String,
    val message: String,
)

/**
 * Process-wide LSPlant ART hooking engine.
 *
 * Thread-safe initialization: call [init] once early during process startup (before loading guest
 * app classes or Xposed modules).
 */
object LSPlantEngine {
    private const val TAG = "LSPlantEngine"

    private val attempted = AtomicBoolean(false)
    @Volatile private var hiddenApiOk = false
    @Volatile private var libLoaded = false
    @Volatile private var loadError: String? = null

    val isReady: Boolean
        get() = libLoaded && LSPlantNative.isInitialized()

    /**
     * Enables hidden-API exemptions (Android 9+) and loads `libantigem_lsplant.so`, triggering
     * `JNI_OnLoad` -> `lsplant::Init`. Safe to call repeatedly.
     */
    fun init(): LSPlantDiagnostics {
        if (attempted.compareAndSet(false, true)) {
            hiddenApiOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { HiddenApiBypass.addHiddenApiExemptions("") }
                    .onFailure { Log.w(TAG, "HiddenApiBypass failed", it) }
                    .getOrDefault(false)
            } else {
                true
            }

            try {
                System.loadLibrary("antigem_lsplant")
                libLoaded = true
                Log.i(TAG, "Loaded libantigem_lsplant.so (initialized=${LSPlantNative.isInitialized()})")
            } catch (t: Throwable) {
                libLoaded = false
                loadError = "${t.javaClass.simpleName}: ${t.message}"
                Log.e(TAG, "Failed to load libantigem_lsplant.so", t)
            }
        }
        return diagnostics()
    }

    fun diagnostics(): LSPlantDiagnostics {
        val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        return if (libLoaded) {
            LSPlantDiagnostics(
                initialized = LSPlantNative.isInitialized(),
                hiddenApiBypassed = hiddenApiOk,
                libraryLoaded = true,
                artOpened = LSPlantNative.isArtOpened(),
                shadowHookErrno = LSPlantNative.getShadowHookErrno(),
                inlineHookCount = LSPlantNative.getInlineHookCount(),
                resolvedSymbolCount = LSPlantNative.getResolvedSymbolCount(),
                initTimeMs = LSPlantNative.getInitTimeMs(),
                androidVersion = Build.VERSION.RELEASE.orEmpty(),
                sdkInt = Build.VERSION.SDK_INT,
                primaryAbi = abi,
                message = LSPlantNative.getInitMessage(),
            )
        } else {
            LSPlantDiagnostics(
                initialized = false,
                hiddenApiBypassed = hiddenApiOk,
                libraryLoaded = false,
                artOpened = false,
                shadowHookErrno = -1,
                inlineHookCount = 0,
                resolvedSymbolCount = 0,
                initTimeMs = 0L,
                androidVersion = Build.VERSION.RELEASE.orEmpty(),
                sdkInt = Build.VERSION.SDK_INT,
                primaryAbi = abi,
                message = loadError ?: "Not initialized",
            )
        }
    }

    fun hook(target: Member, hookerObject: Any, callbackMethod: Method): Method? {
        if (!isReady) return null
        return LSPlantNative.nativeHook(target, hookerObject, callbackMethod)
    }

    fun unhook(target: Member): Boolean {
        if (!isReady) return false
        return LSPlantNative.nativeUnhook(target)
    }

    fun isHooked(target: Member): Boolean {
        if (!isReady) return false
        return LSPlantNative.nativeIsHooked(target)
    }

    fun deoptimize(target: Member): Boolean {
        if (!isReady) return false
        return LSPlantNative.nativeDeoptimize(target)
    }

    fun makeClassInheritable(clazz: Class<*>): Boolean {
        if (!isReady) return false
        return LSPlantNative.nativeMakeClassInheritable(clazz)
    }

    fun makeDexFileTrusted(cookie: Any): Boolean {
        if (!isReady) return false
        return LSPlantNative.nativeMakeDexFileTrusted(cookie)
    }
}
