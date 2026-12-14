package com.ooxxcc.doubaoime;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 豆包输入法增强配置界面（HyperOS / Miuix 风格，6 分页 + 分组卡片 + 实时搜索 + 详尽行为解释）。
 */
public class ConfigActivity extends Activity {

    static final String LOCAL_UI_PREF = "doubao_tweaks_ui_cache";

    private HyperUi ui;
    private TextView mStatusBadge;
    private TextView mRestartBtn;
    private LinearLayout mTabContainer;
    private LinearLayout mContentContainer;
    private ScrollView mContentScroll;
    private EditText mSearchInput;

    private int mCurrentPage = HiddenConfigSpec.PAGE_CORE;
    private String mSearchQuery = "";
    private boolean mRegistered = false;
    private boolean mConnected = false;

    // 核心增强开关状态
    private boolean mEnDirect = true;
    private boolean mCnToEnRaw = true;
    private boolean mNum1234ToSwitchIme = true;
    private boolean mSwitchImeUsePicker = false;
    private boolean mShrinkTopBarCn = true;
    private int mTopBarScalePercent = 80;
    private boolean mCompactBottomBar = false;
    private int mBottomBarHeightDp = 36;
    private boolean mBottomBarGlass = false;
    private int mBottomBarOpacity = 40;
    private int mBottomBarBlur = 20;
    private int mKeyboardBottomPaddingDp = 0;
    private boolean mSwipeDismissTopBar = true;

    // Gboard ↔ 豆包语音桥接
    private boolean mGboardRelayEnable = false;
    private boolean mGboardRelayMic = true;
    private boolean mGboardRelayHyperBar = true;
    private boolean mGboardRelaySpaceLongPress = true;
    private int mGboardRelaySpaceHoldMs = SpacebarVoiceGesture.DEFAULT_HOLD_MS;
    private boolean mGboardRelayAutoReturn = true;

    // 隐藏配置覆写表（仅存非 __DEFAULT__ 的键）
    private final LinkedHashMap<String, String> mHiddenOverrides = new LinkedHashMap<>();

    // 运行期诊断信息
    private boolean mTriggersInjected = false;
    private boolean mOverlayOk = false;
    private int mEnCount = 0;
    private int mCnCount = 0;
    private int mSwCount = 0;
    private String mTopBarStatus = "等待连接豆包进程…";
    private String mBottomBarStatus = "等待连接豆包进程…";
    private String mGestureStatus = "等待连接豆包进程…";
    private String mHiddenStatus = "等待连接豆包进程…";
    private String mTrace = "";
    private String mLastQueryNonce = "";

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && MainHook.ACTION_STATE_RESULT.equals(intent.getAction())) {
                applyRemoteState(intent);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = HyperUi.of(this);
        ui.applyWindow(this);
        loadLocalCache();
        buildRootUi();
        renderTabs();
        renderCurrentPage();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!mRegistered) {
            IntentFilter f = new IntentFilter(MainHook.ACTION_STATE_RESULT);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(mReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(mReceiver, f);
            }
            mRegistered = true;
        }
        sendQuery();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mRegistered) {
            unregisterReceiver(mReceiver);
            mRegistered = false;
        }
    }

    private void buildRootUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ui.bg);

        // 顶部固定头区（标题 + 主题 + 连接徽标 + 搜索 + 分页栏）
        LinearLayout topArea = new LinearLayout(this);
        topArea.setOrientation(LinearLayout.VERTICAL);
        topArea.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(8));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(ui.text("XDoubaoIME", 24, ui.text, true));
        TextView sub = ui.text("豆包输入法增强 · HyperOS 底栏/手势与全量隐藏配置", 12, ui.muted, false);
        sub.setPadding(0, ui.dp(2), 0, 0);
        titleCol.addView(sub);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView themeBtn = ui.pill(HyperUi.themeModeLabel(this), ui.surface, ui.text);
        themeBtn.setOnClickListener(v -> {
            HyperUi.cycleThemeMode(this);
            recreate();
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.rightMargin = ui.dp(6);
        header.addView(themeBtn, tlp);

        mRestartBtn = ui.pill("重启", ui.accentSoft, ui.accent);
        mRestartBtn.setOnClickListener(v -> triggerRestartScopedApps(mRestartBtn));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.rightMargin = ui.dp(6);
        header.addView(mRestartBtn, rlp);

        mStatusBadge = ui.pill("未连接", ui.surface, ui.muted);
        mStatusBadge.setOnClickListener(v -> {
            sendQuery();
            Toast.makeText(this, "正在重新连接豆包进程…", Toast.LENGTH_SHORT).show();
        });
        header.addView(mStatusBadge);
        topArea.addView(header);

        // 搜索框
        mSearchInput = new EditText(this);
        mSearchInput.setHint("搜索全部 " + HiddenConfigSpec.ALL_OPTIONS.size() + " 项配置（名称 / 行为说明 / 底层键名）");
        mSearchInput.setHintTextColor(ui.muted);
        mSearchInput.setTextColor(ui.text);
        mSearchInput.setTextSize(13);
        mSearchInput.setSingleLine(true);
        mSearchInput.setBackground(ui.rounded(ui.card, ui.dark ? 0xFF2C2C2E : 0xFFE5E7EB, 12));
        mSearchInput.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8));
        mSearchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                mSearchQuery = (s == null) ? "" : s.toString().trim();
                renderCurrentPage();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.topMargin = ui.dp(10);
        topArea.addView(mSearchInput, searchLp);

        // 横向分页栏
        HorizontalScrollView tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        mTabContainer = new LinearLayout(this);
        mTabContainer.setOrientation(LinearLayout.HORIZONTAL);
        mTabContainer.setPadding(0, ui.dp(10), 0, ui.dp(2));
        tabScroll.addView(mTabContainer);
        topArea.addView(tabScroll);

        root.addView(topArea);

        // 细分割线
        View sep = new View(this);
        sep.setBackgroundColor(ui.divider);
        root.addView(sep, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        // 主内容滚动区
        mContentScroll = new ScrollView(this);
        mContentScroll.setBackgroundColor(ui.bg);
        mContentContainer = new LinearLayout(this);
        mContentContainer.setOrientation(LinearLayout.VERTICAL);
        mContentContainer.setPadding(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(28));
        mContentScroll.addView(mContentContainer);
        root.addView(mContentScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void renderTabs() {
        mTabContainer.removeAllViews();
        for (int i = 0; i < HiddenConfigSpec.PAGE_TITLES.length; i++) {
            final int pageIdx = i;
            int activeInPage = countOverridesInPage(pageIdx);
            String label = HiddenConfigSpec.PAGE_TITLES[i];
            if (activeInPage > 0) {
                label = label + " · " + activeInPage;
            }
            boolean selected = (pageIdx == mCurrentPage && mSearchQuery.isEmpty());
            int bg = selected ? ui.accent : ui.surface;
            int fg = selected ? Color.WHITE : ui.text;
            TextView tab = ui.pill(label, bg, fg);
            tab.setTextSize(13);
            tab.setPadding(ui.dp(13), ui.dp(7), ui.dp(13), ui.dp(7));
            tab.setOnClickListener(v -> {
                mCurrentPage = pageIdx;
                if (!mSearchQuery.isEmpty()) {
                    mSearchInput.setText("");
                    mSearchQuery = "";
                }
                renderTabs();
                renderCurrentPage();
                mContentScroll.scrollTo(0, 0);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = ui.dp(8);
            mTabContainer.addView(tab, lp);
        }
    }

    private int countOverridesInPage(int pageIdx) {
        if (pageIdx == HiddenConfigSpec.PAGE_CORE || pageIdx == HiddenConfigSpec.PAGE_STATUS) {
            return 0;
        }
        int c = 0;
        for (HiddenConfigSpec.Option o : HiddenConfigSpec.optionsForPage(pageIdx)) {
            if (mHiddenOverrides.containsKey(o.id)) c++;
        }
        return c;
    }

    private void renderCurrentPage() {
        mContentContainer.removeAllViews();

        if (!mSearchQuery.isEmpty()) {
            renderSearchResults(mSearchQuery);
            return;
        }

        if (mCurrentPage == HiddenConfigSpec.PAGE_STATUS) {
            renderStatusPage();
            return;
        }

        // 语音与 AI 页顶部：Gboard 语音桥接卡片
        if (mCurrentPage == HiddenConfigSpec.PAGE_VOICE_AI) {
            renderGboardRelayCard();
        }

        // 分页说明提示卡片
        renderPageIntroBanner(mCurrentPage);

        // 隐私页顶部增加「一键静音全部遥测上报」快捷卡片
        if (mCurrentPage == HiddenConfigSpec.PAGE_PRIVACY_DEBUG) {
            renderPrivacyPresetBar();
        }

        List<HiddenConfigSpec.Option> pageOptions = HiddenConfigSpec.optionsForPage(mCurrentPage);
        renderGroupedOptions(pageOptions);
    }

    private void renderPageIntroBanner(int page) {
        String tip;
        switch (page) {
            case HiddenConfigSpec.PAGE_CORE:
                tip = "本页为模块核心体验改造：包含英文直出、中切英原字母、1234 改切输入法，以及顶部工具/候选栏中英统一缩高 20% 与配套组件等比缩放。";
                break;
            case HiddenConfigSpec.PAGE_ENGINE:
                tip = "本页暴露豆包 C++ 底层引擎（liboime-config.so）与云端候选/联想调优参数。所有项默认「跟随默认」，仅覆写你主动修改的项，随时可恢复默认。";
                break;
            case HiddenConfigSpec.PAGE_VOICE_AI:
                tip = "本页控制语音识别（VAD 断句、二次精修超时、口令发送、上下文）与 AI 助聊/智能整理阈值，均已按豆包源码合法值范围限定档位。";
                break;
            case HiddenConfigSpec.PAGE_UI_PERF:
                tip = "本页包含高刷渲染、取消限频、空格滑距、手写超时、蓝牙键盘、剪贴板行为及底层 Worker/冷启/IPC 超时保护等隐藏调优项。";
                break;
            case HiddenConfigSpec.PAGE_PRIVACY_DEBUG:
                tip = "上半部分可精准关闭豆包默认开启的遥测与日志上报；下半部分突破正式版工程门禁，开放候选来源角标（L/M+/M-）等官方隐藏调试能力。";
                break;
            default:
                tip = "";
                break;
        }
        if (tip.isEmpty()) return;
        LinearLayout card = ui.card();
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = ui.dp(8);
        TextView tv = ui.text(tip, 12, ui.muted, false);
        tv.setPadding(0, ui.dp(6), 0, ui.dp(6));
        card.addView(tv);
        mContentContainer.addView(card, clp);
    }

    /** 「语音与 AI」页顶部的 Gboard 语音桥接卡片（4 个开关 + 作用域提示）。 */
    private void renderGboardRelayCard() {
        mContentContainer.addView(ui.sectionHeader("Gboard 语音桥接"));
        LinearLayout card = ui.card();

        TextView hint = ui.text(
                "打字用 Gboard，按住语音时自动切到豆包开麦，语音上屏并结束录音后自动切回 Gboard。"
                        + "需在 LSPosed/Vector 中同时勾选 Gboard 与豆包两个作用域；"
                        + "点右上角「重启」会按作用域同时重启两者使配置立即生效。",
                11, ui.muted, false);
        hint.setPadding(0, ui.dp(8), 0, ui.dp(8));
        card.addView(hint);
        card.addView(ui.divider());

        card.addView(gboardRelayRow("G", ui.accent,
                "启用 Gboard 语音桥接",
                "总开关（默认关闭）。关闭时 Gboard 语音行为完全不变。",
                mGboardRelayEnable, MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE));
        card.addView(ui.divider());
        card.addView(gboardRelayRow("麦", ui.green,
                "拦截 Gboard 麦克风键",
                "点 Gboard 原生麦克风/语音搜索时改为切到豆包开麦（含键盘内语音按钮）。",
                mGboardRelayMic, MainHook.KEY_GBOARD_VOICE_INTERCEPT_MIC));
        card.addView(ui.divider());
        card.addView(gboardRelayRow("栏", ui.amber,
                "拦截 HyperOS 底栏语音键",
                "HyperOS 全面屏底栏的语音键同样桥接到豆包，而不是交给 Gboard 原生语音。",
                mGboardRelayHyperBar, MainHook.KEY_GBOARD_VOICE_INTERCEPT_HYPER_BAR));
        card.addView(ui.divider());
        card.addView(gboardRelayRow("空", ui.green,
                "空格原地长按进豆包语音",
                "在空格键原地按住满阈值轻震切豆包原生语音；按下即左右滑完全保留 Gboard 原生光标移动。",
                mGboardRelaySpaceLongPress, MainHook.KEY_GBOARD_VOICE_SPACE_LONGPRESS));
        card.addView(ui.divider());
        card.addView(buildSpaceHoldMsRow());
        card.addView(ui.divider());
        card.addView(gboardRelayRow("回", ui.accent,
                "语音结束后自动切回 Gboard",
                "识别文本上屏后静默约 0.9 秒、或语音面板关闭时自动回到 Gboard；关闭则停留在豆包。",
                mGboardRelayAutoReturn, MainHook.KEY_GBOARD_VOICE_AUTO_RETURN));

        mContentContainer.addView(card);
    }

    private View buildSpaceHoldMsRow() {
        final int[] presets = {200, 260, 320, 400};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, ui.dp(10), 0, ui.dp(10));

        TextView title = ui.text("空格长按触发阈值（当前 " + mGboardRelaySpaceHoldMs + "ms）",
                14, ui.text, true);
        TextView desc = ui.text("越小越快开麦，越大越不易误触；推荐 260ms，震动后开口不丢首字。",
                11, ui.muted, false);
        desc.setPadding(0, ui.dp(2), 0, ui.dp(8));
        box.addView(title);
        box.addView(desc);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        for (final int ms : presets) {
            boolean active = (mGboardRelaySpaceHoldMs == ms);
            TextView chip = ui.pill(ms + "ms",
                    active ? ui.accentSoft : ui.surface,
                    active ? ui.accent : ui.muted);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = ui.dp(8);
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                mGboardRelaySpaceHoldMs = ms;
                persistAndPush();
                renderCurrentPage();
            });
            chips.addView(chip);
        }
        box.addView(chips);
        return box;
    }

    private View gboardRelayRow(String badge, int color, String title, String desc,
                                boolean checked, final String key) {
        Switch sw = new Switch(this);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((b, isChecked) -> {
            setGboardRelayFlag(key, isChecked);
            persistAndPush();
        });
        return ui.switchRow(badge, color, title, desc, sw);
    }

    private void setGboardRelayFlag(String key, boolean v) {
        if (MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE.equals(key)) mGboardRelayEnable = v;
        else if (MainHook.KEY_GBOARD_VOICE_INTERCEPT_MIC.equals(key)) mGboardRelayMic = v;
        else if (MainHook.KEY_GBOARD_VOICE_INTERCEPT_HYPER_BAR.equals(key)) mGboardRelayHyperBar = v;
        else if (MainHook.KEY_GBOARD_VOICE_SPACE_LONGPRESS.equals(key)) mGboardRelaySpaceLongPress = v;
        else if (MainHook.KEY_GBOARD_VOICE_AUTO_RETURN.equals(key)) mGboardRelayAutoReturn = v;
    }

    private void renderPrivacyPresetBar() {
        LinearLayout card = ui.card();
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = ui.dp(10);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, ui.dp(8), 0, ui.dp(8));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(ui.text("一键静音后台遥测上报", 14, ui.text, true));
        TextView desc = ui.text("一键强制关闭：体验改进、绘制路径、FPS、刷新率、进程退出、目录体积与在线日志共 7 项上报", 11, ui.muted, false);
        desc.setPadding(0, ui.dp(2), 0, 0);
        col.addView(desc);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btn = ui.pill("一键关闭", ui.accentSoft, ui.accent);
        btn.setOnClickListener(v -> {
            String[] keys = {
                    "priv_report_inputdata",
                    "priv_upload_draw_path",
                    "priv_upload_fps",
                    "priv_upload_refresh_rate",
                    "priv_process_exit_track",
                    "priv_dir_size_report",
                    "priv_online_log"
            };
            for (String k : keys) {
                mHiddenOverrides.put(k, "false");
            }
            persistAndPush();
            renderTabs();
            renderCurrentPage();
            Toast.makeText(this, "已强制关闭 7 项遥测上报并同步到豆包", Toast.LENGTH_SHORT).show();
        });
        row.addView(btn);
        card.addView(row);
        mContentContainer.addView(card, clp);
    }

    private void renderSearchResults(String query) {
        String q = query.toLowerCase(Locale.ROOT);
        List<HiddenConfigSpec.Option> hits = new ArrayList<>();
        for (HiddenConfigSpec.Option o : HiddenConfigSpec.ALL_OPTIONS) {
            if (containsIgnoreCase(o.title, q)
                    || containsIgnoreCase(o.detailDesc, q)
                    || containsIgnoreCase(o.targetKey, q)
                    || containsIgnoreCase(o.group, q)
                    || containsIgnoreCase(o.remoteMethod, q)) {
                hits.add(o);
            }
        }
        TextView header = ui.sectionHeader("搜索结果（" + hits.size() + " 项）");
        mContentContainer.addView(header);
        if (hits.isEmpty()) {
            LinearLayout card = ui.card();
            TextView empty = ui.text("未找到匹配「" + query + "」的配置项", 13, ui.muted, false);
            empty.setPadding(0, ui.dp(12), 0, ui.dp(12));
            card.addView(empty);
            mContentContainer.addView(card);
            return;
        }
        renderGroupedOptions(hits);
    }

    private static boolean containsIgnoreCase(String s, String lowerQ) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(lowerQ);
    }

    private void renderGroupedOptions(List<HiddenConfigSpec.Option> options) {
        LinkedHashMap<String, List<HiddenConfigSpec.Option>> groups = new LinkedHashMap<>();
        for (HiddenConfigSpec.Option o : options) {
            List<HiddenConfigSpec.Option> g = groups.get(o.group);
            if (g == null) {
                g = new ArrayList<>();
                groups.put(o.group, g);
            }
            g.add(o);
        }

        for (Map.Entry<String, List<HiddenConfigSpec.Option>> entry : groups.entrySet()) {
            mContentContainer.addView(ui.sectionHeader(entry.getKey()));
            LinearLayout card = ui.card();
            List<HiddenConfigSpec.Option> list = entry.getValue();
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    card.addView(ui.divider());
                }
                card.addView(buildOptionRow(list.get(i)));
            }
            mContentContainer.addView(card);
        }
    }

    private View buildOptionRow(final HiddenConfigSpec.Option opt) {
        if (opt.valueType == HiddenConfigSpec.ValueType.DIRECT_BOOL) {
            Switch sw = new Switch(this);
            sw.setChecked(getDirectBool(opt.id));
            sw.setOnCheckedChangeListener((b, checked) -> {
                setDirectBool(opt.id, checked);
                persistAndPush();
                if (opt.needRestart) {
                    Toast.makeText(this, "已保存，点右上角「重启」立即生效", Toast.LENGTH_SHORT).show();
                }
            });
            LinearLayout row = ui.switchRow(opt.badge, opt.badgeColor, opt.title, opt.detailDesc, sw);
            return row;
        }

        // 三态布尔 / 合法枚举档位行
        String curVal = getChoiceStoredValue(opt);
        boolean overridden = (curVal != null && !HiddenConfigSpec.VALUE_DEFAULT.equals(curVal));
        String valueLabel = opt.labelForStoredValue(curVal);

        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        wrapper.setPadding(0, ui.dp(11), 0, ui.dp(11));

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView badge = ui.text(opt.badge, 11, Color.WHITE, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(ui.rounded(opt.badgeColor, 0, 9));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ui.dp(30), ui.dp(26));
        blp.rightMargin = ui.dp(10);
        topRow.addView(badge, blp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(ui.text(opt.title, 15, ui.text, true));
        TextView meta = ui.text(opt.sourceSummary(), 11, ui.muted, false);
        meta.setPadding(0, ui.dp(1), 0, 0);
        titleCol.addView(meta);
        topRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int pillBg;
        int pillFg;
        if (!overridden) {
            pillBg = ui.surface;
            pillFg = ui.muted;
        } else if ("true".equals(curVal)) {
            pillBg = ui.dark ? 0xFF132E1C : 0xFFE6F8ED;
            pillFg = ui.green;
        } else if ("false".equals(curVal)) {
            pillBg = ui.dark ? 0xFF3A1818 : 0xFFFEE2E2;
            pillFg = ui.red;
        } else {
            pillBg = ui.accentSoft;
            pillFg = ui.accent;
        }
        String shortLabel = overridden ? valueLabel : "跟随默认";
        TextView valPill = ui.pill(shortLabel, pillBg, pillFg);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = ui.dp(8);
        topRow.addView(valPill, vlp);
        wrapper.addView(topRow);

        // 详尽行为解释
        String descText = opt.detailDesc + "\n原厂默认：" + opt.defaultDesc + " · 点击选择合法档位";
        TextView desc = ui.text(descText, 12, ui.muted, false);
        desc.setPadding(ui.dp(40), ui.dp(5), 0, 0);
        wrapper.addView(desc);

        wrapper.setOnClickListener(v -> showChoiceDialog(opt));
        return wrapper;
    }

    private void showChoiceDialog(final HiddenConfigSpec.Option opt) {
        if (opt.choiceLabels == null || opt.choiceValues == null) return;
        String cur = getChoiceStoredValue(opt);
        int checkedIdx = 0;
        if (cur != null) {
            for (int i = 0; i < opt.choiceValues.length; i++) {
                if (cur.equals(opt.choiceValues[i])) {
                    checkedIdx = i;
                    break;
                }
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(opt.title)
                .setSingleChoiceItems(opt.choiceLabels, checkedIdx, (dialog, which) -> {
                    String chosen = opt.choiceValues[which];
                    applyChoiceValue(opt, chosen);
                    dialog.dismiss();
                    persistAndPush();
                    renderTabs();
                    renderCurrentPage();
                    if (opt.needRestart && !HiddenConfigSpec.VALUE_DEFAULT.equals(chosen)) {
                        Toast.makeText(this, "已保存，点右上角「重启」即可生效", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void renderStatusPage() {
        // 实时状态卡片
        mContentContainer.addView(ui.sectionHeader("模块运行状态"));
        LinearLayout statusCard = ui.card();
        TextView statusBody = ui.text(
                "连接状态：" + (mConnected ? "已连接豆包输入法主进程" : "未连接（请弹起一次豆包键盘后点刷新）") + "\n"
                        + "英文直出触发集：" + (mTriggersInjected ? "已注入 52 字母" : "待触发/已关闭")
                        + "（生效 " + mEnCount + " 次）\n"
                        + "中切英原字母上屏：已拦截 " + mCnCount + " 次\n"
                        + "1234 改切输入法：图标覆盖 " + (mOverlayOk ? "已生效" : "待验证")
                        + "（切换 " + mSwCount + " 次）\n"
                        + "顶部栏改造：" + mTopBarStatus + "\n"
                        + "HyperOS 底栏：" + mBottomBarStatus + "\n"
                        + "边距与手势：" + mGestureStatus + "\n"
                        + "隐藏配置引擎：" + mHiddenStatus,
                13, ui.text, false);
        statusBody.setPadding(0, ui.dp(8), 0, ui.dp(8));
        statusCard.addView(statusBody);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, ui.dp(4), 0, ui.dp(8));

        TextView refreshBtn = ui.pill("刷新状态", ui.accentSoft, ui.accent);
        refreshBtn.setOnClickListener(v -> sendQuery());
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.rightMargin = ui.dp(8);
        btnRow.addView(refreshBtn, lp1);

        TextView pushBtn = ui.pill("重新同步配置", ui.surface, ui.text);
        pushBtn.setOnClickListener(v -> {
            persistAndPush();
            Toast.makeText(this, "已重新推送全量配置到豆包进程", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.rightMargin = ui.dp(8);
        btnRow.addView(pushBtn, lp2);

        TextView restartStatusBtn = ui.pill("重启作用域", ui.accentSoft, ui.accent);
        restartStatusBtn.setOnClickListener(v -> triggerRestartScopedApps(restartStatusBtn));
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp3.rightMargin = ui.dp(8);
        btnRow.addView(restartStatusBtn, lp3);

        TextView resetBtn = ui.pill("重置隐藏项", ui.dark ? 0xFF3A1818 : 0xFFFEE2E2, ui.red);
        resetBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("重置全部隐藏配置")
                .setMessage("将所有引擎/本地/云控/隐私/调试隐藏配置恢复为「跟随默认」（保留第 1 页核心增强开关），确认继续？")
                .setPositiveButton("确认重置", (d, w) -> {
                    mHiddenOverrides.clear();
                    persistAndPush();
                    renderTabs();
                    renderCurrentPage();
                    Toast.makeText(this, "已清空所有隐藏项覆写", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show());
        btnRow.addView(resetBtn);
        statusCard.addView(btnRow);
        mContentContainer.addView(statusCard);

        // 已覆写清单卡片
        mContentContainer.addView(ui.sectionHeader("当前已覆写的隐藏配置（" + mHiddenOverrides.size() + " 项）"));
        LinearLayout ovCard = ui.card();
        if (mHiddenOverrides.isEmpty()) {
            TextView empty = ui.text("当前未覆写任何隐藏配置，豆包全部隐藏项均按原厂默认运行。", 12, ui.muted, false);
            empty.setPadding(0, ui.dp(10), 0, ui.dp(10));
            ovCard.addView(empty);
        } else {
            int idx = 0;
            for (Map.Entry<String, String> e : mHiddenOverrides.entrySet()) {
                HiddenConfigSpec.Option opt = HiddenConfigSpec.BY_ID.get(e.getKey());
                if (opt == null) continue;
                if (idx++ > 0) ovCard.addView(ui.divider());
                ovCard.addView(buildOptionRow(opt));
            }
        }
        mContentContainer.addView(ovCard);

        // 诊断轨迹
        mContentContainer.addView(ui.sectionHeader("最近运行日志"));
        LinearLayout diagCard = ui.card();
        TextView traceTv = ui.text((mTrace == null || mTrace.isEmpty()) ? "暂无记录" : mTrace, 11, ui.muted, false);
        traceTv.setTypeface(Typeface.MONOSPACE);
        traceTv.setPadding(0, ui.dp(8), 0, ui.dp(8));
        diagCard.addView(traceTv);
        mContentContainer.addView(diagCard);
    }

    private boolean getDirectBool(String id) {
        if (MainHook.KEY_EN_DIRECT.equals(id)) return mEnDirect;
        if (MainHook.KEY_CN_TO_EN_RAW.equals(id)) return mCnToEnRaw;
        if (MainHook.KEY_NUM1234_TO_SWITCH_IME.equals(id)) return mNum1234ToSwitchIme;
        if (MainHook.KEY_SWITCH_IME_PICKER.equals(id)) return mSwitchImeUsePicker;
        if (MainHook.KEY_SHRINK_TOPBAR_CN.equals(id)) return mShrinkTopBarCn;
        if (MainHook.KEY_COMPACT_BOTTOM_BAR.equals(id)) return mCompactBottomBar;
        if (MainHook.KEY_BOTTOM_BAR_GLASS.equals(id)) return mBottomBarGlass;
        if (MainHook.KEY_SWIPE_DISMISS_TOPBAR.equals(id)) return mSwipeDismissTopBar;
        return false;
    }

    private void setDirectBool(String id, boolean v) {
        if (MainHook.KEY_EN_DIRECT.equals(id)) mEnDirect = v;
        else if (MainHook.KEY_CN_TO_EN_RAW.equals(id)) mCnToEnRaw = v;
        else if (MainHook.KEY_NUM1234_TO_SWITCH_IME.equals(id)) mNum1234ToSwitchIme = v;
        else if (MainHook.KEY_SWITCH_IME_PICKER.equals(id)) mSwitchImeUsePicker = v;
        else if (MainHook.KEY_SHRINK_TOPBAR_CN.equals(id)) mShrinkTopBarCn = v;
        else if (MainHook.KEY_COMPACT_BOTTOM_BAR.equals(id)) mCompactBottomBar = v;
        else if (MainHook.KEY_BOTTOM_BAR_GLASS.equals(id)) mBottomBarGlass = v;
        else if (MainHook.KEY_SWIPE_DISMISS_TOPBAR.equals(id)) mSwipeDismissTopBar = v;
    }

    private String getChoiceStoredValue(HiddenConfigSpec.Option opt) {
        if (MainHook.KEY_TOPBAR_SCALE_PERCENT.equals(opt.id)) {
            return (mTopBarScalePercent == 80) ? HiddenConfigSpec.VALUE_DEFAULT : String.valueOf(mTopBarScalePercent);
        }
        if (MainHook.KEY_BOTTOM_BAR_HEIGHT_DP.equals(opt.id)) {
            return (mBottomBarHeightDp == 36) ? HiddenConfigSpec.VALUE_DEFAULT : String.valueOf(mBottomBarHeightDp);
        }
        if (MainHook.KEY_BOTTOM_BAR_OPACITY.equals(opt.id)) {
            return (mBottomBarOpacity == 40) ? HiddenConfigSpec.VALUE_DEFAULT : String.valueOf(mBottomBarOpacity);
        }
        if (MainHook.KEY_BOTTOM_BAR_BLUR.equals(opt.id)) {
            return (mBottomBarBlur == 20) ? HiddenConfigSpec.VALUE_DEFAULT : String.valueOf(mBottomBarBlur);
        }
        if (MainHook.KEY_KEYBOARD_BOTTOM_PADDING_DP.equals(opt.id)) {
            return (mKeyboardBottomPaddingDp == 0) ? HiddenConfigSpec.VALUE_DEFAULT : String.valueOf(mKeyboardBottomPaddingDp);
        }
        String v = mHiddenOverrides.get(opt.id);
        return (v == null) ? HiddenConfigSpec.VALUE_DEFAULT : v;
    }

    private static int parseIntOrDefault(String chosen, int defVal) {
        if (chosen == null || HiddenConfigSpec.VALUE_DEFAULT.equals(chosen)) {
            return defVal;
        }
        try {
            return Integer.parseInt(chosen);
        } catch (Throwable ignored) {
            return defVal;
        }
    }

    private void applyChoiceValue(HiddenConfigSpec.Option opt, String chosen) {
        if (MainHook.KEY_TOPBAR_SCALE_PERCENT.equals(opt.id)) {
            mTopBarScalePercent = parseIntOrDefault(chosen, 80);
            return;
        }
        if (MainHook.KEY_BOTTOM_BAR_HEIGHT_DP.equals(opt.id)) {
            mBottomBarHeightDp = parseIntOrDefault(chosen, 36);
            return;
        }
        if (MainHook.KEY_BOTTOM_BAR_OPACITY.equals(opt.id)) {
            mBottomBarOpacity = parseIntOrDefault(chosen, 40);
            return;
        }
        if (MainHook.KEY_BOTTOM_BAR_BLUR.equals(opt.id)) {
            mBottomBarBlur = parseIntOrDefault(chosen, 20);
            return;
        }
        if (MainHook.KEY_KEYBOARD_BOTTOM_PADDING_DP.equals(opt.id)) {
            mKeyboardBottomPaddingDp = parseIntOrDefault(chosen, 0);
            return;
        }
        if (chosen == null || HiddenConfigSpec.VALUE_DEFAULT.equals(chosen)) {
            mHiddenOverrides.remove(opt.id);
        } else {
            mHiddenOverrides.put(opt.id, chosen);
        }
    }

    private String exportOverridesJson() {
        JSONObject obj = new JSONObject();
        for (Map.Entry<String, String> e : mHiddenOverrides.entrySet()) {
            try {
                obj.put(e.getKey(), e.getValue());
            } catch (Throwable ignored) {
            }
        }
        return obj.toString();
    }

    private void importOverridesJson(String json) {
        mHiddenOverrides.clear();
        if (json == null || json.isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(json);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = obj.optString(k, HiddenConfigSpec.VALUE_DEFAULT);
                if (v != null && !v.isEmpty() && !HiddenConfigSpec.VALUE_DEFAULT.equals(v)
                        && HiddenConfigSpec.BY_ID.containsKey(k)) {
                    mHiddenOverrides.put(k, v);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("deprecation")
    static SharedPreferences openConfigPrefs(Context ctx) {
        try {
            return ctx.getSharedPreferences(LOCAL_UI_PREF, Context.MODE_WORLD_READABLE);
        } catch (SecurityException ignored) {
            return ctx.getSharedPreferences(LOCAL_UI_PREF, Context.MODE_PRIVATE);
        }
    }

    private void triggerRestartScopedApps(TextView btn) {
        HyperUi.restartScopedApps(this, btn, this::persistAndPush, () -> {
            if (mStatusBadge != null) {
                mStatusBadge.postDelayed(this::sendQuery, 900L);
            }
        });
    }

    private void loadLocalCache() {
        SharedPreferences sp = openConfigPrefs(this);
        mEnDirect = sp.getBoolean(MainHook.KEY_EN_DIRECT, true);
        mCnToEnRaw = sp.getBoolean(MainHook.KEY_CN_TO_EN_RAW, true);
        mNum1234ToSwitchIme = sp.getBoolean(MainHook.KEY_NUM1234_TO_SWITCH_IME, true);
        mSwitchImeUsePicker = sp.getBoolean(MainHook.KEY_SWITCH_IME_PICKER, false);
        mShrinkTopBarCn = sp.getBoolean(MainHook.KEY_SHRINK_TOPBAR_CN, true);
        mTopBarScalePercent = sp.getInt(MainHook.KEY_TOPBAR_SCALE_PERCENT, 80);
        mCompactBottomBar = sp.getBoolean(MainHook.KEY_COMPACT_BOTTOM_BAR, false);
        mBottomBarHeightDp = sp.getInt(MainHook.KEY_BOTTOM_BAR_HEIGHT_DP, 36);
        mBottomBarGlass = sp.getBoolean(MainHook.KEY_BOTTOM_BAR_GLASS, false);
        mBottomBarOpacity = sp.getInt(MainHook.KEY_BOTTOM_BAR_OPACITY, 40);
        mBottomBarBlur = sp.getInt(MainHook.KEY_BOTTOM_BAR_BLUR, 20);
        mKeyboardBottomPaddingDp = sp.getInt(MainHook.KEY_KEYBOARD_BOTTOM_PADDING_DP, 0);
        mSwipeDismissTopBar = sp.getBoolean(MainHook.KEY_SWIPE_DISMISS_TOPBAR, true);
        mGboardRelayEnable = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE, false);
        mGboardRelayMic = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_MIC, true);
        mGboardRelayHyperBar = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_HYPER_BAR, true);
        mGboardRelaySpaceLongPress = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_SPACE_LONGPRESS, true);
        mGboardRelaySpaceHoldMs = SpacebarVoiceGesture.clampHoldMs(sp.getInt(
                MainHook.KEY_GBOARD_VOICE_SPACE_HOLD_MS, SpacebarVoiceGesture.DEFAULT_HOLD_MS));
        mGboardRelayAutoReturn = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_AUTO_RETURN, true);
        importOverridesJson(sp.getString(MainHook.KEY_HIDDEN_OVERRIDES_JSON, "{}"));
    }

    private void saveLocalCache() {
        SharedPreferences sp = openConfigPrefs(this);
        long prevRev = sp.getLong(ConfigProvider.KEY_CONFIG_REV, 0L);
        long nextRev = Math.max(System.currentTimeMillis(), prevRev + 1L);
        sp.edit()
                .putLong(ConfigProvider.KEY_CONFIG_REV, nextRev)
                .putBoolean(MainHook.KEY_EN_DIRECT, mEnDirect)
                .putBoolean(MainHook.KEY_CN_TO_EN_RAW, mCnToEnRaw)
                .putBoolean(MainHook.KEY_NUM1234_TO_SWITCH_IME, mNum1234ToSwitchIme)
                .putBoolean(MainHook.KEY_SWITCH_IME_PICKER, mSwitchImeUsePicker)
                .putBoolean(MainHook.KEY_SHRINK_TOPBAR_CN, mShrinkTopBarCn)
                .putInt(MainHook.KEY_TOPBAR_SCALE_PERCENT, mTopBarScalePercent)
                .putBoolean(MainHook.KEY_COMPACT_BOTTOM_BAR, mCompactBottomBar)
                .putInt(MainHook.KEY_BOTTOM_BAR_HEIGHT_DP, mBottomBarHeightDp)
                .putBoolean(MainHook.KEY_BOTTOM_BAR_GLASS, mBottomBarGlass)
                .putInt(MainHook.KEY_BOTTOM_BAR_OPACITY, mBottomBarOpacity)
                .putInt(MainHook.KEY_BOTTOM_BAR_BLUR, mBottomBarBlur)
                .putInt(MainHook.KEY_KEYBOARD_BOTTOM_PADDING_DP, mKeyboardBottomPaddingDp)
                .putBoolean(MainHook.KEY_SWIPE_DISMISS_TOPBAR, mSwipeDismissTopBar)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE, mGboardRelayEnable)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_MIC, mGboardRelayMic)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_HYPER_BAR, mGboardRelayHyperBar)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_SPACE_LONGPRESS, mGboardRelaySpaceLongPress)
                .putInt(MainHook.KEY_GBOARD_VOICE_SPACE_HOLD_MS, mGboardRelaySpaceHoldMs)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_AUTO_RETURN, mGboardRelayAutoReturn)
                .putString(MainHook.KEY_HIDDEN_OVERRIDES_JSON, exportOverridesJson())
                .commit();
    }

    private String nextNonce() {
        mLastQueryNonce = Long.toHexString(System.nanoTime()) + "-" + Integer.toHexString(hashCode());
        return mLastQueryNonce;
    }

    private void sendQuery() {
        Intent i = new Intent(MainHook.ACTION_QUERY_STATE);
        i.setPackage(MainHook.TARGET_PKG);
        i.putExtra("query_nonce", nextNonce());
        sendBroadcast(i);
    }

    private void persistAndPush() {
        saveLocalCache();
        // 仅发送无负载通知广播，由豆包侧从权威 ConfigProvider 拉取配置，防止第三方伪造广播篡改设置
        Intent i = new Intent(MainHook.ACTION_SET_CONFIG);
        i.setPackage(MainHook.TARGET_PKG);
        i.putExtra("query_nonce", nextNonce());
        sendBroadcast(i);
    }

    private void applyRemoteState(Intent intent) {
        // 校验本次查询 nonce，拒绝外部伪造状态回包；且绝不用回包广播覆盖本地权威配置
        String respNonce = intent.getStringExtra("query_nonce");
        if (mLastQueryNonce.isEmpty() || !mLastQueryNonce.equals(respNonce)) {
            return;
        }
        mConnected = intent.getBooleanExtra("active", false);

        mTriggersInjected = intent.getBooleanExtra("triggers_injected", false);
        mOverlayOk = intent.getBooleanExtra("overlay_verified", false);
        mEnCount = intent.getIntExtra("en_direct_apply_count", 0);
        mCnCount = intent.getIntExtra("cn_to_en_commit_count", 0);
        mSwCount = intent.getIntExtra("switch_ime_count", 0);
        String tb = intent.getStringExtra("topbar_status");
        if (tb != null) mTopBarStatus = tb;
        String bb = intent.getStringExtra("bottombar_status");
        if (bb != null) mBottomBarStatus = bb;
        String gs = intent.getStringExtra("gesture_status");
        if (gs != null) mGestureStatus = gs;
        String hs = intent.getStringExtra("hidden_status");
        if (hs != null) mHiddenStatus = hs;
        String tr = intent.getStringExtra("trace");
        if (tr != null) mTrace = tr;

        if (mConnected) {
            mStatusBadge.setText("已生效");
            mStatusBadge.setTextColor(ui.green);
            mStatusBadge.setBackground(ui.rounded(ui.dark ? 0xFF132E1C : 0xFFE6F8ED, 0, 999));
        }
        renderTabs();
        renderCurrentPage();
    }
}
