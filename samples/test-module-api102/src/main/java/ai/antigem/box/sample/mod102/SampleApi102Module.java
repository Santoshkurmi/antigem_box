package ai.antigem.box.sample.mod102;

import android.content.SharedPreferences;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * Deterministic Modern `libxposed` API 102 sample module for AntiGem Box regression testing.
 * Hooks TargetHooks.getApi102Banner() via HookBuilder.intercept() and reads live remote prefs.
 */
public class SampleApi102Module extends XposedModule {
    private static final String TAG = "SampleApi102";

    @Override
    public void onModuleLoaded(XposedModuleInterface.ModuleLoadedParam param) {
        log(Log.INFO, TAG, "onModuleLoaded process=" + param.getProcessName());
    }

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        if (!"ai.antigem.box.sample.target".equals(param.getPackageName())) {
            return;
        }
        try {
            Class<?> targetCls = param.getClassLoader().loadClass("ai.antigem.box.sample.target.TargetHooks");
            Method method = targetCls.getDeclaredMethod("getApi102Banner");
            final SharedPreferences remotePrefs = getRemotePreferences("mod102_prefs");
            hook(method).intercept(chain -> {
                Object orig = chain.proceed();
                String tag = remotePrefs.getString("tag", "DEFAULT_102");
                boolean active = remotePrefs.getBoolean("enabled", true);
                String out = "HOOKED_API102:" + tag + "|active=" + active + "|orig=" + orig;
                log(Log.INFO, TAG, "Intercepted getApi102Banner -> " + out);
                return out;
            });
            log(Log.INFO, TAG, "Hooked TargetHooks.getApi102Banner() via libxposed API 102");
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Failed hooking TargetHooks.getApi102Banner()", t);
        }
    }
}
