package com.ooxxcc.doubaoime;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.SystemClock;

/**
 * 轻量配置提供器：供豆包进程在冷启动或每次弹起键盘（onStartInputView）时主动拉取最新配置，
 * 避免 HyperOS Greezer 冻结后台进程导致广播延迟或丢失。
 */
public class ConfigProvider extends ContentProvider {

    public static final String AUTHORITY = "com.ooxxcc.doubaoime.config";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY);
    public static final String METHOD_GET_CONFIG = "get_config";
    public static final String KEY_CONFIG_REV = "config_rev";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Context ctx = getContext();
        if (ctx == null) return null;
        if (!isAuthorizedCaller(ctx)) return null;
        if (METHOD_GET_CONFIG.equals(method)) return buildConfigBundle(ctx);
        return null;
    }

    private Bundle buildConfigBundle(Context ctx) {
        SharedPreferences sp = ConfigActivity.openConfigPrefs(ctx);
        Bundle out = new Bundle();
        out.putLong(KEY_CONFIG_REV, sp.getLong(KEY_CONFIG_REV, 0L));
        out.putBoolean(MainHook.KEY_EN_DIRECT, sp.getBoolean(MainHook.KEY_EN_DIRECT, true));
        out.putBoolean(MainHook.KEY_CN_TO_EN_RAW, sp.getBoolean(MainHook.KEY_CN_TO_EN_RAW, true));
        out.putBoolean(MainHook.KEY_CN_NUM_RAW, sp.getBoolean(MainHook.KEY_CN_NUM_RAW, true));
        out.putBoolean(MainHook.KEY_NUM1234_TO_SWITCH_IME, sp.getBoolean(MainHook.KEY_NUM1234_TO_SWITCH_IME, true));
        out.putBoolean(MainHook.KEY_SWITCH_IME_PICKER, sp.getBoolean(MainHook.KEY_SWITCH_IME_PICKER, false));
        out.putBoolean(MainHook.KEY_SHRINK_TOPBAR_CN, sp.getBoolean(MainHook.KEY_SHRINK_TOPBAR_CN, true));
        out.putInt(MainHook.KEY_TOPBAR_SCALE_PERCENT, sp.getInt(MainHook.KEY_TOPBAR_SCALE_PERCENT, 80));
        out.putBoolean(MainHook.KEY_COMPACT_BOTTOM_BAR, sp.getBoolean(MainHook.KEY_COMPACT_BOTTOM_BAR, true));
        out.putInt(MainHook.KEY_BOTTOM_BAR_HEIGHT_DP, sp.getInt(MainHook.KEY_BOTTOM_BAR_HEIGHT_DP, 36));
        out.putBoolean(MainHook.KEY_BOTTOM_BAR_GLASS, sp.getBoolean(MainHook.KEY_BOTTOM_BAR_GLASS, false));
        out.putInt(MainHook.KEY_BOTTOM_BAR_OPACITY, sp.getInt(MainHook.KEY_BOTTOM_BAR_OPACITY, 40));
        out.putInt(MainHook.KEY_BOTTOM_BAR_BLUR, sp.getInt(MainHook.KEY_BOTTOM_BAR_BLUR, 20));
        out.putInt(MainHook.KEY_KEYBOARD_BOTTOM_PADDING_DP, sp.getInt(MainHook.KEY_KEYBOARD_BOTTOM_PADDING_DP, 0));
        out.putBoolean(MainHook.KEY_SWIPE_DISMISS_TOPBAR, sp.getBoolean(MainHook.KEY_SWIPE_DISMISS_TOPBAR, true));
        out.putBoolean(MainHook.KEY_FOLDABLE_NATIVE_SPLIT, sp.getBoolean(MainHook.KEY_FOLDABLE_NATIVE_SPLIT, true));
        out.putString(MainHook.KEY_HIDDEN_OVERRIDES_JSON, sp.getString(MainHook.KEY_HIDDEN_OVERRIDES_JSON, "{}"));
        return out;
    }

    /** 仅允许目标输入法（豆包）与本模块自身读取配置，拒绝第三方应用窥探。 */
    private static boolean isAuthorizedCaller(Context ctx) {
        int uid = Binder.getCallingUid();
        if (uid == android.os.Process.myUid()) return true;
        try {
            String[] pkgs = ctx.getPackageManager().getPackagesForUid(uid);
            if (pkgs == null) return false;
            for (String p : pkgs) {
                if (MainHook.TARGET_PKG.equals(p)
                        || MainHook.MODULE_PKG.equals(p)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
