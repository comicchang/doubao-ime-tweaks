package com.local.doubaoime;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

/**
 * 轻量只读配置提供器：供豆包进程在冷启动或每次弹起键盘（onStartInputView）时主动拉取最新配置，
 * 避免 HyperOS Greezer 冻结后台进程导致广播延迟或丢失。
 */
public class ConfigProvider extends ContentProvider {

    public static final String AUTHORITY = "com.local.doubaoime.config";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY);
    public static final String METHOD_GET_CONFIG = "get_config";
    public static final String KEY_CONFIG_REV = "config_rev";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!METHOD_GET_CONFIG.equals(method)) return null;
        Context ctx = getContext();
        if (ctx == null) return null;
        SharedPreferences sp = ctx.getSharedPreferences(ConfigActivity.LOCAL_UI_PREF, Context.MODE_PRIVATE);
        Bundle out = new Bundle();
        out.putLong(KEY_CONFIG_REV, sp.getLong(KEY_CONFIG_REV, 0L));
        out.putBoolean(MainHook.KEY_EN_DIRECT, sp.getBoolean(MainHook.KEY_EN_DIRECT, true));
        out.putBoolean(MainHook.KEY_CN_TO_EN_RAW, sp.getBoolean(MainHook.KEY_CN_TO_EN_RAW, true));
        out.putBoolean(MainHook.KEY_NUM1234_TO_SWITCH_IME, sp.getBoolean(MainHook.KEY_NUM1234_TO_SWITCH_IME, true));
        out.putBoolean(MainHook.KEY_SWITCH_IME_PICKER, sp.getBoolean(MainHook.KEY_SWITCH_IME_PICKER, false));
        out.putBoolean(MainHook.KEY_HIDE_TOPBAR_EN, sp.getBoolean(MainHook.KEY_HIDE_TOPBAR_EN, true));
        out.putBoolean(MainHook.KEY_SHRINK_TOPBAR_CN, sp.getBoolean(MainHook.KEY_SHRINK_TOPBAR_CN, true));
        out.putInt(MainHook.KEY_TOPBAR_SCALE_PERCENT, sp.getInt(MainHook.KEY_TOPBAR_SCALE_PERCENT, 80));
        out.putString(MainHook.KEY_HIDDEN_OVERRIDES_JSON, sp.getString(MainHook.KEY_HIDDEN_OVERRIDES_JSON, "{}"));
        return out;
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
