package de.robv.android.xposed;

import android.util.Log;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import ai.antigem.box.xposed.UnifiedHookRegistry;
import ai.antigem.box.xposed.XposedLogBus;

/**
 * Legacy Xposed API 82 / 93 bridge backed by AntiGem Box's LSPlant [UnifiedHookRegistry].
 */
public final class XposedBridge {
    public static final ClassLoader BOOTCLASSLOADER = ClassLoader.getSystemClassLoader();
    public static final int XPOSED_BRIDGE_VERSION = 93;

    private static final String TAG = "Xposed";

    private XposedBridge() {
    }

    public static int getXposedVersion() {
        return XPOSED_BRIDGE_VERSION;
    }

    public static void log(String text) {
        XposedLogBus.log(Log.INFO, TAG, text != null ? text : "null", null);
    }

    public static void log(Throwable t) {
        XposedLogBus.log(Log.ERROR, TAG, t != null ? String.valueOf(t.getMessage()) : "Throwable", t);
    }

    public static XC_MethodHook.Unhook hookMethod(Member hookMethod, XC_MethodHook callback) {
        if (hookMethod == null) {
            throw new IllegalArgumentException("hookMethod must not be null");
        }
        if (callback == null) {
            throw new IllegalArgumentException("callback must not be null");
        }
        return UnifiedHookRegistry.addLegacyHook(hookMethod, callback);
    }

    public static void unhookMethod(Member hookMethod, XC_MethodHook callback) {
        if (hookMethod == null || callback == null) return;
        UnifiedHookRegistry.removeLegacyHook(hookMethod, callback);
    }

    public static Set<XC_MethodHook.Unhook> hookAllMethods(
            Class<?> hookClass,
            String methodName,
            XC_MethodHook callback
    ) {
        Set<XC_MethodHook.Unhook> unhooks = new HashSet<>();
        for (Method method : hookClass.getDeclaredMethods()) {
            if (method.getName().equals(methodName)) {
                unhooks.add(hookMethod(method, callback));
            }
        }
        return unhooks;
    }

    public static Set<XC_MethodHook.Unhook> hookAllConstructors(
            Class<?> hookClass,
            XC_MethodHook callback
    ) {
        Set<XC_MethodHook.Unhook> unhooks = new HashSet<>();
        for (Constructor<?> constructor : hookClass.getDeclaredConstructors()) {
            unhooks.add(hookMethod(constructor, callback));
        }
        return unhooks;
    }

    public static Object invokeOriginalMethod(Member method, Object thisObject, Object[] args)
            throws NullPointerException, IllegalAccessException, IllegalArgumentException, InvocationTargetException {
        try {
            return UnifiedHookRegistry.invokeOriginal(method, thisObject, args);
        } catch (IllegalAccessException | IllegalArgumentException | InvocationTargetException e) {
            throw e;
        } catch (Throwable t) {
            throw new InvocationTargetException(t);
        }
    }
}
