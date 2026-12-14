package com.ooxxcc.doubaoime;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;

import java.io.File;
import java.lang.reflect.Method;
import java.util.function.Consumer;

import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Gboard 进程内独立 SAMICore 桥接器：
 *
 * <ol>
 *   <li>将本模块 APK 挂载到 Gboard 的 {@code BaseDexClassLoader}（{@code addDexPath}），
 *       确保 C++ 原生回调线程 {@code AttachCurrentThread -> FindClass} 直接命中 {@code com.mammon.audiosdk.*}；</li>
 *   <li>从 {@code com.ooxxcc.doubaoime} 已安装 APK 的 {@code lib/arm64/}（{@code apk_data_file} SELinux 上下文）
 *       加载 6 个独立原生库，全程零跨进程 IPC、零 HyperOS Greezer 冻结、零 WakePathChecker 拦截，
 *       提取完本机凭据与 .so 后可直接卸载豆包输入法。</li>
 * </ol>
 */
public final class StandaloneSamiBridge {

    private static final String TAG = "StandaloneSami";
    private static final String RUNNER_CLASS = "com.mammon.audiosdk.SamiInProcessRunner";

    private static volatile boolean sInitAttempted = false;
    private static volatile boolean sAvailable = false;
    private static volatile Class<?> sRunnerClass;
    private static volatile Object sRunnerInstance;
    private static volatile Method sStartMethod;
    private static volatile Method sFeedMethod;
    private static volatile Method sStopMethod;
    private static volatile Method sDestroyMethod;
    private static volatile Context sAppCtx;

    private StandaloneSamiBridge() {
    }

    public static synchronized boolean ensureReady(Context appCtx, ClassLoader appClassLoader, String moduleApkPath) {
        if (appCtx == null) {
            // context 未就位：不置幂等标记，允许后续（baseContext 回调就位后）重试
            return false;
        }
        if (sInitAttempted) return sAvailable;
        sInitAttempted = true;
        try {
            sAppCtx = appCtx;
            String libDir = resolveNativeLibDir(appCtx, moduleApkPath);
            if (libDir == null) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " native libs not bundled, using cross-process fallback");
                return false;
            }
            if (moduleApkPath == null || moduleApkPath.isEmpty()) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " moduleApkPath empty");
                return false;
            }
            Class<?> runnerCls = loadRunnerWithIsolatedNativeNamespace(appClassLoader, moduleApkPath, libDir);
            if (runnerCls == null) {
                return false;
            }
            Method loadLibs = runnerCls.getMethod("loadLibraries", String.class);
            boolean ok = Boolean.TRUE.equals(loadLibs.invoke(null, libDir));
            if (!ok) {
                Method getErr = runnerCls.getMethod("getLastLoadError");
                Object err = getErr.invoke(null);
                XposedBridge.log(MainHook.TAG + ": " + TAG + " loadLibraries failed: " + err);
                return false;
            }

            sRunnerClass = runnerCls;
            sRunnerInstance = runnerCls.getDeclaredConstructor().newInstance();
            sStartMethod = runnerCls.getMethod("start",
                    int.class, String.class, String.class, String.class,
                    String.class, String.class, String.class, String.class, Consumer.class);
            sFeedMethod = runnerCls.getMethod("feedAudio", int.class, byte[].class);
            sStopMethod = runnerCls.getMethod("stopGracefully", int.class);
            sDestroyMethod = runnerCls.getMethod("destroy", int.class);
            sAvailable = true;
            XposedBridge.log(MainHook.TAG + ": " + TAG + " IN-PROCESS SAMICore READY (libDir=" + libDir + ")");
            return true;
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " init err: " + t);
            return false;
        }
    }

    public static boolean isAvailable() {
        return sAvailable;
    }

    public static int startSession(int sessionId, String did, String iid, String xTtToken,
                                   Consumer<Object[]> callback) {
        if (!sAvailable || sRunnerInstance == null || sStartMethod == null) return -1;
        try {
            String dbPath = "";
            if (sAppCtx != null) {
                try {
                    dbPath = sAppCtx.getDatabasePath("asr_context.db").getAbsolutePath();
                } catch (Throwable ignored) {
                }
            }
            Object ret = sStartMethod.invoke(
                    sRunnerInstance,
                    sessionId,
                    did != null ? did : "",
                    iid != null ? iid : "",
                    xTtToken != null ? xTtToken : "",
                    Build.MODEL != null ? Build.MODEL : "Android",
                    Build.BRAND != null ? Build.BRAND : "Xiaomi",
                    Build.VERSION.RELEASE != null ? Build.VERSION.RELEASE : "15",
                    dbPath,
                    callback);
            return (ret instanceof Integer) ? (Integer) ret : -2;
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " startSession err: " + t);
            return -3;
        }
    }

    public static int feedAudio(int sessionId, byte[] pcm) {
        if (!sAvailable || sRunnerInstance == null || sFeedMethod == null) return -1;
        try {
            Object ret = sFeedMethod.invoke(sRunnerInstance, sessionId, pcm);
            return (ret instanceof Integer) ? (Integer) ret : -2;
        } catch (Throwable t) {
            return -3;
        }
    }

    public static int stopGracefully(int sessionId) {
        if (!sAvailable || sRunnerInstance == null || sStopMethod == null) return -1;
        try {
            Object ret = sStopMethod.invoke(sRunnerInstance, sessionId);
            return (ret instanceof Integer) ? (Integer) ret : -2;
        } catch (Throwable t) {
            return -3;
        }
    }

    public static void destroySession(int sessionId) {
        if (!sAvailable || sRunnerInstance == null || sDestroyMethod == null) return;
        try {
            sDestroyMethod.invoke(sRunnerInstance, sessionId);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 两级 ClassLoader 架构（彻底解决 Android Linker Namespace + C++ 回调线程 FindClass 问题）：
     * <ol>
     *   <li>把 moduleApkPath 挂进 appClassLoader（{@code addDexPath}），使全部 {@code structures.*}/{@code enums.*}
     *       对 C++ 原生线程 {@code AttachCurrentThread -> FindClass} 可见；</li>
     *   <li>以 appClassLoader 为 parent 构造带 {@code librarySearchPath = libDir} 的子 {@code PathClassLoader}，
     *       仅对 {@code SamiInProcessRunner} 与 {@code SAMICoreHostBridge} 做 child-first 加载：
     *       {@code System.loadLibrary("audioeffect")} 在该子命名空间内通过 {@code DT_NEEDED} 自动加载
     *       {@code libsscronet.so} 等 5 个依赖库且不触发它们的 {@code JNI_OnLoad}，同时所有数据结构与
     *       appClassLoader 严格共享同一 {@code Class} 实例，零 {@code ClassCastException}。</li>
     * </ol>
     */
    private static volatile boolean sCronetEngineInited;

    /** 进程内自起 TTNet cronet engine（豆包进程同款；SAMICore inject 复用前提，消除 "ttnet use inject
     *  mode, but not inited" 崩溃链）。全默认 builder（零必需 setter：UA/storage 均构造兜底），幂等。 */
    private static void initCronetEngineIfNeeded(ClassLoader cl) {
        if (sCronetEngineInited) return;
        sCronetEngineInited = true;
        Context ctx = sAppCtx;
        if (ctx == null || cl == null) return;
        try {
            // 豆包进程实证的引擎创建最小切片（N5 对照）：
            // CronetEngineBuilderImpl(ctx) → CronetLibraryLoader.a(ctx, builder)[装载+版本校验]
            // → new CronetUrlRequestContext(builder)[N.Mmo_MQVE 创建 native context → 写全局槽]
            // com/tgen 未混淆类已在打包 dex；J.N（JNI 桥）同 loader，默认栈加载 libsscronet 已触发
            // JNI_OnLoad RegisterNatives("J/N") 绑定。
            ClassLoader cl2 = cl;
            Class<?> builderImplCls = Class.forName(
                    "com.ttnet.org.chromium.net.impl.CronetEngineBuilderImpl", true, cl2);
            Object builderImpl = builderImplCls.getConstructor(Context.class)
                    .newInstance(ctx);
            try {
                Class<?> loaderCls = Class.forName(
                        "com.ttnet.org.chromium.net.impl.CronetLibraryLoader", true, cl2);
                for (java.lang.reflect.Method m : loaderCls.getDeclaredMethods()) {
                    if ("a".equals(m.getName()) && m.getParameterCount() == 2
                            && Context.class.isAssignableFrom(m.getParameterTypes()[0])) {
                        m.invoke(null, ctx, builderImpl);
                        break;
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log(MainHook.TAG + ": " + TAG
                        + " CronetLibraryLoader-a err: " + t);
            }
            Class<?> ctxCls = Class.forName(
                    "com.ttnet.org.chromium.net.impl.CronetUrlRequestContext", true, cl2);
            Object engine = ctxCls.getConstructor(builderImplCls).newInstance(builderImpl);
            XposedBridge.log(MainHook.TAG + ": " + TAG + " cronet context created: "
                    + (engine != null ? engine.getClass().getName() : "null"));
            try {
                Class<?> jn = Class.forName("J.N", true, cl2);
                XposedBridge.log(MainHook.TAG + ": " + TAG + " J.N loader="
                        + (jn.getClassLoader() != null ? jn.getClassLoader().toString() : "boot"));
            } catch (Throwable t) {
                XposedBridge.log(MainHook.TAG + ": " + TAG + " J.N load err: " + t);
            }
        } catch (Throwable t) {
            Throwable c = t;
            StringBuilder sb = new StringBuilder("initCronetEngineIfNeeded err: " + t);
            while (c != null) {
                sb.append(" <- ").append(c.getClass().getName()).append(": ").append(c.getMessage());
                c = c.getCause();
            }
            XposedBridge.log(MainHook.TAG + ": " + TAG + " " + sb.toString());
        }
    }

    private static Class<?> loadRunnerWithIsolatedNativeNamespace(
            ClassLoader appClassLoader, String moduleApkPath, String libDir) {
        try {
            try {
                Class.forName("com.mammon.audiosdk.structures.SAMICoreServerEvent", false, appClassLoader);
            } catch (ClassNotFoundException ignored) {
                XposedHelpers.callMethod(appClassLoader, "addDexPath", moduleApkPath);
            }
            ClassLoader samiCl = new dalvik.system.PathClassLoader(moduleApkPath, libDir, appClassLoader) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if (RUNNER_CLASS.equals(name)
                            || "com.mammon.audiosdk.bridge.SAMICoreHostBridge".equals(name)) {
                        Class<?> c = findLoadedClass(name);
                        if (c == null) {
                            c = findClass(name);
                        }
                        if (resolve) resolveClass(c);
                        return c;
                    }
                    return super.loadClass(name, resolve);
                }
            };
            sModuleClassLoader = samiCl;
            // 进程内自起 TTNet cronet engine（SAMICore inject 复用前提；幂等）
            initCronetEngineIfNeeded(samiCl);
            return Class.forName(RUNNER_CLASS, true, samiCl);
        } catch (Throwable t) {
            XposedBridge.log(MainHook.TAG + ": " + TAG + " loadRunnerWithIsolatedNativeNamespace err: " + t);
            return null;
        }
    }

    private static ClassLoader sModuleClassLoader;

    public static String resolveNativeLibDir(Context ctx, String moduleApkPath) {
        if (moduleApkPath != null && !moduleApkPath.isEmpty()) {
            File apkParent = new File(moduleApkPath).getParentFile();
            if (apkParent != null) {
                File arm64 = new File(apkParent, "lib/arm64");
                if (new File(arm64, "libaudioeffect.so").isFile()) {
                    return arm64.getAbsolutePath();
                }
                File arm64v8a = new File(apkParent, "lib/arm64-v8a");
                if (new File(arm64v8a, "libaudioeffect.so").isFile()) {
                    return arm64v8a.getAbsolutePath();
                }
            }
            // 系统提取目录缺失（streamed reinstall 可能不重建 lib/arm64）：
            // 直接从模块 APK 解压全套 so 到宿主应用私有目录，绕开安装时序。
            if (ctx != null) {
                File self = new File(ctx.getDir("app_standalone_sami", 0), "lib/arm64-v8a");
                if (extractLibsFromApk(new File(moduleApkPath), self)) {
                    return self.getAbsolutePath();
                }
            }
        }
        if (ctx != null) {
            try {
                ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(MainHook.MODULE_PKG, 0);
                if (ai != null && ai.nativeLibraryDir != null
                        && new File(ai.nativeLibraryDir, "libaudioeffect.so").isFile()) {
                    return ai.nativeLibraryDir;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 从模块 APK 内 lib/arm64-v8a/ 解压全套 SAMICore 原生库到宿主应用私有目录（幂等）。 */
    private static boolean extractLibsFromApk(File apk, File dest) {
        try {
            if (!apk.isFile()) return false;
            if (new File(dest, "libaudioeffect.so").isFile()
                    && new File(dest, "libquick.so").isFile()
                    && new File(dest, "libsscronet.so").isFile()) {
                return true;
            }
            if (dest.getParentFile() != null) {
                dest.getParentFile().mkdirs();
            }
            java.util.zip.ZipFile zf = new java.util.zip.ZipFile(apk);
            try {
                java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    java.util.zip.ZipEntry e = en.nextElement();
                    String n = e.getName();
                    if (n.startsWith("lib/arm64-v8a/") && n.endsWith(".so") && !e.isDirectory()) {
                        File out = new File(dest, n.substring(n.lastIndexOf('/') + 1));
                        try (java.io.InputStream in = zf.getInputStream(e);
                             java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                            byte[] buf = new byte[65536];
                            int len;
                            while ((len = in.read(buf)) > 0) {
                                fos.write(buf, 0, len);
                            }
                        }
                    }
                }
            } finally {
                zf.close();
            }
            return new File(dest, "libaudioeffect.so").isFile()
                    && new File(dest, "libquick.so").isFile()
                    && new File(dest, "libsscronet.so").isFile();
        } catch (Throwable t) {
            return false;
        }
    }
}
