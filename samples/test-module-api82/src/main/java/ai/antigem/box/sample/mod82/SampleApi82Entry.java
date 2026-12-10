package ai.antigem.box.sample.mod82;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Deterministic Legacy Xposed API 82 sample module for AntiGem Box regression testing.
 * Hooks TargetHooks.getApi82Banner() and reads live remote config via XSharedPreferences.reload().
 */
public class SampleApi82Entry implements IXposedHookLoadPackage {
    private static final String MOD_PKG = "ai.antigem.box.sample.mod82";
    private static final String PREF_NAME = "mod82_prefs";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"ai.antigem.box.sample.target".equals(lpparam.packageName)) {
            return;
        }
        final XSharedPreferences prefs = new XSharedPreferences(MOD_PKG, PREF_NAME);
        XposedHelpers.findAndHookMethod(
                "ai.antigem.box.sample.target.TargetHooks",
                lpparam.classLoader,
                "getApi82Banner",
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        prefs.reload();
                        String greeting = prefs.getString("greeting", "DEFAULT_82");
                        int count = prefs.getInt("counter", 82);
                        String result = "HOOKED_API82:" + greeting + "#" + count;
                        param.setResult(result);
                        XposedBridge.log("SampleApi82Entry returned: " + result);
                    }
                }
        );
        XposedBridge.log("SampleApi82Entry hooked TargetHooks.getApi82Banner()");
    }
}
