package ai.antigem.box.xposed

import android.util.Log
import ai.antigem.box.lsplant.LSPlantEngine
import de.robv.android.xposed.XC_MethodHook
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.error.HookFailedError
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Single LSPlant-backed dispatcher per hooked [Executable] ([Method] or [Constructor]).
 *
 * Allows BOTH Legacy Xposed API 82 ([XC_MethodHook]) and Modern `libxposed` API 102
 * ([XposedInterface.Hooker]) hooks to coexist seamlessly on the exact same method in priority order.
 */
object UnifiedHookRegistry {
    private const val TAG = "UnifiedHookRegistry"

    private val hookers = ConcurrentHashMap<Executable, MethodHookDispatcher>()
    private val idCounter = AtomicLong(0L)
    private val invocationCounter = AtomicLong(0L)

    val hookedMethodCount: Int
        get() = hookers.size

    val totalCallbackCount: Int
        get() = hookers.values.sumOf { it.callbackCount }

    val totalInvocations: Long
        get() = invocationCounter.get()

    fun hookedDescriptions(): List<String> =
        hookers.keys.map { "${it.declaringClass.name}#${it.name}" }.sorted()

    @JvmStatic
    fun addLegacyHook(target: Member, callback: XC_MethodHook): XC_MethodHook.Unhook {
        val executable = requireExecutable(target)
        val dispatcher = getOrCreateDispatcher(executable)
        val id = "legacy-${idCounter.incrementAndGet()}"
        val entry = HookEntry.Legacy(
            id = id,
            priority = callback.priority,
            callback = callback,
        )
        dispatcher.add(entry)
        return callback.Unhook(target, Runnable { removeEntry(executable, entry) })
    }

    fun addModernHook(
        target: Executable,
        priority: Int,
        exceptionMode: XposedInterface.ExceptionMode,
        customId: String?,
        hooker: XposedInterface.Hooker,
    ): XposedInterface.HookHandle {
        val dispatcher = getOrCreateDispatcher(target)
        val id = customId ?: "libxposed-${idCounter.incrementAndGet()}"
        val entry = HookEntry.Modern(
            id = id,
            priority = priority,
            exceptionMode = exceptionMode,
            hookerRef = AtomicReference(hooker),
        )
        dispatcher.add(entry)
        return ModernHookHandle(target, entry)
    }

    @JvmStatic
    fun removeLegacyHook(target: Member, callback: XC_MethodHook) {
        val executable = target as? Executable ?: return
        val dispatcher = hookers[executable] ?: return
        dispatcher.removeByLegacyCallback(callback)
        cleanupIfEmpty(executable, dispatcher)
    }

    @JvmStatic
    @Throws(Throwable::class)
    fun invokeOriginal(target: Member, thisObject: Any?, args: Array<Any?>?): Any? {
        val executable = requireExecutable(target)
        val safeArgs = args ?: emptyArray()
        val dispatcher = hookers[executable]
        return if (dispatcher != null) {
            dispatcher.invokeBackup(thisObject, safeArgs)
        } else {
            invokeDirect(executable, thisObject, safeArgs)
        }
    }

    @Throws(Throwable::class)
    fun invokeChain(
        target: Executable,
        thisObject: Any?,
        args: Array<Any?>,
        maxPriority: Int,
    ): Any? {
        val dispatcher = hookers[target] ?: return invokeDirect(target, thisObject, args)
        return dispatcher.invokeFiltered(thisObject, args, maxPriority)
    }

    fun deoptimize(target: Executable): Boolean = LSPlantEngine.deoptimize(target)

    private fun requireExecutable(member: Member): Executable {
        if (member !is Executable) {
            throw IllegalArgumentException("Only Method and Constructor can be hooked: $member")
        }
        if (Modifier.isAbstract(member.modifiers)) {
            throw IllegalArgumentException("Cannot hook abstract method: $member")
        }
        return member
    }

    private fun getOrCreateDispatcher(executable: Executable): MethodHookDispatcher {
        hookers[executable]?.let { return it }
        synchronized(this) {
            hookers[executable]?.let { return it }
            if (!LSPlantEngine.isReady) {
                throw HookFailedError("LSPlant engine is not initialized")
            }
            val dispatcher = MethodHookDispatcher(executable, invocationCounter)
            val callbackMethod = MethodHookDispatcher::class.java.getDeclaredMethod(
                "callback",
                Array<Any>::class.java,
            )
            val backup = LSPlantEngine.hook(executable, dispatcher, callbackMethod)
                ?: throw HookFailedError("LSPlant failed to hook ${executable.declaringClass.name}#${executable.name}")
            backup.isAccessible = true
            dispatcher.attachBackup(backup)
            hookers[executable] = dispatcher
            return dispatcher
        }
    }

    private fun removeEntry(executable: Executable, entry: HookEntry) {
        val dispatcher = hookers[executable] ?: return
        dispatcher.remove(entry)
        cleanupIfEmpty(executable, dispatcher)
    }

    private fun cleanupIfEmpty(executable: Executable, dispatcher: MethodHookDispatcher) {
        synchronized(this) {
            if (dispatcher.isEmpty && hookers[executable] === dispatcher) {
                LSPlantEngine.unhook(executable)
                hookers.remove(executable)
            }
        }
    }

    @Throws(Throwable::class)
    private fun invokeDirect(executable: Executable, thisObject: Any?, args: Array<Any?>): Any? {
        executable.isAccessible = true
        return try {
            when (executable) {
                is Method -> executable.invoke(thisObject, *args)
                is Constructor<*> -> executable.newInstance(*args)
                else -> throw IllegalArgumentException("Unsupported executable: $executable")
            }
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    private class ModernHookHandle(
        private val target: Executable,
        private val entry: HookEntry.Modern,
    ) : XposedInterface.HookHandle {
        @Volatile private var active = true

        override fun getExecutable(): Executable = target

        override fun getId(): String = entry.id

        override fun unhook() {
            if (active) {
                active = false
                removeEntry(target, entry)
            }
        }

        override fun replaceHook(newHooker: XposedInterface.Hooker): XposedInterface.HookHandle {
            if (!active) {
                throw IllegalStateException("Cannot replace an already unhooked handle (${entry.id})")
            }
            entry.hookerRef.set(newHooker)
            return this
        }
    }
}

internal sealed class HookEntry(
    val id: String,
    val priority: Int,
    val order: Int,
) : Comparable<HookEntry> {

    override fun compareTo(other: HookEntry): Int {
        // Higher priority executes first (outermost wrapper); ties keep registration order.
        val p = other.priority.compareTo(this.priority)
        return if (p != 0) p else this.order.compareTo(other.order)
    }

    class Legacy(
        id: String,
        priority: Int,
        val callback: XC_MethodHook,
        order: Int = nextOrder(),
    ) : HookEntry(id, priority, order)

    class Modern(
        id: String,
        priority: Int,
        val exceptionMode: XposedInterface.ExceptionMode,
        val hookerRef: AtomicReference<XposedInterface.Hooker>,
        order: Int = nextOrder(),
    ) : HookEntry(id, priority, order)

    companion object {
        private val seq = AtomicInteger(0)
        fun nextOrder(): Int = seq.incrementAndGet()
    }
}

/**
 * Target of LSPlant's native hook trampoline.
 *
 * IMPORTANT: [callback] MUST have exact Java signature `public Object callback(Object[] args)`.
 */
internal class MethodHookDispatcher(
    private val target: Executable,
    private val invocationCounter: AtomicLong,
) {
    private val isStatic: Boolean = (target is Method) && Modifier.isStatic(target.modifiers)
    @Volatile private var backupMethod: Method? = null
    @Volatile private var entries: List<HookEntry> = emptyList()
    private val listLock = Any()

    val callbackCount: Int get() = entries.size
    val isEmpty: Boolean get() = entries.isEmpty()

    fun attachBackup(backup: Method) {
        backupMethod = backup
    }

    fun add(entry: HookEntry) {
        synchronized(listLock) {
            entries = (entries + entry).sorted()
        }
    }

    fun remove(entry: HookEntry) {
        synchronized(listLock) {
            entries = entries.filterNot { it === entry }
        }
    }

    fun removeByLegacyCallback(callback: XC_MethodHook) {
        synchronized(listLock) {
            entries = entries.filterNot { it is HookEntry.Legacy && it.callback === callback }
        }
    }

    /** Invoked directly by LSPlant's generated trampoline class. */
    @Suppress("unused")
    @Throws(Throwable::class)
    fun callback(rawArgs: Array<Any?>): Any? {
        invocationCounter.incrementAndGet()
        val thisObj: Any?
        val callArgs: Array<Any?>
        if (isStatic) {
            thisObj = null
            callArgs = rawArgs
        } else {
            thisObj = rawArgs[0]
            callArgs = if (rawArgs.size > 1) {
                rawArgs.copyOfRange(1, rawArgs.size)
            } else {
                emptyArray()
            }
        }
        val snapshot = entries
        if (snapshot.isEmpty()) {
            return invokeBackup(thisObj, callArgs)
        }
        return dispatch(snapshot, 0, thisObj, callArgs)
    }

    @Throws(Throwable::class)
    fun invokeFiltered(thisObj: Any?, callArgs: Array<Any?>, maxPriority: Int): Any? {
        val filtered = entries.filter { it.priority <= maxPriority }
        return if (filtered.isEmpty()) {
            invokeBackup(thisObj, callArgs)
        } else {
            dispatch(filtered, 0, thisObj, callArgs)
        }
    }

    @Throws(Throwable::class)
    fun invokeBackup(thisObj: Any?, callArgs: Array<Any?>): Any? {
        val backup = backupMethod
            ?: throw IllegalStateException("Backup method missing for $target")
        return try {
            backup.invoke(if (isStatic) null else thisObj, *callArgs)
        } catch (e: InvocationTargetException) {
            throw e.targetException ?: e
        }
    }

    @Throws(Throwable::class)
    private fun dispatch(
        snapshot: List<HookEntry>,
        index: Int,
        thisObj: Any?,
        callArgs: Array<Any?>,
    ): Any? {
        if (index >= snapshot.size) {
            return invokeBackup(thisObj, callArgs)
        }
        return when (val entry = snapshot[index]) {
            is HookEntry.Legacy -> runLegacy(entry, snapshot, index, thisObj, callArgs)
            is HookEntry.Modern -> runModern(entry, snapshot, index, thisObj, callArgs)
        }
    }

    @Throws(Throwable::class)
    private fun runLegacy(
        entry: HookEntry.Legacy,
        snapshot: List<HookEntry>,
        index: Int,
        thisObj: Any?,
        callArgs: Array<Any?>,
    ): Any? {
        val param = XC_MethodHook.MethodHookParam()
        param.method = target
        param.thisObject = thisObj
        param.args = callArgs

        try {
            entry.callback.invokeBefore(param)
        } catch (t: Throwable) {
            XposedLogBus.log(Log.ERROR, "XposedAPI82", "Exception in beforeHookedMethod for $target", t)
            param.setResult(null)
            param.returnEarly = false
        }

        if (!param.returnEarly) {
            try {
                val res = dispatch(snapshot, index + 1, param.thisObject, param.args ?: emptyArray())
                param.setResult(res)
            } catch (t: Throwable) {
                param.setThrowable(t)
            }
        }

        val lastResult = param.result
        val lastThrowable = param.throwable
        try {
            entry.callback.invokeAfter(param)
        } catch (t: Throwable) {
            XposedLogBus.log(Log.ERROR, "XposedAPI82", "Exception in afterHookedMethod for $target", t)
            if (lastThrowable != null) {
                param.setThrowable(lastThrowable)
            } else {
                param.setResult(lastResult)
            }
        }

        if (param.hasThrowable()) {
            throw param.throwable!!
        }
        return param.result
    }

    @Throws(Throwable::class)
    private fun runModern(
        entry: HookEntry.Modern,
        snapshot: List<HookEntry>,
        index: Int,
        thisObj: Any?,
        callArgs: Array<Any?>,
    ): Any? {
        val chain = object : XposedInterface.Chain {
            override fun getExecutable(): Executable = target
            override fun getThisObject(): Any? = thisObj
            override fun getArgs(): MutableList<Any?> = callArgs.toMutableList()
            override fun getArg(i: Int): Any? = callArgs[i]

            override fun proceed(): Any? = dispatch(snapshot, index + 1, thisObj, callArgs)

            override fun proceed(newArgs: Array<Any?>): Any? =
                dispatch(snapshot, index + 1, thisObj, newArgs)

            override fun proceedWith(newThis: Any): Any? =
                dispatch(snapshot, index + 1, newThis, callArgs)

            override fun proceedWith(newThis: Any, newArgs: Array<Any?>): Any? =
                dispatch(snapshot, index + 1, newThis, newArgs)
        }

        val hooker = entry.hookerRef.get()
        return if (entry.exceptionMode == XposedInterface.ExceptionMode.PROTECTIVE) {
            try {
                hooker.intercept(chain)
            } catch (t: Throwable) {
                XposedLogBus.log(Log.ERROR, "LibXposed102", "Protective catch in hook ${entry.id} for $target", t)
                dispatch(snapshot, index + 1, thisObj, callArgs)
            }
        } else {
            hooker.intercept(chain)
        }
    }
}
