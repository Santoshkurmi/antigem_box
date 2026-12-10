package ai.antigem.box.xposed.manager

import android.app.AppComponentFactory
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import ai.antigem.box.xposed.XposedLogBus
import ai.antigem.box.xposed.modern.BoxXposedInterface
import dalvik.system.PathClassLoader
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * Loads Legacy API 82 and Modern `libxposed` API 102 Xposed modules inside an isolated
 * [PathClassLoader] (parent = [XposedBridge]'s loader, decoupled from the target app's ClassLoader).
 */
object XposedModuleLoader {
    private const val TAG = "XposedModuleLoader"

    data class LoadResult(
        val modulePackage: String,
        val apiKind: XposedApiKind,
        val loadedEntryPoints: List<String>,
        val errors: List<String>,
    ) {
        val ok: Boolean get() = loadedEntryPoints.isNotEmpty() && errors.isEmpty()
    }

    fun loadIntoPackage(
        hostContext: Context,
        module: XposedModuleInfo,
        targetPackage: String,
        targetProcess: String,
        targetAppInfo: ApplicationInfo,
        targetClassLoader: ClassLoader,
    ): LoadResult {
        val loaded = mutableListOf<String>()
        val errors = mutableListOf<String>()

        val parentLoader = XposedBridge::class.java.classLoader
        val moduleLoader = PathClassLoader(module.apkPath, parentLoader)

        // 1. Load Legacy Xposed API 82 entry points
        for (className in module.legacyInitClasses) {
            runCatching {
                val cls = moduleLoader.loadClass(className)
                val instance = cls.getDeclaredConstructor().newInstance()
                if (instance is IXposedHookZygoteInit) {
                    val startup = IXposedHookZygoteInit.StartupParam().apply {
                        modulePath = module.apkPath
                        startsSystemServer = false
                    }
                    instance.initZygote(startup)
                }
                if (instance is IXposedHookLoadPackage) {
                    val lpp = XC_LoadPackage.LoadPackageParam().apply {
                        packageName = targetPackage
                        processName = targetProcess
                        classLoader = targetClassLoader
                        appInfo = targetAppInfo
                        isFirstApplication = true
                    }
                    instance.handleLoadPackage(lpp)
                }
                loaded += "api82:$className"
                XposedLogBus.info(TAG, "Loaded API 82 module ${module.packageName} ($className) -> $targetPackage")
            }.onFailure { t ->
                val msg = "API 82 $className failed: ${t.javaClass.simpleName}: ${t.message}"
                errors += msg
                XposedLogBus.log(Log.ERROR, TAG, msg, t)
            }
        }

        // 2. Load Modern libxposed API 100/101/102 entry points
        val moduleAppInfo = runCatching {
            hostContext.packageManager.getApplicationInfo(module.packageName, 0)
        }.getOrElse {
            ApplicationInfo().apply {
                packageName = module.packageName
                sourceDir = module.apkPath
                publicSourceDir = module.apkPath
            }
        }

        for (className in module.modernInitClasses) {
            runCatching {
                val cls = moduleLoader.loadClass(className)
                val noArgCtor = runCatching { cls.getDeclaredConstructor() }.getOrNull()
                if (noArgCtor == null) {
                    val ctors = cls.declaredConstructors.joinToString { c ->
                        c.parameterTypes.joinToString(",", "(", ")") { it.simpleName }
                    }
                    throw UnsupportedOperationException(
                        "Module $className uses legacy libxposed API 100 constructor $ctors; " +
                            "AntiGem Box implements official libxposed API 102 (no-arg constructor + onModuleLoaded) and Xposed API 82."
                    )
                }
                noArgCtor.isAccessible = true
                val instance = noArgCtor.newInstance() as XposedModule
                val bridgeIface = BoxXposedInterface(hostContext, moduleAppInfo, module.packageName)
                instance.attachFramework(bridgeIface, Runnable {
                    XposedLogBus.info(TAG, "Detached modern module ${module.packageName}")
                })

                val modParam = object : XposedModuleInterface.ModuleLoadedParam {
                    override fun isSystemServer(): Boolean = false
                    override fun getProcessName(): String = targetProcess
                }
                instance.onModuleLoaded(modParam)

                val pkgLoadedParam = object : XposedModuleInterface.PackageLoadedParam {
                    override fun getPackageName(): String = targetPackage
                    override fun getApplicationInfo(): ApplicationInfo = targetAppInfo
                    override fun isFirstPackage(): Boolean = true
                    override fun getDefaultClassLoader(): ClassLoader = targetClassLoader
                }
                instance.onPackageLoaded(pkgLoadedParam)

                val pkgReadyParam = object : XposedModuleInterface.PackageReadyParam {
                    override fun getPackageName(): String = targetPackage
                    override fun getApplicationInfo(): ApplicationInfo = targetAppInfo
                    override fun isFirstPackage(): Boolean = true
                    override fun getDefaultClassLoader(): ClassLoader = targetClassLoader
                    override fun getClassLoader(): ClassLoader = targetClassLoader
                    override fun getAppComponentFactory(): AppComponentFactory {
                        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            AppComponentFactory()
                        } else {
                            throw UnsupportedOperationException("Requires API 28+")
                        }
                    }
                }
                instance.onPackageReady(pkgReadyParam)

                loaded += "api102:$className"
                XposedLogBus.info(TAG, "Loaded libxposed API 102 module ${module.packageName} ($className) -> $targetPackage")
            }.onFailure { t ->
                val msg = "API 102 $className failed: ${t.javaClass.simpleName}: ${t.message}"
                errors += msg
                XposedLogBus.log(Log.ERROR, TAG, msg, t)
            }
        }

        return LoadResult(
            modulePackage = module.packageName,
            apiKind = module.apiKind,
            loadedEntryPoints = loaded,
            errors = errors,
        )
    }
}
