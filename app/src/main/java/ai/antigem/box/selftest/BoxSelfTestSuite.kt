package ai.antigem.box.selftest

import android.content.ContentResolver
import android.content.Context
import android.content.pm.ApplicationInfo
import android.provider.Settings
import ai.antigem.box.lsplant.LSPlantEngine
import ai.antigem.box.xposed.UnifiedHookRegistry
import ai.antigem.box.xposed.XposedLogBus
import ai.antigem.box.xposed.modern.BoxXposedInterface
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

data class SelfTestResult(
    val id: Int,
    val name: String,
    val category: String,
    val passed: Boolean,
    val detail: String,
    val durationMs: Long,
)

/** Non-inlinable target class used by [BoxSelfTestSuite] to verify ART method & constructor hooks. */
class HookTargetSample(
    var tag: String,
    var number: Int,
) {
    fun greet(name: String): String {
        return "hello:$name:$number"
    }

    fun pipeline(input: String): String {
        return "orig($input)"
    }
}

/** True JVM static method target (avoids Kotlin companion-object instance dispatch). */
object HookTargetStatics {
    @JvmStatic
    fun multiply(a: Int, b: Int): Int {
        return a * b
    }
}

private class SampleModernModule : XposedModule() {
    fun installPipeHook(method: Method, priority: Int): XposedInterface.HookHandle {
        return hook(method)
            .setPriority(priority)
            .setId("sample-modern-pipe")
            .intercept { chain ->
                val incoming = chain.getArg(0) as String
                val out = chain.proceed(arrayOf("$incoming->api102")) as String
                "api102[$out]"
            }
    }
}

/**
 * 6-test on-device verification suite proving LSPlant master + ShadowHook + xDL +
 * Legacy Xposed API 82 + Modern libxposed API 102 + Android Framework hooking on Android 8–16+.
 */
object BoxSelfTestSuite {
    private const val TAG = "SelfTest"

    fun runAll(context: Context): List<SelfTestResult> {
        XposedLogBus.info(TAG, "=== Starting 6-test LSPlant & Dual-Xposed Self-Test Suite ===")
        val results = listOf(
            runTest(1, "LSPlant Direct Hook & Backup", "Native ART") { testDirectLSPlant() },
            runTest(2, "Legacy Xposed API 82 Hook & Replace", "Xposed API 82") { testLegacyApi82() },
            runTest(3, "Modern libxposed API 102 Chain & Replace", "libxposed 102") { testModernApi102(context) },
            runTest(4, "Dual-API Coexistence (82 + 102 Same Method)", "Dual Engine") { testDualApiCoexistence(context) },
            runTest(5, "Constructor <init> & Static Method Hooks", "ART Members") { testConstructorAndStatic(context) },
            runTest(6, "Android Framework Hook (ANDROID_ID Spoof)", "Framework ART") { testFrameworkAndroidIdSpoof(context) },
        )
        val passed = results.count { it.passed }
        XposedLogBus.info(TAG, "=== Self-Test finished: $passed/${results.size} passed ===")
        return results
    }

    private fun runTest(
        id: Int,
        name: String,
        category: String,
        block: () -> String,
    ): SelfTestResult {
        val t0 = System.currentTimeMillis()
        return try {
            val detail = block()
            val dt = System.currentTimeMillis() - t0
            XposedLogBus.info(TAG, "[PASS] #$id $name (${dt}ms) — $detail")
            SelfTestResult(id, name, category, true, detail, dt)
        } catch (t: Throwable) {
            val dt = System.currentTimeMillis() - t0
            val msg = "${t.javaClass.simpleName}: ${t.message}"
            XposedLogBus.error(TAG, "[FAIL] #$id $name (${dt}ms) — $msg", t)
            SelfTestResult(id, name, category, false, msg, dt)
        }
    }

    private fun testDirectLSPlant(): String {
        check(LSPlantEngine.isReady) { "LSPlantEngine is not initialized (${LSPlantEngine.diagnostics().message})" }
        val target = HookTargetSample::class.java.getDeclaredMethod("greet", String::class.java)
        val sample = HookTargetSample("t1", 7)
        check(sample.greet("world") == "hello:world:7")

        class DirectHooker {
            var backup: Method? = null

            @Suppress("unused")
            fun callback(args: Array<Any?>): Any? {
                val thiz = args[0]
                val name = args[1] as String
                val orig = backup!!.invoke(thiz, "LSPlant($name)") as String
                return "$orig#hooked"
            }
        }

        val hooker = DirectHooker()
        val cb = DirectHooker::class.java.getDeclaredMethod("callback", Array<Any>::class.java)
        val backup = LSPlantEngine.hook(target, hooker, cb)
            ?: error("LSPlantEngine.hook returned null")
        hooker.backup = backup

        try {
            check(LSPlantEngine.isHooked(target)) { "isHooked returned false after hook" }
            val actual = sample.greet("world")
            check(actual == "hello:LSPlant(world):7#hooked") { "Unexpected hooked result: $actual" }
            return "Hooked -> \"$actual\", unhooked cleanly"
        } finally {
            check(LSPlantEngine.unhook(target)) { "LSPlantEngine.unhook returned false" }
            check(sample.greet("world") == "hello:world:7") { "Original behavior not restored after unhook" }
        }
    }

    private fun testLegacyApi82(): String {
        val sample = HookTargetSample("t2", 42)
        val unhook1 = XposedHelpers.findAndHookMethod(
            HookTargetSample::class.java,
            "greet",
            String::class.java,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    param.args[0] = "api82_${param.args[0]}"
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    param.result = "${param.result}!"
                }
            }
        )
        try {
            val r1 = sample.greet("box")
            check(r1 == "hello:api82_box:42!") { "Expected hello:api82_box:42!, got $r1" }

            val target = XposedHelpers.findMethodExact(HookTargetSample::class.java, "greet", String::class.java)
            val unhook2 = XposedBridge.hookMethod(target, XC_MethodReplacement.returnConstant(1000, "REPLACED_82"))
            try {
                val r2 = sample.greet("box")
                check(r2 == "REPLACED_82") { "Expected REPLACED_82, got $r2" }
                return "Before/After -> \"$r1\", Replacement -> \"$r2\""
            } finally {
                unhook2.unhook()
            }
        } finally {
            unhook1.unhook()
            check(sample.greet("box") == "hello:box:42") { "Legacy unhook did not restore method" }
        }
    }

    private fun testModernApi102(context: Context): String {
        val sample = HookTargetSample("t3", 1)
        val method = HookTargetSample::class.java.getDeclaredMethod("pipeline", String::class.java)

        val mod = SampleModernModule()
        val iface = BoxXposedInterface(context, context.applicationInfo, "test.api102")
        mod.attachFramework(iface) {}

        val handle = mod.installPipeHook(method, XposedInterface.PRIORITY_DEFAULT)
        try {
            val r1 = sample.pipeline("in")
            check(r1 == "api102[orig(in->api102)]") { "Unexpected API 102 chain result: $r1" }

            // Test API 102 live replaceHook()
            handle.replaceHook { chain ->
                "replaced102(${chain.proceed()})"
            }
            val r2 = sample.pipeline("in")
            check(r2 == "replaced102(orig(in))") { "Unexpected replaceHook result: $r2" }

            // Test Invoker(ORIGIN) bypassing active hooks
            val originRes = mod.getInvoker(method)
                .setType(XposedInterface.Invoker.Type.ORIGIN)
                .invoke(sample, "raw")
            check(originRes == "orig(raw)") { "Invoker.ORIGIN failed: $originRes" }

            return "Chain -> \"$r1\", replaceHook -> \"$r2\", OriginInvoker OK"
        } finally {
            handle.unhook()
            mod.detach()
            check(sample.pipeline("in") == "orig(in)") { "API 102 unhook failed" }
        }
    }

    private fun testDualApiCoexistence(context: Context): String {
        val sample = HookTargetSample("t4", 1)
        val method = HookTargetSample::class.java.getDeclaredMethod("pipeline", String::class.java)

        val mod = SampleModernModule()
        mod.attachFramework(BoxXposedInterface(context, context.applicationInfo, "test.dual")) {}

        // Outer (priority 200): Legacy API 82
        val legacyUnhook = XposedBridge.hookMethod(
            method,
            object : XC_MethodHook(200) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    param.args[0] = "${param.args[0]}->api82"
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    param.result = "api82(${param.result})"
                }
            }
        )
        // Inner (priority 50): Modern libxposed API 102
        val modernHandle = mod.installPipeHook(method, 50)

        try {
            val actual = sample.pipeline("start")
            val expected = "api82(api102[orig(start->api82->api102)])"
            check(actual == expected) { "Expected $expected, got $actual" }
            return "Nested priority order verified: $actual"
        } finally {
            modernHandle.unhook()
            legacyUnhook.unhook()
            mod.detach()
            check(sample.pipeline("start") == "orig(start)") { "Dual unhook did not restore original" }
        }
    }

    private fun testConstructorAndStatic(context: Context): String {
        val ctorUnhook = XposedHelpers.findAndHookConstructor(
            HookTargetSample::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    param.args[0] = "ctor_${param.args[0]}"
                    param.args[1] = (param.args[1] as Int) + 10
                }
            }
        )
        val staticMethod = HookTargetStatics::class.java.getDeclaredMethod(
            "multiply",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        val iface = BoxXposedInterface(context, context.applicationInfo, "test.static")
        val staticHandle = iface.hook(staticMethod).intercept { chain ->
            val a = chain.getArg(0) as Int
            val b = chain.getArg(1) as Int
            (chain.proceed(arrayOf(a, b)) as Int) + 1
        }
        try {
            val built = HookTargetSample("ok", 5)
            check(built.tag == "ctor_ok" && built.number == 15) {
                "Constructor hook mismatch: tag=${built.tag}, number=${built.number}"
            }
            val prod = HookTargetStatics.multiply(6, 7)
            check(prod == 43) { "Static hook expected 43, got $prod" }
            return "<init> -> (tag=${built.tag}, num=${built.number}), static multiply(6,7) -> $prod"
        } finally {
            ctorUnhook.unhook()
            staticHandle.unhook()
            val clean = HookTargetSample("ok", 5)
            check(clean.tag == "ok" && clean.number == 5 && HookTargetStatics.multiply(6, 7) == 42)
        }
    }

    private fun testFrameworkAndroidIdSpoof(context: Context): String {
        val realId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        val fakeId = "antigem_virtual_deadbeef01"

        val target = Settings.Secure::class.java.getDeclaredMethod(
            "getString",
            ContentResolver::class.java,
            String::class.java,
        )
        val unhook = XposedBridge.hookMethod(
            target,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.getOrNull(1) == Settings.Secure.ANDROID_ID) {
                        param.result = fakeId
                    }
                }
            }
        )
        try {
            val spoofed = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            check(spoofed == fakeId) { "Expected spoofed ANDROID_ID '$fakeId', got '$spoofed'" }
            val maskedReal = realId?.take(4)?.plus("…") ?: "null"
            return "Framework Settings.Secure hooked: real=$maskedReal -> spoofed=$spoofed"
        } finally {
            unhook.unhook()
            val restored = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            check(restored == realId) { "Framework ANDROID_ID not restored after unhook" }
        }
    }
}
