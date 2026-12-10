package ai.antigem.box.xposed.modern

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.os.ParcelFileDescriptor
import ai.antigem.box.xposed.UnifiedHookRegistry
import ai.antigem.box.xposed.XposedLogBus
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.error.HookFailedError
import java.io.File
import java.io.FileNotFoundException
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Full implementation of the modern `io.github.libxposed:api:102.0.0` [XposedInterface]
 * backed directly by AntiGem Box's LSPlant [UnifiedHookRegistry].
 */
class BoxXposedInterface(
    private val hostContext: Context,
    private val moduleAppInfo: ApplicationInfo,
    private val moduleTag: String = moduleAppInfo.packageName,
) : XposedInterface {

    override fun getApiVersion(): Int = XposedInterface.API_102

    override fun getFrameworkName(): String = "AntiGem Box (LSPlant)"

    override fun getFrameworkVersion(): String = "0.1.0-m1"

    override fun getFrameworkVersionCode(): Long = 1L

    override fun getFrameworkProperties(): Long = 0L

    override fun hook(origin: Executable): XposedInterface.HookBuilder =
        BoxHookBuilder(origin)

    override fun hookClassInitializer(origin: Class<*>): XposedInterface.HookBuilder {
        throw HookFailedError("Class initializer (<clinit>) hooking is not supported for ${origin.name} yet")
    }

    override fun deoptimize(executable: Executable): Boolean =
        UnifiedHookRegistry.deoptimize(executable)

    override fun getInvoker(method: Method): XposedInterface.Invoker<*, Method> =
        MethodInvoker(method)

    override fun <T : Any?> getInvoker(constructor: Constructor<T>): XposedInterface.CtorInvoker<T> =
        ConstructorInvoker(constructor)

    override fun log(priority: Int, tag: String?, msg: String) {
        XposedLogBus.log(priority, tag ?: moduleTag, msg)
    }

    override fun log(priority: Int, tag: String?, msg: String, tr: Throwable?) {
        XposedLogBus.log(priority, tag ?: moduleTag, msg, tr)
    }

    override fun getModuleApplicationInfo(): ApplicationInfo = moduleAppInfo

    override fun getRemotePreferences(group: String): SharedPreferences =
        RemoteBridgeSharedPreferences(hostContext, moduleAppInfo.packageName, group)

    override fun listRemoteFiles(): Array<String> {
        val dir = remoteFilesDir()
        return dir.list() ?: emptyArray()
    }

    override fun openRemoteFile(name: String): ParcelFileDescriptor {
        val safeName = File(name).name
        val target = File(remoteFilesDir(), safeName)
        if (!target.isFile) {
            throw FileNotFoundException("Remote file not found: $safeName")
        }
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun remoteFilesDir(): File =
        File(hostContext.filesDir, "xposed_remote/${moduleAppInfo.packageName}").apply { mkdirs() }

    private class BoxHookBuilder(
        private val target: Executable,
    ) : XposedInterface.HookBuilder {
        private var priority: Int = XposedInterface.PRIORITY_DEFAULT
        private var exceptionMode: XposedInterface.ExceptionMode = XposedInterface.ExceptionMode.DEFAULT
        private var customId: String? = null

        override fun setPriority(priority: Int): XposedInterface.HookBuilder = apply {
            this.priority = priority
        }

        override fun setExceptionMode(mode: XposedInterface.ExceptionMode): XposedInterface.HookBuilder = apply {
            this.exceptionMode = mode
        }

        override fun setId(id: String?): XposedInterface.HookBuilder = apply {
            this.customId = id
        }

        override fun intercept(hooker: XposedInterface.Hooker): XposedInterface.HookHandle =
            UnifiedHookRegistry.addModernHook(
                target = target,
                priority = priority,
                exceptionMode = exceptionMode,
                customId = customId,
                hooker = hooker,
            )
    }

    private class MethodInvoker(
        private val method: Method,
    ) : XposedInterface.Invoker<MethodInvoker, Method> {
        private var type: XposedInterface.Invoker.Type = XposedInterface.Invoker.Type.ORIGIN

        override fun setType(type: XposedInterface.Invoker.Type): MethodInvoker = apply {
            this.type = type
        }

        override fun invoke(thisObject: Any?, vararg args: Any?): Any? {
            return invokeInternal(thisObject, args)
        }

        override fun invokeSpecial(thisObject: Any, vararg args: Any?): Any? {
            return invokeInternal(thisObject, args)
        }

        private fun invokeInternal(thisObject: Any?, args: Array<out Any?>): Any? {
            val boxed = Array<Any?>(args.size) { args[it] }
            return try {
                when (val t = type) {
                    is XposedInterface.Invoker.Type.Origin ->
                        UnifiedHookRegistry.invokeOriginal(method, thisObject, boxed)
                    is XposedInterface.Invoker.Type.Chain ->
                        UnifiedHookRegistry.invokeChain(method, thisObject, boxed, t.maxPriority())
                }
            } catch (e: InvocationTargetException) {
                throw e
            } catch (e: IllegalAccessException) {
                throw e
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (t: Throwable) {
                throw InvocationTargetException(t)
            }
        }
    }

    private class ConstructorInvoker<T>(
        private val constructor: Constructor<T>,
    ) : XposedInterface.CtorInvoker<T> {
        private var type: XposedInterface.Invoker.Type = XposedInterface.Invoker.Type.ORIGIN

        override fun setType(type: XposedInterface.Invoker.Type): XposedInterface.CtorInvoker<T> = apply {
            this.type = type
        }

        override fun invoke(thisObject: Any?, vararg args: Any?): Any? {
            val boxed = Array<Any?>(args.size) { args[it] }
            return try {
                when (val t = type) {
                    is XposedInterface.Invoker.Type.Origin ->
                        UnifiedHookRegistry.invokeOriginal(constructor, thisObject, boxed)
                    is XposedInterface.Invoker.Type.Chain ->
                        UnifiedHookRegistry.invokeChain(constructor, thisObject, boxed, t.maxPriority())
                }
            } catch (e: InvocationTargetException) {
                throw e
            } catch (t: Throwable) {
                throw InvocationTargetException(t)
            }
        }

        override fun invokeSpecial(thisObject: Any, vararg args: Any?): Any? =
            invoke(thisObject, *args)

        override fun newInstance(vararg args: Any?): T & Any {
            constructor.isAccessible = true
            return checkNotNull(constructor.newInstance(*args))
        }

        override fun <U : Any?> newInstanceSpecial(subClass: Class<U>, vararg args: Any?): U & Any {
            val subCtor = subClass.getDeclaredConstructor(*constructor.parameterTypes)
            subCtor.isAccessible = true
            return checkNotNull(subCtor.newInstance(*args))
        }
    }
}
