package top.niunaijun.blackbox.fake.service.context.providers;

import android.os.Bundle;
import android.os.IInterface;
import android.provider.Settings;

import java.lang.reflect.Method;

import black.android.content.BRAttributionSource;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.device.DeviceSpoofManager;
import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.utils.compat.ContextCompat;


public class SystemProviderStub extends ClassInvocationStub implements BContentProvider {
    private IInterface mBase;
    private String mAppPkg;

    @Override
    public IInterface wrapper(IInterface contentProviderProxy, String appPkg) {
        mBase = contentProviderProxy;
        mAppPkg = appPkg;
        injectHook();
        return (IInterface) getProxyInvocation();
    }

    @Override
    protected Object getWho() {
        return mBase;
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {

    }

    @Override
    protected void onBindMethod() {

    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        if ("asBinder".equals(method.getName())) {
            Object res = method.invoke(mBase, args);
            if (isSecureAndroidIdCall(args)) {
                String spoofedId = DeviceSpoofManager.getAndroidIdForCurrentUser();
                if (spoofedId != null && !spoofedId.isEmpty()) {
                    Bundle bundle = (res instanceof Bundle) ? (Bundle) res : new Bundle();
                    bundle.putString("value", spoofedId);
                    return bundle;
                }
            }
            return res;
        }
        
        String methodName = method.getName();
        
        
        
        if ("call".equals(methodName)) {
            
            if (args != null) {
                Class<?> attributionSourceClass = BRAttributionSource.getRealClass();
                for (int i = 0; i < args.length; i++) {
                    Object arg = args[i];
                    
                    if (arg != null && attributionSourceClass != null && 
                            arg.getClass().getName().equals(attributionSourceClass.getName())) {
                        int uid = BActivityThread.getUid();
                        if (uid <= 0) {
                            uid = BlackBoxCore.getHostUid();
                        }
                        String pkg = mAppPkg != null ? mAppPkg : BlackBoxCore.getHostPkg();
                        ContextCompat.fixAttributionSourceState(arg, pkg, uid);
                    }
                }
            }
            Object res = method.invoke(mBase, args);
            if (isSecureAndroidIdCall(args)) {
                String spoofedId = DeviceSpoofManager.getAndroidIdForCurrentUser();
                if (spoofedId != null && !spoofedId.isEmpty()) {
                    Bundle bundle = (res instanceof Bundle) ? (Bundle) res : new Bundle();
                    bundle.putString("value", spoofedId);
                    return bundle;
                }
            }
            return res;
        }
        
        
        if (args != null && args.length > 0) {
            Object arg = args[0];
            if (arg instanceof String) {
                String authority = (String) arg;
                
                if (!isSystemProviderAuthority(authority)) {
                    args[0] = BlackBoxCore.getHostPkg();
                }
            } else if (arg != null) {
                Class<?> attrSourceClass = BRAttributionSource.getRealClass();
                
                if (attrSourceClass != null && arg.getClass().getName().equals(attrSourceClass.getName())) {
                    int uid = BActivityThread.getUid();
                    if (uid <= 0) {
                        uid = BlackBoxCore.getHostUid();
                    }
                    String pkg = mAppPkg != null ? mAppPkg : BlackBoxCore.getHostPkg();
                    ContextCompat.fixAttributionSourceState(arg, pkg, uid);
                }
            }
        }
        return method.invoke(mBase, args);
    }

    private static boolean isSecureAndroidIdCall(Object[] args) {
        if (args == null) return false;
        boolean sawGetSecure = false;
        boolean sawAndroidId = false;
        for (Object arg : args) {
            if (arg instanceof String) {
                String s = (String) arg;
                if ("GET_secure".equals(s)) {
                    sawGetSecure = true;
                } else if (Settings.Secure.ANDROID_ID.equals(s)) {
                    sawAndroidId = true;
                }
            }
        }
        return sawGetSecure && sawAndroidId;
    }

    private boolean isSystemProviderAuthority(String authority) {
        if (authority == null) return false;
        
        return authority.equals("settings") || 
               authority.equals("media") || 
               authority.equals("downloads") || 
               authority.equals("contacts") || 
               authority.equals("call_log") || 
               authority.equals("telephony") || 
               authority.equals("calendar") || 
               authority.equals("browser") || 
               authority.equals("user_dictionary") || 
               authority.equals("applications") ||
               authority.startsWith("com.android.") ||
               authority.startsWith("android.");
    }
}
