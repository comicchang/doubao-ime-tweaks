package com.ooxxcc.doubaoime;

import android.app.Activity;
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

import com.ooxxcc.evaui.EvaUi;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 豆包输入法增强配置界面（Evangelion / NERV 指挥室风格，支持 ORIGINAL / MODERN / MONO 三套主题，
 * 6 分页 + 分组切角卡片 + 实时搜索 + 遥测面板 + 暗色切角弹窗）。
 */
public class ConfigActivity extends Activity {

    static final String LOCAL_UI_PREF = "doubao_tweaks_ui_cache";

    private EvaUi ui;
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
    private boolean mFoldableNativeSplit = true;

    // Gboard ↔ 豆包语音桥接
    private boolean mGboardRelayEnable = false;
    private boolean mGboardRelayMic = true;
    private boolean mGboardRelayHyperBar = true;
    private boolean mGboardDirectCommit = true;
    private boolean mGboardOrganizingHint = true;
    private boolean mGboardInProcess = false;
    private boolean mGboardRelaySpaceLongPress = true;
    private int mGboardRelaySpaceHoldMs = SpacebarVoiceGesture.DEFAULT_HOLD_MS;
    private boolean mGboardRelayAutoReturn = true;
    private String mSamiDid = "";
    private String mSamiIid = "";
    private String mSamiXttToken = "";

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
        ui = EvaUi.of(this);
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
        root.setFitsSystemWindows(true);

        // NERV 顶部 45° 警示条纹（全宽标志性视觉边界）
        root.addView(ui.hazardBar(5));

        // 顶部固定页眉（EVA 指挥室模式 / 标准简洁模式自适应）
        LinearLayout topArea = new LinearLayout(this);
        topArea.setOrientation(LinearLayout.VERTICAL);
        topArea.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));

        if (ui.isEva()) {
            LinearLayout telemetryRow = new LinearLayout(this);
            telemetryRow.setOrientation(LinearLayout.HORIZONTAL);
            telemetryRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView sysTag = ui.mono("MAGI-01 // IME.CTRL", 10f, ui.accent, true);
            telemetryRow.addView(sysTag, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView themeBtn = ui.chip(EvaUi.themeModeLabel(this), ui.surface, ui.text, ui.borderBright);
            themeBtn.setOnClickListener(v -> {
                EvaUi.cycleThemeMode(this);
                recreate();
            });
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.rightMargin = ui.dp(6);
            telemetryRow.addView(themeBtn, tlp);

            mRestartBtn = ui.chip("REBOOT", ui.accentSoft, ui.accent, ui.accent);
            mRestartBtn.setOnClickListener(v -> triggerRestartScopedApps(mRestartBtn));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.rightMargin = ui.dp(6);
            telemetryRow.addView(mRestartBtn, rlp);

            mStatusBadge = ui.chip("○ STANDBY", ui.redSoft, ui.red, ui.red);
            mStatusBadge.setOnClickListener(v -> {
                sendQuery();
                Toast.makeText(this, "正在同步豆包进程遥测…", Toast.LENGTH_SHORT).show();
            });
            telemetryRow.addView(mStatusBadge);
            topArea.addView(telemetryRow);

            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            header.setPadding(0, ui.dp(10), 0, ui.dp(2));

            View accentRail = new View(this);
            accentRail.setBackgroundColor(ui.accent);
            LinearLayout.LayoutParams railLp = new LinearLayout.LayoutParams(ui.dp(3), ui.dp(36));
            railLp.rightMargin = ui.dp(10);
            header.addView(accentRail, railLp);

            LinearLayout titleCol = new LinearLayout(this);
            titleCol.setOrientation(LinearLayout.VERTICAL);
            TextView mainTitle = ui.text("XDOUBAO.IME", 23, ui.text, true);
            if (Build.VERSION.SDK_INT >= 21) {
                mainTitle.setLetterSpacing(0.08f);
            }
            titleCol.addView(mainTitle);
            TextView sub = ui.mono("NERV INPUT SUBSYSTEM // 豆包增强 · 无头语音 · 全量隐藏配置", 10f, ui.muted, false);
            sub.setPadding(0, ui.dp(2), 0, 0);
            titleCol.addView(sub);
            header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            topArea.addView(header);
        } else {
            LinearLayout topBar = new LinearLayout(this);
            topBar.setOrientation(LinearLayout.HORIZONTAL);
            topBar.setGravity(Gravity.CENTER_VERTICAL);
            topBar.setPadding(0, ui.dp(4), 0, ui.dp(2));
            topBar.addView(ui.text("豆包输入法增强", 22, ui.text, true),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            mRestartBtn = ui.chip("重启生效", ui.accentSoft, ui.accent, ui.accent);
            mRestartBtn.setOnClickListener(v -> triggerRestartScopedApps(mRestartBtn));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.rightMargin = ui.dp(6);
            topBar.addView(mRestartBtn, rlp);

            mStatusBadge = ui.chip("待连接", ui.redSoft, ui.red, ui.red);
            mStatusBadge.setOnClickListener(v -> {
                sendQuery();
                Toast.makeText(this, "正在同步豆包进程状态…", Toast.LENGTH_SHORT).show();
            });
            topBar.addView(mStatusBadge);
            topArea.addView(topBar);

            TextView sub = ui.text("体验增强、Gboard 无头语音与全部隐藏配置", 12.5f, ui.muted, false);
            sub.setPadding(0, ui.dp(2), 0, ui.dp(2));
            topArea.addView(sub);
        }

        // 搜索框
        mSearchInput = new EditText(this);
        mSearchInput.setHint(ui.pick(
                "> SEARCH // 检索全部 " + HiddenConfigSpec.ALL_OPTIONS.size() + " 项配置（名称 / 键名 / 说明）",
                "搜索全部 " + HiddenConfigSpec.ALL_OPTIONS.size() + " 项配置（名称 / 键名 / 说明）"));
        mSearchInput.setHintTextColor(ui.muted);
        mSearchInput.setTextColor(ui.text);
        mSearchInput.setTextSize(ui.isEva() ? 12.5f : 13.5f);
        mSearchInput.setTypeface(ui.isEva() ? Typeface.MONOSPACE : Typeface.DEFAULT);
        mSearchInput.setSingleLine(true);
        mSearchInput.setBackground(ui.chamfer(ui.card, ui.border, 5));
        mSearchInput.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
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

        // 分隔轨（EVA 模式为双色细线，标准模式为 1px 淡分隔线）
        if (ui.isEva()) {
            root.addView(ui.headerRule(), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            View sep = new View(this);
            sep.setBackgroundColor(ui.divider);
            root.addView(sep, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1))));
        }

        // 主内容滚动区
        mContentScroll = new ScrollView(this);
        mContentScroll.setBackgroundColor(ui.bg);
        mContentContainer = new LinearLayout(this);
        mContentContainer.setOrientation(LinearLayout.VERTICAL);
        mContentContainer.setPadding(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(28));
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
            String label = ui.isEva()
                    ? ("0" + (i + 1) + " " + HiddenConfigSpec.PAGE_TITLES[i])
                    : HiddenConfigSpec.PAGE_TITLES[i];
            if (activeInPage > 0) {
                label = label + (ui.isEva() ? (" [" + activeInPage + "]") : (" (" + activeInPage + ")"));
            }
            boolean selected = (pageIdx == mCurrentPage && mSearchQuery.isEmpty());
            int bg = selected ? ui.accent : ui.card;
            int fg = selected ? ui.textOnAccent : ui.muted;
            int stroke = selected ? ui.accent : ui.border;
            TextView tab = ui.chip(label, bg, fg, stroke);
            tab.setTextSize(ui.isEva() ? 11.5f : 12.5f);
            tab.setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7));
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
            lp.rightMargin = ui.dp(7);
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
        ui.resetSectionCounter();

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

        // 在首页底部提供「界面风格」切换卡片（标准界面 ↔ EVA 主题）
        if (mCurrentPage == HiddenConfigSpec.PAGE_CORE) {
            ui.addAppearanceSection(this, mContentContainer);
        }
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
        LinearLayout card = ui.card(ui.accent);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = ui.dp(8);
        TextView tag = ui.mono(
                ui.pick("BRIEFING // SECTOR 0" + (page + 1), "本页说明"),
                ui.isEva() ? 9.5f : 12.5f, ui.accent, true);
        tag.setPadding(0, ui.dp(4), 0, ui.dp(3));
        card.addView(tag);
        TextView tv = ui.text(tip, 12f, ui.muted, false);
        tv.setPadding(0, 0, 0, ui.dp(6));
        card.addView(tv);
        mContentContainer.addView(card, clp);
    }

    /** 「语音与 AI」页顶部的 Gboard 原生界面 + 豆包无头语音引擎接入卡片。 */
    private void renderGboardRelayCard() {
        mContentContainer.addView(ui.sectionHeader(
                ui.pick("GBOARD 无头语音引擎", "Gboard 豆包语音引擎"), "HEADLESS.ASR"));
        LinearLayout card = ui.card(ui.green);

        boolean samiBundled = StandaloneSamiBridge.resolveNativeLibDir(this, getApplicationInfo().sourceDir) != null;

        TextView modeTag = ui.mono(
                samiBundled
                        ? ui.pick("ENGINE // 进程内独立 SAMICore 就绪", "进程内独立 SAMICore 就绪")
                        : ui.pick("ENGINE // 跨进程无头豆包语音模式", "跨进程无头豆包语音模式"),
                ui.isEva() ? 9.5f : 12.5f, samiBundled ? ui.green : ui.accent, true);
        modeTag.setPadding(0, ui.dp(6), 0, ui.dp(2));
        card.addView(modeTag);

        String modeHint = samiBundled
                ? "当前 APK 已内置独立 SAMICore 引擎（Gboard 进程内直跑，零冻结、零跨进程，导入 DID 后可直接卸载豆包输入法）。"
                : "当前为轻量开源构建（跨进程唤醒豆包模式）。在 HyperOS/MIUI 上需点下方 UNFREEZE 放行防冻结与关联自启动，或运行 scripts/extract_sami_local.sh 打包独立内核。";
        TextView hint = ui.text(
                "100% 保留 Gboard 原生界面、动画与空格滑动光标，不切输入法、不在键盘之间跳来跳去。"
                        + modeHint,
                11.5f, ui.muted, false);
        hint.setPadding(0, ui.dp(4), 0, ui.dp(8));
        card.addView(hint);
        card.addView(ui.divider());

        card.addView(gboardRelayRow("ASR", ui.green,
                "启用 Gboard + 豆包无头语音引擎",
                "开启后接管 Gboard 底层 SpeechRecognitionFacilitator，保留全部原生按键与 UI。",
                mGboardRelayEnable, MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE));
        card.addView(ui.divider());
        card.addView(gboardRelayRow("PROC", ui.red,
                "进程内直跑引擎（开发中，易崩）",
                "默认关闭：TTNet 传输引擎移植未完成，开启后进程内引擎会崩溃。稳定形态为豆包进程引擎。",
                mGboardInProcess, MainHook.KEY_GBOARD_VOICE_IN_PROCESS));
        card.addView(ui.divider());
        card.addView(gboardRelayRow("ORG", ui.yellow,
                "整理中…状态提示",
                "AI 润色期间候选区实时显示整理进度与中间稿。",
                mGboardOrganizingHint, MainHook.KEY_GBOARD_VOICE_ORGANIZING_HINT));
        card.addView(ui.divider());

        // 独立内核 DID 导入行
        LinearLayout didRow = new LinearLayout(this);
        didRow.setOrientation(LinearLayout.HORIZONTAL);
        didRow.setGravity(Gravity.CENTER_VERTICAL);
        didRow.setPadding(0, ui.dp(10), 0, ui.dp(10));

        LinearLayout didCol = new LinearLayout(this);
        didCol.setOrientation(LinearLayout.VERTICAL);
        String engineTag = samiBundled ? "独立内核就绪（免豆包）" : "未打包独立 .so（跨进程模式）";
        didCol.addView(ui.text("独立 SAMI 引擎与设备 DID · " + engineTag, 13.5f,
                samiBundled ? ui.green : ui.text, true));
        String didPreview = (mSamiDid != null && mSamiDid.length() >= 8)
                ? ("已保存 DID: " + mSamiDid.substring(0, 4) + "****" + mSamiDid.substring(mSamiDid.length() - 4) + "（可直接卸载豆包）")
                : "尚未导入豆包设备 DID（免登录即可云端识别与 AI 润色，点右侧一键提取）";
        TextView didDesc = ui.text(didPreview, 11f, ui.muted, false);
        didDesc.setPadding(0, ui.dp(2), 0, 0);
        didCol.addView(didDesc);
        didRow.addView(didCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView importBtn = ui.chip(ui.pick("IMPORT DID", "导入 DID"), ui.greenSoft, ui.green, ui.green);
        LinearLayout.LayoutParams idlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        idlp.leftMargin = ui.dp(8);
        importBtn.setOnClickListener(v -> triggerImportSamiDid(importBtn));
        didRow.addView(importBtn, idlp);
        card.addView(didRow);
        card.addView(ui.divider());

        LinearLayout bgRow = new LinearLayout(this);
        bgRow.setOrientation(LinearLayout.HORIZONTAL);
        bgRow.setGravity(Gravity.CENTER_VERTICAL);
        bgRow.setPadding(0, ui.dp(10), 0, ui.dp(10));

        LinearLayout bgCol = new LinearLayout(this);
        bgCol.setOrientation(LinearLayout.VERTICAL);
        bgCol.addView(ui.text("解除豆包后台冻结与关联拦截（跨进程兜底用）", 13.5f, ui.text, true));
        TextView bgDesc = ui.text(
                "一键放行 PowerKeeper 无限制 + Doze 白名单 + MIUI 自启动/关联启动（10008/10053）",
                11f, ui.muted, false);
        bgDesc.setPadding(0, ui.dp(2), 0, 0);
        bgCol.addView(bgDesc);
        bgRow.addView(bgCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView unfreezeBtn = ui.chip(ui.pick("UNFREEZE", "解除冻结"), ui.accentSoft, ui.accent, ui.accent);
        LinearLayout.LayoutParams uflp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uflp.leftMargin = ui.dp(8);
        unfreezeBtn.setOnClickListener(v -> triggerUnfreezeDoubao(unfreezeBtn));
        bgRow.addView(unfreezeBtn, uflp);
        card.addView(bgRow);

        mContentContainer.addView(card);
    }

    private void triggerImportSamiDid(final TextView btn) {
        btn.setEnabled(false);
        btn.setText("READING...");
        new Thread(() -> {
            String did = "";
            String iid = "";
            try {
                String cmd = "cat /data/user/0/" + MainHook.TARGET_PKG + "/shared_prefs/applog_stats.xml 2>/dev/null";
                Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
                java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(p.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                p.waitFor();
                String xml = sb.toString();
                did = extractXmlStringValue(xml, "device_id");
                iid = extractXmlStringValue(xml, "install_id");
            } catch (Throwable ignored) {
            }
            final String foundDid = did;
            final String foundIid = (iid != null && !iid.isEmpty()) ? iid : did;
            runOnUiThread(() -> {
                btn.setEnabled(true);
                btn.setText("IMPORT DID");
                if (foundDid != null && !foundDid.isEmpty()) {
                    mSamiDid = foundDid;
                    mSamiIid = foundIid;
                    persistAndPush();
                    renderCurrentPage();
                    Toast.makeText(this, "已导入豆包设备 DID/IID，重启 Gboard 后即可免豆包独立运行", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "未读取到豆包 applog_stats.xml（需 Root 且豆包已初始化过一次）", Toast.LENGTH_LONG).show();
                }
            });
        }, "import-sami-did").start();
    }

    private static String extractXmlStringValue(String xml, String key) {
        if (xml == null || key == null) return "";
        String needle = "name=\"" + key + "\">";
        int idx = xml.indexOf(needle);
        if (idx < 0) return "";
        int start = idx + needle.length();
        int end = xml.indexOf('<', start);
        if (end <= start) return "";
        return xml.substring(start, end).trim();
    }

    private void triggerUnfreezeDoubao(final TextView btn) {
        btn.setEnabled(false);
        btn.setText("APPLYING...");
        new Thread(() -> {
            boolean ok = false;
            try {
                String cmd = "content update --uri content://com.miui.powerkeeper.configure/userTable"
                        + " --where \"pkgName='" + MainHook.TARGET_PKG + "'\" --bind bgControl:s:noRestrict;"
                        + " dumpsys deviceidle whitelist +" + MainHook.TARGET_PKG + ";"
                        + " appops set " + MainHook.TARGET_PKG + " 10008 allow;"
                        + " appops set " + MainHook.TARGET_PKG + " 10053 allow";
                Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
                ok = (p.waitFor() == 0);
            } catch (Throwable ignored) {
            }
            final boolean success = ok;
            runOnUiThread(() -> {
                btn.setEnabled(true);
                btn.setText(success ? "NO_RESTRICT" : "UNFREEZE");
                if (success) {
                    Toast.makeText(this, "已放行豆包无限制省电、Doze 白名单及自启动/关联启动", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "未获取 Root，请在系统应用信息中将豆包省电策略手动设为「无限制」并允许关联启动", Toast.LENGTH_LONG).show();
                    try {
                        Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + MainHook.TARGET_PKG));
                        startActivity(i);
                    } catch (Throwable ignored) {
                    }
                }
            });
        }, "unfreeze-doubao").start();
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
        else if (MainHook.KEY_GBOARD_VOICE_DIRECT_COMMIT.equals(key)) mGboardDirectCommit = v;
        else if (MainHook.KEY_GBOARD_VOICE_ORGANIZING_HINT.equals(key)) mGboardOrganizingHint = v;
        else if (MainHook.KEY_GBOARD_VOICE_IN_PROCESS.equals(key)) mGboardInProcess = v;
    }

    private void renderPrivacyPresetBar() {
        LinearLayout card = ui.card(ui.red);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = ui.dp(10);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, ui.dp(8), 0, ui.dp(8));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        if (ui.isEva()) {
            col.addView(ui.mono("COUNTERMEASURE // TELEMETRY SILENCE", 9.5f, ui.red, true));
        }
        TextView t = ui.text("一键静音后台遥测上报", 14, ui.text, true);
        t.setPadding(0, ui.dp(2), 0, 0);
        col.addView(t);
        TextView desc = ui.text("一键强制关闭：体验改进、绘制路径、FPS、刷新率、进程退出、目录体积与在线日志共 7 项上报", 11.5f, ui.muted, false);
        desc.setPadding(0, ui.dp(2), 0, 0);
        col.addView(desc);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btn = ui.chip(ui.pick("SILENCE 7", "一键关闭"), ui.redSoft, ui.red, ui.red);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = ui.dp(8);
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
        row.addView(btn, blp);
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
        mContentContainer.addView(ui.sectionHeader("检索命中",
                ui.pick("[" + hits.size() + " HITS]", hits.size() + " 项")));
        if (hits.isEmpty()) {
            LinearLayout card = ui.card();
            TextView empty = ui.mono(
                    ui.pick("NO MATCH // 未找到「" + query + "」相关配置项", "未找到「" + query + "」相关配置项"),
                    12f, ui.muted, false);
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
            List<HiddenConfigSpec.Option> list = entry.getValue();
            String countTag = ui.isEva()
                    ? ("[" + (list.size() < 10 ? "0" : "") + list.size() + "]")
                    : (list.size() + " 项");
            mContentContainer.addView(ui.sectionHeader(entry.getKey(), countTag));
            LinearLayout card = ui.card();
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
                    Toast.makeText(this, "已保存，点右上角「REBOOT」立即生效", Toast.LENGTH_SHORT).show();
                }
            });
            return ui.switchRow(opt.badge, opt.badgeColor, opt.title, opt.detailDesc, sw);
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

        TextView badge = ui.badgeBox(opt.badge, ui.mapSemanticColor(opt.badgeColor));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ui.dp(30), ui.dp(26));
        blp.rightMargin = ui.dp(10);
        topRow.addView(badge, blp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(ui.text(opt.title, 14.5f, ui.text, true));
        TextView meta = ui.mono(opt.sourceSummary(), 10f, ui.muted, false);
        meta.setPadding(0, ui.dp(2), 0, 0);
        titleCol.addView(meta);
        topRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        int pillBg;
        int pillFg;
        int pillStroke;
        if (!overridden) {
            pillBg = ui.surface;
            pillFg = ui.muted;
            pillStroke = ui.border;
        } else if ("true".equals(curVal)) {
            pillBg = ui.greenSoft;
            pillFg = ui.green;
            pillStroke = ui.green;
        } else if ("false".equals(curVal)) {
            pillBg = ui.redSoft;
            pillFg = ui.red;
            pillStroke = ui.red;
        } else {
            pillBg = ui.accentSoft;
            pillFg = ui.accent;
            pillStroke = ui.accent;
        }
        String shortLabel = overridden ? valueLabel : ui.pick("DEFAULT", "默认");
        TextView valPill = ui.chip(shortLabel, pillBg, pillFg, pillStroke);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = ui.dp(8);
        topRow.addView(valPill, vlp);
        wrapper.addView(topRow);

        // 详尽行为解释
        String descText = opt.detailDesc + "\n默认：" + opt.defaultDesc + " · 点击切换合法档位";
        TextView desc = ui.text(descText, 11.5f, ui.muted, false);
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
        ui.showChoiceDialog(
                this,
                opt.badge,
                opt.title,
                opt.sourceSummary() + " · 原厂默认：" + opt.defaultDesc,
                opt.choiceLabels,
                checkedIdx,
                which -> {
                    String chosen = opt.choiceValues[which];
                    applyChoiceValue(opt, chosen);
                    persistAndPush();
                    renderTabs();
                    renderCurrentPage();
                    if (opt.needRestart && !HiddenConfigSpec.VALUE_DEFAULT.equals(chosen)) {
                        Toast.makeText(this, "已保存，点右上角「REBOOT」即可生效", Toast.LENGTH_SHORT).show();
                    }
                });
    }

    private void renderStatusPage() {
        // 外观设置（状态页同样支持随时切换标准界面 ↔ EVA 主题）
        ui.addAppearanceSection(this, mContentContainer);

        // 顶部 2×2 指标概览
        mContentContainer.addView(ui.sectionHeader(ui.pick("系统遥测概览", "运行状态概览"), "TELEMETRY"));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tileLpL = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tileLpL.rightMargin = ui.dp(8);
        LinearLayout.LayoutParams tileLpR = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);

        row1.addView(ui.telemetryTile(
                ui.pick("SYNC LINK", "连接状态"),
                mConnected ? ui.pick("ONLINE", "已连接") : ui.pick("STANDBY", "待连接"),
                mConnected ? ui.green : ui.red,
                mConnected ? "豆包主进程已连接" : "弹起键盘后点刷新"), tileLpL);
        row1.addView(ui.telemetryTile(
                ui.pick("EN DIRECT", "英文直出"),
                mTriggersInjected ? ("52 / " + mEnCount) : (ui.pick("OFF", "关闭") + " / " + mEnCount),
                mTriggersInjected ? ui.accent : ui.muted,
                "中切英拦截 " + mCnCount + " 次"), tileLpR);
        mContentContainer.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = ui.dp(8);
        row2.addView(ui.telemetryTile(
                ui.pick("TOPBAR SCALE", "顶栏比例"),
                mShrinkTopBarCn ? (mTopBarScalePercent + "%") : "100%",
                mShrinkTopBarCn ? ui.yellow : ui.muted,
                "1234 切换 " + mSwCount + " 次"), tileLpL);
        row2.addView(ui.telemetryTile(
                ui.pick("OVERRIDES", "已覆写配置"),
                ui.isEva()
                        ? String.format(Locale.US, "%02d ACTIVE", mHiddenOverrides.size())
                        : (mHiddenOverrides.size() + " 项"),
                mHiddenOverrides.isEmpty() ? ui.muted : ui.accent,
                "Gboard 语音: " + (mGboardRelayEnable ? "开" : "关")), tileLpR);
        mContentContainer.addView(row2, r2lp);

        // 实时状态明细卡片
        mContentContainer.addView(ui.sectionHeader(ui.pick("子系统运行报告", "模块运行报告"), "SUBSYSTEMS"));
        LinearLayout statusCard = ui.card(mConnected ? ui.green : ui.red);
        TextView statusBody = ui.mono(
                "LINK     : " + (mConnected ? "ACTIVE (com.bytedance.android.doubaoime)" : "STANDBY") + "\n"
                        + "OVERLAY  : " + (mOverlayOk ? "VERIFIED" : "PENDING") + "\n"
                        + "TOPBAR   : " + mTopBarStatus + "\n"
                        + "BOTTOM   : " + mBottomBarStatus + "\n"
                        + "GESTURE  : " + mGestureStatus + "\n"
                        + "HIDDEN   : " + mHiddenStatus,
                11f, ui.text, false);
        statusBody.setPadding(0, ui.dp(8), 0, ui.dp(10));
        statusCard.addView(statusBody);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, ui.dp(2), 0, ui.dp(8));

        TextView refreshBtn = ui.chip(ui.pick("SYNC", "刷新"), ui.accentSoft, ui.accent, ui.accent);
        refreshBtn.setOnClickListener(v -> sendQuery());
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.rightMargin = ui.dp(8);
        btnRow.addView(refreshBtn, lp1);

        TextView pushBtn = ui.chip(ui.pick("PUSH CFG", "推送配置"), ui.surface, ui.text, ui.borderBright);
        pushBtn.setOnClickListener(v -> {
            persistAndPush();
            Toast.makeText(this, "已重新推送全量配置到豆包进程", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.rightMargin = ui.dp(8);
        btnRow.addView(pushBtn, lp2);

        TextView restartStatusBtn = ui.chip(ui.pick("REBOOT", "重启"), ui.accentSoft, ui.accent, ui.accent);
        restartStatusBtn.setOnClickListener(v -> triggerRestartScopedApps(restartStatusBtn));
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp3.rightMargin = ui.dp(8);
        btnRow.addView(restartStatusBtn, lp3);

        TextView resetBtn = ui.chip(ui.pick("PURGE", "重置"), ui.redSoft, ui.red, ui.red);
        resetBtn.setOnClickListener(v -> ui.showConfirmDialog(
                this,
                "PURGE",
                "重置全部隐藏配置",
                "将所有引擎/本地/云控/隐私/调试隐藏配置恢复为「跟随默认」（保留第 1 页核心增强开关），确认继续？",
                ui.pick("EXECUTE // 确认重置", "确认重置"),
                true,
                () -> {
                    mHiddenOverrides.clear();
                    persistAndPush();
                    renderTabs();
                    renderCurrentPage();
                    Toast.makeText(this, "已清空所有隐藏项覆写", Toast.LENGTH_SHORT).show();
                }));
        btnRow.addView(resetBtn);
        statusCard.addView(btnRow);
        mContentContainer.addView(statusCard);

        // 已覆写清单卡片
        mContentContainer.addView(ui.sectionHeader("当前已覆写的隐藏配置",
                ui.pick("[" + mHiddenOverrides.size() + "]", mHiddenOverrides.size() + " 项")));
        LinearLayout ovCard = ui.card();
        if (mHiddenOverrides.isEmpty()) {
            TextView empty = ui.mono(
                    ui.pick("CLEAN // 当前未覆写任何隐藏项，全部按原厂默认运行。", "当前未覆写任何隐藏项，全部按原厂默认运行。"),
                    11.5f, ui.muted, false);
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
        mContentContainer.addView(ui.sectionHeader("实时日志流", "TRACE.LOG"));
        LinearLayout diagCard = ui.card();
        TextView traceTv = ui.mono(
                (mTrace == null || mTrace.isEmpty()) ? ui.pick("// 暂无运行日志", "暂无运行日志") : mTrace,
                10.5f, ui.muted, false);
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
        if (MainHook.KEY_FOLDABLE_NATIVE_SPLIT.equals(id)) return mFoldableNativeSplit;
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
        else if (MainHook.KEY_FOLDABLE_NATIVE_SPLIT.equals(id)) mFoldableNativeSplit = v;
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
        mFoldableNativeSplit = sp.getBoolean(MainHook.KEY_FOLDABLE_NATIVE_SPLIT, true);
        mGboardRelayEnable = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE, false);
        mGboardRelayMic = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_MIC, true);
        mGboardRelayHyperBar = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_HYPER_BAR, true);
        mGboardRelaySpaceLongPress = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_SPACE_LONGPRESS, true);
        mGboardRelaySpaceHoldMs = SpacebarVoiceGesture.clampHoldMs(sp.getInt(
                MainHook.KEY_GBOARD_VOICE_SPACE_HOLD_MS, SpacebarVoiceGesture.DEFAULT_HOLD_MS));
        mGboardRelayAutoReturn = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_AUTO_RETURN, true);
        mGboardDirectCommit = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_DIRECT_COMMIT, true);
        mGboardOrganizingHint = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_ORGANIZING_HINT, true);
        mGboardInProcess = sp.getBoolean(MainHook.KEY_GBOARD_VOICE_IN_PROCESS, false);
        mSamiDid = sp.getString(MainHook.KEY_SAMI_DEVICE_ID, "");
        mSamiIid = sp.getString(MainHook.KEY_SAMI_INSTALL_ID, "");
        mSamiXttToken = sp.getString(MainHook.KEY_SAMI_X_TT_TOKEN, "");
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
                .putBoolean(MainHook.KEY_FOLDABLE_NATIVE_SPLIT, mFoldableNativeSplit)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_RELAY_ENABLE, mGboardRelayEnable)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_MIC, mGboardRelayMic)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_INTERCEPT_HYPER_BAR, mGboardRelayHyperBar)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_SPACE_LONGPRESS, mGboardRelaySpaceLongPress)
                .putInt(MainHook.KEY_GBOARD_VOICE_SPACE_HOLD_MS, mGboardRelaySpaceHoldMs)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_AUTO_RETURN, mGboardRelayAutoReturn)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_DIRECT_COMMIT, mGboardDirectCommit)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_ORGANIZING_HINT, mGboardOrganizingHint)
                .putBoolean(MainHook.KEY_GBOARD_VOICE_IN_PROCESS, mGboardInProcess)
                .putString(MainHook.KEY_SAMI_DEVICE_ID, mSamiDid != null ? mSamiDid : "")
                .putString(MainHook.KEY_SAMI_INSTALL_ID, mSamiIid != null ? mSamiIid : "")
                .putString(MainHook.KEY_SAMI_X_TT_TOKEN, mSamiXttToken != null ? mSamiXttToken : "")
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
        // 仅发送无负载通知广播，由豆包与 Gboard 侧从权威 ConfigProvider 拉取配置，防止第三方伪造广播篡改设置
        String nonce = nextNonce();
        Intent i = new Intent(MainHook.ACTION_SET_CONFIG);
        i.setPackage(MainHook.TARGET_PKG);
        i.putExtra("query_nonce", nonce);
        sendBroadcast(i);

        Intent g = new Intent(MainHook.ACTION_SET_CONFIG);
        g.setPackage(MainHook.GBOARD_PKG);
        g.putExtra("query_nonce", nonce);
        sendBroadcast(g);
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
            mStatusBadge.setText(ui.pick("● ONLINE", "已连接"));
            mStatusBadge.setTextColor(ui.green);
            mStatusBadge.setBackground(ui.rounded(ui.greenSoft, ui.green, 999));
        }
        renderTabs();
        renderCurrentPage();
    }
}
