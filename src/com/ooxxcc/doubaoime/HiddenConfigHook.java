package com.ooxxcc.doubaoime;

import org.json.JSONObject;

import java.lang.annotation.Annotation;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * 全量隐藏配置（本地隐藏 + C++ 底层 liboime-config + 云控 InputSettings$$Impl + 正式版调试门禁）统一 Hook 引擎。
 *
 * 设计原则：
 * - 仅覆写用户明确修改过（非 __DEFAULT__）的合法配置项，未改项 100% 透传原厂默认值/云控值；
 * - 云控 POJO 通过运行期反射读取 @SerializedName("...") 注解匹配字段，不依赖混淆字段名；
 * - 本地 SettingsConfigNext 拦截读接口而不破坏原厂 SharedPreferences，恢复默认即无损还原；
 * - 底层 C++ 引擎通过拦截 ReloadConfig / prepareStartupConfig 注入 JSON 并支持运行期热刷新。
 */
public final class HiddenConfigHook {

    private static volatile Map<String, String> sOverrides = Collections.emptyMap();
    private static final ConcurrentHashMap<Class<?>, Map<String, Field>> sSerializedFieldCache = new ConcurrentHashMap<>();
    private static final Set<String> REMOTE_METHODS = collectRemoteMethods();
    private static final Map<String, HiddenConfigSpec.Option> LOCAL_PREF_INDEX = buildLocalPrefIndex();

    private static volatile WeakReference<Object> sInputSettingsImplRef = new WeakReference<>(null);
    private static volatile Class<?> sKeyboardJniClass;
    private static volatile Class<?> sSettingsConfigNextClass;
    private static volatile boolean sSelfReloading = false;
    private static volatile int sRemotePatchHits = 0;
    private static volatile int sLocalPatchHits = 0;
    private static volatile int sEnginePatchHits = 0;

    private HiddenConfigHook() {
    }

    private static Set<String> collectRemoteMethods() {
        Set<String> set = new HashSet<>();
        for (HiddenConfigSpec.Option o : HiddenConfigSpec.ALL_OPTIONS) {
            if (o.remoteMethod != null && !o.remoteMethod.isEmpty()) {
                set.add(o.remoteMethod);
            }
        }
        return Collections.unmodifiableSet(set);
    }

    private static Map<String, HiddenConfigSpec.Option> buildLocalPrefIndex() {
        Map<String, HiddenConfigSpec.Option> map = new HashMap<>();
        for (HiddenConfigSpec.Option o : HiddenConfigSpec.ALL_OPTIONS) {
            if (o.targetKey != null && !o.targetKey.isEmpty()
                    && (o.sourceType == HiddenConfigSpec.SourceType.LOCAL_PREF
                    || o.sourceType == HiddenConfigSpec.SourceType.GATE_HOOK
                    || o.sourceType == HiddenConfigSpec.SourceType.ENGINE_JSON)) {
                map.put(o.targetKey, o);
            }
            if (o.extraKey != null && !o.extraKey.isEmpty()) {
                map.put(o.extraKey, o);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /** 校验覆写值是否严格落在 HiddenConfigSpec 声明的合法值域内。 */
    public static boolean isValidOverrideValue(HiddenConfigSpec.Option opt, String raw) {
        return HiddenConfigSpec.isValidOverrideValue(opt, raw);
    }

    public static void loadFromJson(String jsonStr) {
        if (jsonStr == null || jsonStr.isEmpty()) {
            sOverrides = Collections.emptyMap();
            return;
        }
        try {
            JSONObject obj = new JSONObject(jsonStr);
            Map<String, String> next = new HashMap<>();
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = obj.optString(k, HiddenConfigSpec.VALUE_DEFAULT);
                HiddenConfigSpec.Option opt = HiddenConfigSpec.BY_ID.get(k);
                if (isValidOverrideValue(opt, v)) {
                    next.put(k, v);
                }
            }
            // 原子引用替换，读方绝不会观察到 clear+put 之间的瞬时空表
            sOverrides = Collections.unmodifiableMap(next);
        } catch (Throwable t) {
            MainHook.logTrace("HiddenConfigHook loadFromJson err: " + t);
        }
    }

    public static String exportToJson() {
        JSONObject obj = new JSONObject();
        for (Map.Entry<String, String> e : sOverrides.entrySet()) {
            try {
                obj.put(e.getKey(), e.getValue());
            } catch (Throwable ignored) {
            }
        }
        return obj.toString();
    }

    public static int getActiveOverrideCount() {
        return sOverrides.size();
    }

    public static String statusSummary() {
        return "已覆写 " + sOverrides.size() + " 项（云控命中 " + sRemotePatchHits
                + " / 本地命中 " + sLocalPatchHits + " / 引擎注入 " + sEnginePatchHits + "）";
    }

    public static void applyLiveUpdate(String jsonStr) {
        loadFromJson(jsonStr);
        clearRemoteCache();
        pushEngineDeltaReload();
        MainHook.logTrace("hidden overrides updated count=" + sOverrides.size());
    }

    public static void installHooks(ClassLoader cl) {
        try {
            sKeyboardJniClass = XposedHelpers.findClass("com.bytedance.android.doubaoime.KeyboardJni", cl);
            sSettingsConfigNextClass = XposedHelpers.findClass("com.bytedance.android.input.common.SettingsConfigNext", cl);
        } catch (Throwable ignored) {
        }
        hookInputSettingsImpl(cl);
        hookSettingsConfigNext(cl);
        hookEngineConfigJson(cl);
        hookDebugGates(cl);
        MainHook.logTrace("HiddenConfigHook installed remoteMethods=" + REMOTE_METHODS.size());
    }

    private static void hookInputSettingsImpl(ClassLoader cl) {
        try {
            Class<?> implCls = XposedHelpers.findClass(
                    "com.bytedance.android.input.basic.settings.impl.InputSettings$$Impl", cl);
            for (final String methodName : REMOTE_METHODS) {
                try {
                    Method m = implCls.getDeclaredMethod(methodName);
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            sInputSettingsImplRef = new WeakReference<>(param.thisObject);
                            Object pojo = param.getResult();
                            if (pojo == null || sOverrides.isEmpty()) return;
                            patchRemotePojo(methodName, pojo);
                        }
                    });
                } catch (Throwable t) {
                    MainHook.logTrace("hookRemote method " + methodName + " err: " + t);
                }
            }
        } catch (Throwable t) {
            MainHook.logTrace("hookInputSettingsImpl err: " + t);
        }
    }

    private static void hookSettingsConfigNext(ClassLoader cl) {
        try {
            Class<?> scCls = XposedHelpers.findClass(
                    "com.bytedance.android.input.common.SettingsConfigNext", cl);

            XposedHelpers.findAndHookMethod(
                    scCls,
                    "d",
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (sOverrides.isEmpty()) return;
                            String key = (String) param.args[0];
                            Object patched = resolveLocalPrefOverride(key, param.getResult());
                            if (patched != null) {
                                param.setResult(patched);
                                sLocalPatchHits++;
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    scCls,
                    "e",
                    Object.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (sOverrides.isEmpty()) return;
                            String key = (String) param.args[1];
                            Object patched = resolveLocalPrefOverride(key, param.getResult());
                            if (patched != null) {
                                param.setResult(patched);
                                sLocalPatchHits++;
                            }
                        }
                    });

            XposedHelpers.findAndHookMethod(
                    scCls,
                    "a",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (sOverrides.isEmpty()) return;
                            Object res = param.getResult();
                            if (res instanceof String) {
                                String patched = patchEngineJson((String) res);
                                if (patched != null) {
                                    param.setResult(patched);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            MainHook.logTrace("hookSettingsConfigNext err: " + t);
        }
    }

    private static void hookEngineConfigJson(ClassLoader cl) {
        Class<?> jniCls = sKeyboardJniClass;
        if (jniCls == null) return;
        for (String name : new String[]{"ReloadConfig", "prepareStartupConfig"}) {
            try {
                XposedHelpers.findAndHookMethod(
                        jniCls,
                        name,
                        String.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (sSelfReloading || sOverrides.isEmpty()) return;
                                Object a0 = param.args[0];
                                if (a0 instanceof String) {
                                    String patched = patchEngineJson((String) a0);
                                    if (patched != null) {
                                        param.args[0] = patched;
                                        sEnginePatchHits++;
                                    }
                                }
                            }
                        });
            } catch (Throwable t) {
                MainHook.logTrace("hookEngineConfigJson " + name + " err: " + t);
            }
        }
    }

    private static void hookDebugGates(ClassLoader cl) {
        Class<?> jniCls = sKeyboardJniClass;
        if (jniCls != null) {
            try {
                XposedHelpers.findAndHookMethod(
                        jniCls,
                        "ShouldShowLlmCornerBadge",
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Boolean v = getBoolOverride("dbg_llm_corner_badge");
                                if (v != null) {
                                    param.setResult(v);
                                }
                            }
                        });
            } catch (Throwable t) {
                MainHook.logTrace("hook ShouldShowLlmCornerBadge err: " + t);
            }
            try {
                XposedHelpers.findAndHookMethod(
                        jniCls,
                        "ShouldShowCandidateInfo",
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Boolean v = getBoolOverride("dbg_candidate_info");
                                if (v != null) {
                                    param.setResult(v);
                                }
                            }
                        });
            } catch (Throwable t) {
                MainHook.logTrace("hook ShouldShowCandidateInfo err: " + t);
            }
        }

        try {
            Class<?> appGlobalsB = XposedHelpers.findClass(
                    "com.bytedance.android.input.basic.IAppGlobals$b", cl);
            XposedHelpers.findAndHookMethod(
                    appGlobalsB,
                    "c",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Boolean v = getBoolOverride("dbg_unlock_project_mode");
                            if (v != null) {
                                param.setResult(v);
                            }
                        }
                    });
        } catch (Throwable t) {
            MainHook.logTrace("hook IAppGlobals$b.c err: " + t);
        }
    }

    private static Boolean getBoolOverride(String optionId) {
        String raw = sOverrides.get(optionId);
        if (raw == null || HiddenConfigSpec.VALUE_DEFAULT.equals(raw)) return null;
        return "true".equals(raw);
    }

    private static Object resolveLocalPrefOverride(String prefKey, Object origValue) {
        if (prefKey == null) return null;
        Map<String, String> cur = sOverrides;
        if (cur.isEmpty()) return null;
        HiddenConfigSpec.Option o = LOCAL_PREF_INDEX.get(prefKey);
        if (o == null) return null;
        String raw = cur.get(o.id);
        if (raw == null) return null;
        return coerceValue(o.valueType, raw, origValue);
    }

    private static void patchRemotePojo(String methodName, Object pojo) {
        Map<String, Field> fields = getSerializedFields(pojo.getClass());
        if (fields.isEmpty()) return;
        boolean patchedAny = false;
        for (HiddenConfigSpec.Option o : HiddenConfigSpec.ALL_OPTIONS) {
            if (!methodName.equals(o.remoteMethod)) continue;
            String raw = sOverrides.get(o.id);
            if (raw == null) continue;
            if (setPojoField(pojo, fields, o.targetKey, o.valueType, raw)) {
                patchedAny = true;
            }
            if (o.extraKey != null && !o.extraKey.isEmpty() && !o.extraKey.equals(o.targetKey)) {
                if (setPojoField(pojo, fields, o.extraKey, o.valueType, raw)) {
                    patchedAny = true;
                }
            }
        }
        if (patchedAny) {
            sRemotePatchHits++;
        }
    }

    private static boolean setPojoField(
            Object pojo, Map<String, Field> fields, String jsonKey,
            HiddenConfigSpec.ValueType vt, String raw) {
        Field f = fields.get(jsonKey);
        if (f == null) return false;
        try {
            Class<?> ft = f.getType();
            if (ft == boolean.class || ft == Boolean.class) {
                f.set(pojo, "true".equals(raw));
                return true;
            } else if (ft == int.class || ft == Integer.class) {
                f.set(pojo, Integer.parseInt(raw));
                return true;
            } else if (ft == long.class || ft == Long.class) {
                f.set(pojo, Long.parseLong(raw));
                return true;
            } else if (ft == float.class || ft == Float.class) {
                f.set(pojo, Float.parseFloat(raw));
                return true;
            } else if (ft == double.class || ft == Double.class) {
                f.set(pojo, Double.parseDouble(raw));
                return true;
            } else if (ft == String.class) {
                f.set(pojo, raw);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Map<String, Field> getSerializedFields(Class<?> cls) {
        Map<String, Field> cached = sSerializedFieldCache.get(cls);
        if (cached != null) return cached;
        Map<String, Field> map = new HashMap<>();
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            for (Field f : cur.getDeclaredFields()) {
                for (Annotation ann : f.getAnnotations()) {
                    String annName = ann.annotationType().getName();
                    if (annName.endsWith("SerializedName")) {
                        try {
                            Method valMethod = ann.annotationType().getMethod("value");
                            Object val = valMethod.invoke(ann);
                            if (val instanceof String) {
                                f.setAccessible(true);
                                map.put((String) val, f);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            cur = cur.getSuperclass();
        }
        sSerializedFieldCache.put(cls, map);
        return map;
    }

    private static String patchEngineJson(String rawJson) {
        if (rawJson == null || rawJson.isEmpty() || sOverrides.isEmpty()) return null;
        try {
            JSONObject obj = new JSONObject(rawJson);
            boolean changed = false;
            for (HiddenConfigSpec.Option o : HiddenConfigSpec.ALL_OPTIONS) {
                String raw = sOverrides.get(o.id);
                if (raw == null) continue;
                boolean forEngine = (o.sourceType == HiddenConfigSpec.SourceType.ENGINE_JSON
                        || o.sourceType == HiddenConfigSpec.SourceType.LOCAL_PREF
                        || o.sourceType == HiddenConfigSpec.SourceType.GATE_HOOK);
                if (!forEngine && o.extraKey == null) continue;
                if (forEngine && o.targetKey != null && !"unlock_project_mode".equals(o.targetKey)) {
                    putTypedJson(obj, o.targetKey, o.valueType, raw);
                    changed = true;
                }
                if (o.extraKey != null && !o.extraKey.isEmpty() && !o.extraKey.equals(o.targetKey)) {
                    putTypedJson(obj, o.extraKey, o.valueType, raw);
                    changed = true;
                }
            }
            return changed ? obj.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void putTypedJson(JSONObject obj, String key, HiddenConfigSpec.ValueType vt, String raw) {
        try {
            if (vt == HiddenConfigSpec.ValueType.TRISTATE_BOOL) {
                obj.put(key, "true".equals(raw));
            } else if (vt == HiddenConfigSpec.ValueType.ENUM_INT) {
                obj.put(key, Integer.parseInt(raw));
            } else if (vt == HiddenConfigSpec.ValueType.ENUM_LONG) {
                obj.put(key, Long.parseLong(raw));
            } else {
                obj.put(key, raw);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object coerceValue(HiddenConfigSpec.ValueType vt, String raw, Object orig) {
        try {
            if (vt == HiddenConfigSpec.ValueType.TRISTATE_BOOL || orig instanceof Boolean) {
                return "true".equals(raw);
            }
            if (vt == HiddenConfigSpec.ValueType.ENUM_INT || orig instanceof Integer) {
                return Integer.parseInt(raw);
            }
            if (vt == HiddenConfigSpec.ValueType.ENUM_LONG || orig instanceof Long) {
                return Long.parseLong(raw);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void clearRemoteCache() {
        Object impl = sInputSettingsImplRef.get();
        if (impl == null) return;
        try {
            Field f = impl.getClass().getDeclaredField("mCachedSettings");
            f.setAccessible(true);
            Object cache = f.get(impl);
            if (cache instanceof Map) {
                ((Map<?, ?>) cache).clear();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void pushEngineDeltaReload() {
        Class<?> jniCls = sKeyboardJniClass;
        if (jniCls == null) return;
        try {
            String baseJson = "{}";
            if (sSettingsConfigNextClass != null) {
                Object dumped = XposedHelpers.callStaticMethod(sSettingsConfigNextClass, "a", true);
                if (dumped instanceof String && !((String) dumped).isEmpty()) {
                    baseJson = (String) dumped;
                }
            }
            String patched = patchEngineJson(baseJson);
            String toSend = (patched != null) ? patched : baseJson;
            if ("{}".equals(toSend)) return;
            Object jni = XposedHelpers.callStaticMethod(jniCls, "getKeyboardJni");
            if (jni == null) return;
            sSelfReloading = true;
            try {
                XposedHelpers.callMethod(jni, "ReloadConfig", toSend);
                sEnginePatchHits++;
            } finally {
                sSelfReloading = false;
            }
        } catch (Throwable t) {
            MainHook.logTrace("pushEngineDeltaReload err: " + t);
        }
    }
}
