package com.ooxxcc.doubaoime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 豆包输入法 v1.5.9 全量增强与隐藏配置注册表（UI 与 Hook 共享的单一真源）。
 *
 * 所有键名、默认值与合法取值均基于实证反编译与 .so 审计确认，剔除了内部一次性引导标记、
 * 设备缓存与测试环境字段，仅保留合法且对输入行为/性能/隐私/调试有真实影响的配置项。
 */
public final class HiddenConfigSpec {

    public static final int PAGE_CORE = 0;
    public static final int PAGE_ENGINE = 1;
    public static final int PAGE_VOICE_AI = 2;
    public static final int PAGE_UI_PERF = 3;
    public static final int PAGE_PRIVACY_DEBUG = 4;
    public static final int PAGE_STATUS = 5;

    public static final String[] PAGE_TITLES = {
            "核心增强",
            "引擎候选",
            "语音 AI",
            "交互性能",
            "隐私调试",
            "状态管理"
    };

    /** 配置生效通道 */
    public enum SourceType {
        /** 模块内置行为增强 Hook */
        TWEAK("增强 Hook"),
        /** 豆包本地未开放或受限的 SettingsConfigNext 偏好键 */
        LOCAL_PREF("本地隐藏"),
        /** 豆包 C++ 底层 liboime-config.so 配置 JSON 键 */
        ENGINE_JSON("底层引擎"),
        /** 豆包云控 InputSettings$$Impl 结构化配置字段 */
        REMOTE_FIELD("云控覆写"),
        /** 豆包正式版调试门禁 Hook（突破 isProjectMode 限制） */
        GATE_HOOK("门禁解锁");

        public final String label;

        SourceType(String label) {
            this.label = label;
        }
    }

    /** 控件与合法值类型 */
    public enum ValueType {
        /** 核心增强直接开关（无“跟随默认”态） */
        DIRECT_BOOL,
        /** 三态布尔（跟随默认 / 强制开启 / 强制关闭） */
        TRISTATE_BOOL,
        /** 合法整数档位选择器（第 0 项为跟随默认） */
        ENUM_INT,
        /** 合法长整型档位选择器（第 0 项为跟随默认） */
        ENUM_LONG
    }

    public static final String VALUE_DEFAULT = "__DEFAULT__";

    public static final String KEY_EN_DIRECT = "english_direct_commit";
    public static final String KEY_CN_TO_EN_RAW = "cn_to_en_commit_raw";
    public static final String KEY_CN_NUM_RAW = "cn_num_commit_raw";
    public static final String KEY_NUM1234_TO_SWITCH_IME = "num1234_to_switch_ime";
    public static final String KEY_SWITCH_IME_PICKER = "switch_ime_use_picker";
    public static final String KEY_SHRINK_TOPBAR_CN = "shrink_topbar_in_chinese";
    public static final String KEY_TOPBAR_SCALE_PERCENT = "topbar_scale_percent";
    public static final String KEY_COMPACT_BOTTOM_BAR = "compact_bottom_bar";
    public static final String KEY_BOTTOM_BAR_HEIGHT_DP = "bottom_bar_height_dp";
    public static final String KEY_BOTTOM_BAR_GLASS = "bottom_bar_glass";
    public static final String KEY_BOTTOM_BAR_OPACITY = "bottom_bar_opacity";
    public static final String KEY_BOTTOM_BAR_BLUR = "bottom_bar_blur";
    public static final String KEY_KEYBOARD_BOTTOM_PADDING_DP = "keyboard_bottom_padding_dp";
    public static final String KEY_SWIPE_DISMISS_TOPBAR = "swipe_dismiss_topbar";
    public static final String KEY_FOLDABLE_NATIVE_SPLIT = "foldable_native_split";

    public static final class Option {
        public final String id;
        public final int page;
        public final String group;
        public final String badge;
        public final int badgeColor;
        public final String title;
        public final SourceType sourceType;
        /** 云控 getter 方法名（如 commonConfig / candidateConfig），非云控为 null */
        public final String remoteMethod;
        /** 底层真实键名（JSON / SharedPreferences / SerializedName） */
        public final String targetKey;
        /** 可选联动键（如同时写本地与云控/引擎键） */
        public final String extraKey;
        public final ValueType valueType;
        public final boolean directDefaultBool;
        public final String defaultDesc;
        public final String[] choiceLabels;
        public final String[] choiceValues;
        public final String detailDesc;
        public final boolean needRestart;

        public Option(
                String id,
                int page,
                String group,
                String badge,
                int badgeColor,
                String title,
                SourceType sourceType,
                String remoteMethod,
                String targetKey,
                String extraKey,
                ValueType valueType,
                boolean directDefaultBool,
                String defaultDesc,
                String[] choiceLabels,
                String[] choiceValues,
                String detailDesc,
                boolean needRestart) {
            this.id = id;
            this.page = page;
            this.group = group;
            this.badge = badge;
            this.badgeColor = badgeColor;
            this.title = title;
            this.sourceType = sourceType;
            this.remoteMethod = remoteMethod;
            this.targetKey = targetKey;
            this.extraKey = extraKey;
            this.valueType = valueType;
            this.directDefaultBool = directDefaultBool;
            this.defaultDesc = defaultDesc;
            this.choiceLabels = choiceLabels;
            this.choiceValues = choiceValues;
            this.detailDesc = detailDesc;
            this.needRestart = needRestart;
        }

        public String sourceSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append(sourceType.label);
            if (remoteMethod != null && !remoteMethod.isEmpty()) {
                sb.append(" · ").append(remoteMethod).append('.').append(targetKey);
            } else if (targetKey != null && !targetKey.isEmpty()) {
                sb.append(" · ").append(targetKey);
            }
            if (needRestart) {
                sb.append(" · 建议重启豆包");
            }
            return sb.toString();
        }

        public String labelForStoredValue(String raw) {
            if (raw == null || raw.isEmpty() || VALUE_DEFAULT.equals(raw)) {
                return "跟随默认 (" + defaultDesc + ")";
            }
            if (valueType == ValueType.TRISTATE_BOOL) {
                return "true".equals(raw) ? "强制开启" : "强制关闭";
            }
            if (choiceLabels != null && choiceValues != null) {
                for (int i = 0; i < choiceValues.length; i++) {
                    if (raw.equals(choiceValues[i])) {
                        return choiceLabels[i];
                    }
                }
            }
            return raw;
        }
    }

    private static final int C_BLUE = 0xFF2563EB;
    private static final int C_GREEN = 0xFF16A34A;
    private static final int C_AMBER = 0xFFD97706;
    private static final int C_PURPLE = 0xFF7C3AED;
    private static final int C_TEAL = 0xFF0D9488;
    private static final int C_RED = 0xFFDC2626;
    private static final int C_SLATE = 0xFF64748B;

    public static final List<Option> ALL_OPTIONS;
    public static final Map<String, Option> BY_ID;

    static {
        List<Option> list = new ArrayList<>();

        // =====================================================================
        // 第 1 页：核心增强（输入行为 + 顶部栏改造）
        // =====================================================================
        list.add(directBool(
                KEY_EN_DIRECT, PAGE_CORE, "输入体验增强", "EN", C_BLUE,
                "英文键盘直接上屏", true,
                "英文 26 键敲下任意字母直接上屏，不进入拼写检查/下划线候选状态，无需按空格或回车确认。原理是向豆包原生 EnglishDirectInput 注入 52 个大小写英文字母触发集，不影响中文拼音模式。",
                false));

        list.add(directBool(
                KEY_CN_TO_EN_RAW, PAGE_CORE, "输入体验增强", "中/E", C_GREEN,
                "中切英直接上屏原字母", true,
                "中文输入拼音字母后点击中/英切换，直接把已输入的原始字母上屏并清空候选栏（如输入 a 后切英文再打 bc，输出 abc 而不是 啊bc）。",
                false));

        list.add(directBool(
                KEY_CN_NUM_RAW, PAGE_CORE, "输入体验增强", "中/123", C_GREEN,
                "拼音+数字直接上屏原字母", true,
                "中文拼音打了一半（如 x）直接按数字（顶行数字键 / 字母键上滑数字 / 切 123 数字面板），把未上屏的原始拼音字母与数字一起上屏（x256 输出 x256），不再先按首候选汉字上屏变成 汉256。不影响候选点选、空格/回车确认与中切英逻辑。",
                false));

        list.add(directBool(
                KEY_NUM1234_TO_SWITCH_IME, PAGE_CORE, "输入体验增强", "IME", C_AMBER,
                "1234 键改为切换输入法", true,
                "将 26 键数字符号面板里的「1234」键替换为键盘切换图标，点击不再进入九宫格数字盘，而是切换系统输入法。图标覆盖需重启豆包生效，点击拦截实时生效。",
                true));

        list.add(directBool(
                KEY_SWITCH_IME_PICKER, PAGE_CORE, "输入体验增强", "列表", C_SLATE,
                "切换输入法改为弹出选择框", false,
                "关闭时点击切换图标直接一键切到下一个输入法（如豆包 ↔ Gboard）；开启时弹出系统输入法选择弹窗。",
                false));

        list.add(directBool(
                KEY_SHRINK_TOPBAR_CN, PAGE_CORE, "顶部工具栏与候选栏", "窄栏", C_TEAL,
                "缩小顶部栏与配套组件（中/英统一）", true,
                "在中/英/符号等所有键盘模式下，从 C++ 皮肤与 InputViewModel 同源按比例统一缩减顶部栏高度（默认减少 20%，即 80% 高度），并在父容器层对候选栏、工具栏、跨平台粘贴条与语音波形条等所有顶栏组件做等比缩小满宽重排。恒定高度无切换抖动、不拉伸按键且保留顶边呼吸留白。",
                true));

        list.add(enumInt(
                KEY_TOPBAR_SCALE_PERCENT, PAGE_CORE, "顶部工具栏与候选栏", "比例", C_TEAL,
                "顶部栏高度比例", SourceType.TWEAK, null, KEY_TOPBAR_SCALE_PERCENT, null,
                "80%（减少 20%）",
                new String[]{"默认 80%（高度减少 20%）", "70%（极窄，减少 30%）", "75%（紧凑，减少 25%）", "80%（推荐，减少 20%）", "85%（微缩，减少 15%）", "90%（轻缩，减少 10%）", "95%（略缩，减少 5%）"},
                new String[]{VALUE_DEFAULT, "70", "75", "80", "85", "90", "95"},
                "控制顶部栏与 C++ 皮肤顶部留白、内部所有顶栏组件的同步等比缩放系数。默认 80%（竖屏 57dp→45.6dp、输入框拼音模式 51dp→40.8dp）。需开启上方「缩小顶部栏与配套组件」。",
                true));

        list.add(directBool(
                KEY_COMPACT_BOTTOM_BAR, PAGE_CORE, "HyperOS 底栏与手势（借鉴 XGboard）", "底栏", C_PURPLE,
                "压缩 HyperOS 全面屏底部栏", false,
                "将小米全面屏底部增强栏（切换键盘 / 剪贴板）从原厂 55dp 压缩至设定高度（默认 36dp），保留双按钮并将光标滑动条上移 12dp 避开底部手势条；默认关闭以保留原厂底栏留白，开启或关闭均实时生效无需重启。",
                false));

        list.add(enumInt(
                KEY_BOTTOM_BAR_HEIGHT_DP, PAGE_CORE, "HyperOS 底栏与手势（借鉴 XGboard）", "高度", C_PURPLE,
                "全面屏底部栏目标高度", SourceType.TWEAK, null, KEY_BOTTOM_BAR_HEIGHT_DP, null,
                "36dp（推荐紧凑）",
                new String[]{"默认 36dp（推荐紧凑）", "32dp（极窄）", "36dp（推荐）", "40dp（适中）", "44dp（微缩）"},
                new String[]{VALUE_DEFAULT, "32", "36", "40", "44"},
                "设置 HyperOS 全面屏底栏压缩后的目标高度（原厂为 55dp）。实时生效，无需重启豆包。",
                false));

        list.add(directBool(
                KEY_BOTTOM_BAR_GLASS, PAGE_CORE, "HyperOS 底栏与手势（借鉴 XGboard）", "玻璃", C_BLUE,
                "底部栏 HyperOS 原生毛玻璃", false,
                "使用系统 BackgroundBlurDrawable 为全面屏底栏叠加实时模糊与可调透明度；当剪贴板或切换器弹窗覆盖底栏时自动暂切回原厂不透明纯色防止穿帮。实时生效。",
                false));

        list.add(enumInt(
                KEY_BOTTOM_BAR_OPACITY, PAGE_CORE, "HyperOS 底栏与手势（借鉴 XGboard）", "透明", C_BLUE,
                "底部栏毛玻璃透明度", SourceType.TWEAK, null, KEY_BOTTOM_BAR_OPACITY, null,
                "40%（透度适中）",
                new String[]{"默认 40%（透度适中）", "20%（偏实）", "30%（轻透）", "40%（推荐）", "55%（通透）", "70%（高透）"},
                new String[]{VALUE_DEFAULT, "20", "30", "40", "55", "70"},
                "数值越大底栏越通透（与 XGboard 透明度语义一致），需先开启上方「底部栏 HyperOS 原生毛玻璃」。实时生效。",
                false));

        list.add(enumInt(
                KEY_BOTTOM_BAR_BLUR, PAGE_CORE, "HyperOS 底栏与手势（借鉴 XGboard）", "模糊", C_BLUE,
                "底部栏毛玻璃模糊半径", SourceType.TWEAK, null, KEY_BOTTOM_BAR_BLUR, null,
                "20（默认柔和）",
                new String[]{"默认 20（柔和）", "12（轻微）", "20（推荐）", "30（浓郁）", "40（强模糊）"},
                new String[]{VALUE_DEFAULT, "12", "20", "30", "40"},
                "控制 BackgroundBlurDrawable 的系统模糊半径，实时生效。",
                false));

        list.add(enumInt(
                KEY_KEYBOARD_BOTTOM_PADDING_DP, PAGE_CORE, "HyperOS 底栏与手势（借鉴 XGboard）", "抬高", C_GREEN,
                "键盘底部额外抬高", SourceType.TWEAK, null, KEY_KEYBOARD_BOTTOM_PADDING_DP, null,
                "0dp（原厂高度）",
                new String[]{"默认 0dp（原厂高度）", "6dp", "12dp", "18dp", "24dp", "32dp", "40dp", "48dp"},
                new String[]{VALUE_DEFAULT, "6", "12", "18", "24", "32", "40", "48"},
                "在键盘底部额外增加 0–48dp 留白以抬高打字区域；采用双 Tag 记录原厂基准，横竖屏/单手模式切换不漂移，弹起键盘即时生效无需重启。",
                false));

        list.add(directBool(
                KEY_SWIPE_DISMISS_TOPBAR, PAGE_CORE, "HyperOS 底栏与手势（借鉴 XGboard）", "下滑", C_AMBER,
                "顶部栏下滑收起键盘", true,
                "在顶部候选栏/工具栏区域单指快速向下滑动超过 36dp 时直接收起键盘（自动取消按钮误触，不影响候选词横向滑动）。实时生效，无需重启。",
                false));

        list.add(directBool(
                KEY_FOLDABLE_NATIVE_SPLIT, PAGE_CORE, "折叠屏大屏适配", "分体", C_BLUE,
                "折叠屏内屏解锁原生真分体键盘", true,
                "解锁豆包输入法内置 C++ 原生 26 键分体布局（含双 G/双 V/双空格与真实中缝）：仅在折叠屏展开内屏（短边 ≥ 580dp）竖屏时自动激活原生分体与大屏高度，外屏折叠态保持普通布局；工具栏内仍可随时切换合并/分体。",
                false));

        // =====================================================================
        // 第 2 页：引擎与候选（liboime-config + candidate_config + common_config）
        // =====================================================================
        list.add(tristate(
                "eng_enable_gpt2", PAGE_ENGINE, "底层输入引擎（liboime-config）", "GPT", C_BLUE,
                "本地 GPT2 候选词推荐", SourceType.ENGINE_JSON, null, "enable_gpt2", null,
                "开启",
                "豆包内置本地小参数 GPT2 语言模型，用于预测整句和上下文候选。关闭可降低端侧推理耗时与内存占用，候选回归传统统计词库排序。",
                false));

        list.add(tristate(
                "eng_enable_correct", PAGE_ENGINE, "底层输入引擎（liboime-config）", "纠错", C_BLUE,
                "拼音按键智能容错纠错", SourceType.REMOTE_FIELD, "commonConfig", "enable_correct", "enable_correct",
                "开启",
                "同时控制云控 common_config.enable_correct 与底层引擎 enable_correct。开启时会自动纠正相邻键误触（如把 w 纠成 e）；若觉得经常被改歪，强制关闭即可严格按实际按键出词。",
                false));

        list.add(enumInt(
                "rc_correct_gap_time_ms", PAGE_ENGINE, "底层输入引擎（liboime-config）", "间隔", C_BLUE,
                "纠错触发按键间隔阈值", SourceType.REMOTE_FIELD, "commonConfig", "correct_gap_time_ms", null,
                "50ms",
                new String[]{"跟随默认 (50ms)", "0ms（始终参与纠错）", "30ms（仅极快连打纠错）", "50ms（官方默认）", "80ms（放宽纠错间隔）", "120ms（积极纠错）"},
                new String[]{VALUE_DEFAULT, "0", "30", "50", "80", "120"},
                "仅当两次连续按键间隔落在阈值相关窗口内时触发误触纠错；打字快可适当调小减少误改，容易按偏可调大。",
                false));

        list.add(tristate(
                "eng_enable_smart_fuzzy", PAGE_ENGINE, "底层输入引擎（liboime-config）", "模糊", C_BLUE,
                "引擎自适应智能模糊音", SourceType.ENGINE_JSON, null, "enable_smart_fuzzy", null,
                "引擎默认",
                "C++ 引擎底层独立于手动 16 项模糊音列表的智能模糊音开关，开启后引擎会按发音习惯动态放宽易混淆声韵母匹配。",
                false));

        list.add(tristate(
                "eng_is_fullshape", PAGE_ENGINE, "底层输入引擎（liboime-config）", "全角", C_SLATE,
                "全角字符输出模式", SourceType.ENGINE_JSON, null, "is_fullshape", null,
                "关闭（半角）",
                "底层引擎全角/半角标志。强制开启后英文字母、数字与符号将按全角宽字符输出（仅特定排版场景需要，日常建议保持默认）。",
                false));

        list.add(tristate(
                "rc_fix_english_cursor_insert", PAGE_ENGINE, "底层输入引擎（liboime-config）", "光标", C_TEAL,
                "英文单词中间插字光标修复", SourceType.REMOTE_FIELD, "commonConfig", "is_fix_english_cursor_insert", null,
                "开启",
                "把光标点回已有英文单词中间继续打字时，修正引擎组词与光标偏移。遇到某些特殊编辑器光标异常时可切换排查。",
                false));

        list.add(tristate(
                "rc_fix_trailing_space_cursor", PAGE_ENGINE, "底层输入引擎（liboime-config）", "空格", C_TEAL,
                "尾随空格光标位置修复", SourceType.REMOTE_FIELD, "commonConfig", "is_fix_trailing_space_cursor", null,
                "开启",
                "英文自动补空格后修正部分 App（如 WPS/文档类）光标错位问题。",
                false));

        list.add(tristate(
                "rc_auto_space_delete_guide", PAGE_ENGINE, "底层输入引擎（liboime-config）", "引导", C_SLATE,
                "自动空格退格提示引导", SourceType.REMOTE_FIELD, "commonConfig", "enable_auto_space_delete_guide", null,
                "开启",
                "退格删除英文自动补出的空格时，是否允许弹出操作引导提示；关闭可减少多余气泡干扰。",
                false));

        list.add(tristate(
                "rc_opt_modify_pair_commit", PAGE_ENGINE, "底层输入引擎（liboime-config）", "学习", C_TEAL,
                "修改对联动上屏学习优化", SourceType.REMOTE_FIELD, "commonConfig", "is_opt_modify_pair_commit", null,
                "开启",
                "用户删改错字后重新上屏时，优化引擎记录「错词→正词」修改对，后续更准确避开同类错词。",
                false));

        list.add(tristate(
                "rc_correct_enter_commit", PAGE_ENGINE, "底层输入引擎（liboime-config）", "回车", C_TEAL,
                "回车键触发纠错上屏", SourceType.REMOTE_FIELD, "commonConfig", "is_correct_enter_commit", null,
                "开启",
                "在有未确认拼音或纠错结果时按回车，是否先按纠错结果上屏；强制关闭则更偏向按原始键入内容处理。",
                false));

        list.add(tristate(
                "rc_throttle_llm", PAGE_ENGINE, "云端候选与联想调优", "限流", C_PURPLE,
                "快打时大模型候选节流", SourceType.REMOTE_FIELD, "candidateConfig", "is_throttle_llm", null,
                "开启",
                "连续高速击键时跳过中间态云端大模型候选请求以降低延迟和流量。强制关闭会让云端大模型更频繁参与出词（但会增加流量和候选跳动）。",
                false));

        list.add(tristate(
                "rc_three_refresh", PAGE_ENGINE, "云端候选与联想调优", "三段", C_PURPLE,
                "三阶段渐进候选刷新", SourceType.REMOTE_FIELD, "commonConfig", "is_support_three_refresh", null,
                "开启",
                "允许候选栏按「本地首帧 → 云端快返 → 深度精排」三段刷新。若讨厌选词瞬间候选突然跳变，强制关闭可明显稳定候选栏。",
                false));

        list.add(tristate(
                "rc_support_req_opt", PAGE_ENGINE, "云端候选与联想调优", "优请", C_PURPLE,
                "云端候选请求合并优化", SourceType.REMOTE_FIELD, "candidateConfig", "is_support_req_opt", null,
                "开启",
                "合并并发云端请求并启用二次等待窗口，提升弱网下云端候选命中率。",
                false));

        list.add(tristate(
                "rc_cloud_preset", PAGE_ENGINE, "云端候选与联想调优", "预置", C_PURPLE,
                "云端预置候选占位", SourceType.REMOTE_FIELD, "candidateConfig", "is_support_cloud_preset", null,
                "开启",
                "在云端候选尚未返回前是否预留并优先插入云端候选项位置。关闭可减少首选词位置突变。",
                false));

        list.add(tristate(
                "rc_commit_force", PAGE_ENGINE, "云端候选与联想调优", "强上", C_PURPLE,
                "云端候选强制上屏保护", SourceType.REMOTE_FIELD, "candidateConfig", "is_support_commit_force", null,
                "开启",
                "控制快速选词与云端刷新并发时的强制上屏一致性保护。",
                false));

        list.add(tristate(
                "rc_association_opt_v2", PAGE_ENGINE, "云端候选与联想调优", "联想", C_PURPLE,
                "上屏后词汇联想优化 v2", SourceType.REMOTE_FIELD, "candidateConfig", "is_support_association_opt_v2", null,
                "开启",
                "启用新版打字联想策略，加快词语上屏后下一词预测刷新。",
                false));

        list.add(enumInt(
                "lp_candidate_delay_refresh", PAGE_ENGINE, "云端候选与联想调优", "首刷", C_AMBER,
                "候选栏延迟刷新时间", SourceType.LOCAL_PREF, null, "candidate_delay_refresh_v2", null,
                "50ms",
                new String[]{"跟随默认 (50ms)", "20ms（极速刷新）", "50ms（跟手默认）", "80ms（适中）", "100ms（质量优先）", "150ms（减少跳动）"},
                new String[]{VALUE_DEFAULT, "20", "50", "80", "100", "150"},
                "按键后等待多久再刷新候选词列表。值越小按键越跟手，值越大越容易直接等齐云端结果少闪屏。",
                false));

        list.add(enumInt(
                "lp_cloud_cand_timeout", PAGE_ENGINE, "云端候选与联想调优", "云超", C_AMBER,
                "云端候选刷新超时时间", SourceType.LOCAL_PREF, null, "cloud_candidate_refresh_timeout_v2", null,
                "200ms",
                new String[]{"跟随默认 (200ms)", "100ms（快速放弃）", "150ms（较快）", "200ms（官方默认）", "300ms（弱网宽容）", "500ms（最长等待）"},
                new String[]{VALUE_DEFAULT, "100", "150", "200", "300", "500"},
                "云端候选在指定毫秒内未返回则不再打断当前本地候选栏，防止晚到的网络结果顶掉即将点击的词。",
                false));

        list.add(enumInt(
                "rc_cloud_timeout_short", PAGE_ENGINE, "云端候选与联想调优", "短超", C_AMBER,
                "云端短超时阈值", SourceType.REMOTE_FIELD, "commonConfig", "cloud_request_timeout_short", null,
                "120ms",
                new String[]{"跟随默认 (120ms)", "60ms", "100ms", "120ms（官方默认）", "180ms", "250ms"},
                new String[]{VALUE_DEFAULT, "60", "100", "120", "180", "250"},
                "云端首包短超时阈值，网络好可调小加快降级到本地词库，网络差可适当调大。",
                false));

        list.add(enumInt(
                "rc_cloud_timeout_long", PAGE_ENGINE, "云端候选与联想调优", "长超", C_AMBER,
                "云端长超时阈值", SourceType.REMOTE_FIELD, "commonConfig", "cloud_request_timeout_long", null,
                "200ms",
                new String[]{"跟随默认 (200ms)", "120ms", "200ms（官方默认）", "300ms", "500ms"},
                new String[]{VALUE_DEFAULT, "120", "200", "300", "500"},
                "云端候选完整响应最大等待时间。",
                false));

        list.add(enumInt(
                "rc_assoc_first_refresh", PAGE_ENGINE, "云端候选与联想调优", "联一", C_AMBER,
                "联想词首次刷新延迟", SourceType.REMOTE_FIELD, "candidateConfig", "association_first_refresh", "association_delay_refresh_v2",
                "200ms",
                new String[]{"跟随默认 (200ms)", "80ms（立即联想）", "150ms（较快）", "200ms（官方默认）", "350ms（放缓）", "500ms（低频）"},
                new String[]{VALUE_DEFAULT, "80", "150", "200", "350", "500"},
                "选词上屏后等待多久展示后续联想词。调小联想出现更快，调大减少连续输入时的视觉干扰。",
                false));

        list.add(enumInt(
                "rc_assoc_second_refresh", PAGE_ENGINE, "云端候选与联想调优", "联二", C_AMBER,
                "联想词二次刷新超时", SourceType.REMOTE_FIELD, "candidateConfig", "association_second_refresh", "association_refresh_timeout_v2",
                "500ms",
                new String[]{"跟随默认 (500ms)", "200ms", "350ms", "500ms（官方默认）", "800ms"},
                new String[]{VALUE_DEFAULT, "200", "350", "500", "800"},
                "云端联想词二次更新的最大超时窗口。",
                false));

        // =====================================================================
        // 第 3 页：语音与 AI（ASR + AI 助聊 + 智能整理）
        // =====================================================================
        list.add(enumInt(
                "lp_vad_setting_ms", PAGE_VOICE_AI, "语音识别（ASR）隐藏调优", "VAD", C_BLUE,
                "语音静音自动断句时长", SourceType.LOCAL_PREF, null, "vad_setting_ms_v2", null,
                "800ms",
                new String[]{"跟随默认 (800ms)", "400ms（极快断句）", "600ms（偏快）", "800ms（官方默认）", "1000ms（偏慢）", "1200ms（思考不易截断）", "1500ms（长停顿）", "2000ms（超长停顿）"},
                new String[]{VALUE_DEFAULT, "400", "600", "800", "1000", "1200", "1500", "2000"},
                "语音输入时，停顿静音超过该时长即判定一句话结束并触发识别/加标点。说话爱停顿思考建议调到 1200~1500ms；短句快发可调到 500~600ms。",
                false));

        list.add(tristate(
                "lp_voice_action_enable", PAGE_VOICE_AI, "语音识别（ASR）隐藏调优", "口令", C_BLUE,
                "语音口令自动发送消息", SourceType.LOCAL_PREF, null, "voice_input_action_enable", null,
                "关闭",
                "开启后在语音输入末尾说出「帮我发送 / 我说完了 / 立即发送」等口令时自动触发发送动作。",
                false));

        list.add(tristate(
                "rc_asr_chat_history", PAGE_VOICE_AI, "语音识别（ASR）隐藏调优", "语境", C_BLUE,
                "语音识别引用聊天历史上下文", SourceType.REMOTE_FIELD, "asrConfig", "use_asr_chat_history", null,
                "关闭",
                "云控默认关闭的隐藏能力：开启后语音识别会结合近期对话上下文纠偏人名与专有名词，但会上传更多对话语境。",
                false));

        list.add(tristate(
                "lp_global_context", PAGE_VOICE_AI, "语音识别（ASR）隐藏调优", "全局", C_TEAL,
                "全局实体上下文云端同步", SourceType.LOCAL_PREF, null, "enable_global_context_v2", null,
                "开启",
                "豆包隐藏开发者项：开启时将修改对、用户词库、常用语、通讯录、对话历史中的实体名词同步至云端以优化语音识别；注重隐私可强制关闭。",
                false));

        list.add(enumLong(
                "rc_asr_second_pass_timeout", PAGE_VOICE_AI, "语音识别（ASR）隐藏调优", "精修", C_BLUE,
                "语音二次精修最大等待超时", SourceType.REMOTE_FIELD, "asrConfig", "android_voice_second_pass_wait_timeout_ms", null,
                "6000ms",
                new String[]{"跟随默认 (6000ms)", "1500ms（极速上屏）", "3000ms（均衡）", "6000ms（官方默认）", "10000ms（弱网高准度）"},
                new String[]{VALUE_DEFAULT, "1500", "3000", "6000", "10000"},
                "松手结束录音后，等待云端大模型二次顺滑与标点修正的最长时间；超时后直接落盘首轮流式识别文本。",
                false));

        list.add(tristate(
                "rc_wait_all_asr_back", PAGE_VOICE_AI, "语音识别（ASR）隐藏调优", "全返", C_BLUE,
                "等待语音尾包完整返回", SourceType.REMOTE_FIELD, "asrConfig", "wait_all_asr_back_enable", null,
                "开启",
                "结束录音时是否等待服务端最后一段音频尾包全部回传，关闭可减少松手后的等待延迟（但极快说完可能少最后半个字）。",
                false));

        list.add(enumInt(
                "rc_asr_finish_wait_offline", PAGE_VOICE_AI, "语音识别（ASR）隐藏调优", "离线", C_TEAL,
                "离线语音收尾等待时长", SourceType.REMOTE_FIELD, "asrConfig", "finish_wait_offline_time", null,
                "1000ms",
                new String[]{"跟随默认 (1000ms)", "300ms", "600ms", "1000ms（官方默认）", "2000ms"},
                new String[]{VALUE_DEFAULT, "300", "600", "1000", "2000"},
                "离线语音识别结束时等待本地模型吐出尾字的最大毫秒数。",
                false));

        list.add(tristate(
                "rc_asr_restart_stop", PAGE_VOICE_AI, "语音识别（ASR）隐藏调优", "切停", C_SLATE,
                "切换输入框时自动停止录音", SourceType.REMOTE_FIELD, "asrConfig", "restart_input_stop_asr_enable", null,
                "开启",
                "当目标 App 重置输入框或切换焦点时自动终止当前语音录制，避免串入下一个输入框。",
                false));

        list.add(tristate(
                "rc_asr_select_stop", PAGE_VOICE_AI, "语音识别（ASR）隐藏调优", "移停", C_SLATE,
                "手动移动光标时停止录音", SourceType.REMOTE_FIELD, "asrConfig", "on_update_select_stop_asr", null,
                "关闭",
                "语音录制过程中若手动点按修改文本光标位置，开启此项会立即停止当前录音。",
                false));

        list.add(enumInt(
                "lp_ai_chat_all", PAGE_VOICE_AI, "AI 助聊与智能整理", "助聊", C_PURPLE,
                "AI 助聊总开关状态", SourceType.LOCAL_PREF, null, "enable_ai_chat_assistant_all", null,
                "-1（未设定）",
                new String[]{"跟随默认 (-1)", "0（全局强制关闭）", "1（全局强制开启）"},
                new String[]{VALUE_DEFAULT, "0", "1"},
                "底层控制 AI 聊天助手总开关（-1 表示未显式设置，0 为彻底关闭，1 为启用）。",
                false));

        list.add(tristate(
                "rc_smart_organize_range", PAGE_VOICE_AI, "AI 助聊与智能整理", "整理", C_PURPLE,
                "智能整理按选区范围替换", SourceType.REMOTE_FIELD, "smartOrganizeSettingsConfig", "smart_organize_range_replace_enabled", null,
                "开启",
                "使用 AI 文本润色/智能整理时，仅替换当前局部区间而非整段覆盖，减少长文排版破坏。",
                false));

        list.add(enumInt(
                "rc_smart_organize_min_len", PAGE_VOICE_AI, "AI 助聊与智能整理", "字数", C_PURPLE,
                "智能整理自动触发最小字数", SourceType.REMOTE_FIELD, "smartOrganizeSettingsConfig", "min_text_length", null,
                "20 字",
                new String[]{"跟随默认 (20字)", "5 字（短句即触发）", "10 字", "20 字（官方默认）", "50 字（仅长段触发）", "100 字（极少触发）"},
                new String[]{VALUE_DEFAULT, "5", "10", "20", "50", "100"},
                "输入框内容达到该字数才主动展示智能整理入口。觉得平时老冒出来可调高到 50~100 字。",
                false));

        list.add(enumLong(
                "rc_smart_organize_sse_timeout", PAGE_VOICE_AI, "AI 助聊与智能整理", "流超", C_PURPLE,
                "AI 整理流式输出超时", SourceType.REMOTE_FIELD, "smartOrganizeSettingsConfig", "sse_stream_complete_timeout_ms", null,
                "8000ms",
                new String[]{"跟随默认 (8000ms)", "4000ms", "8000ms（官方默认）", "15000ms（长文宽容）"},
                new String[]{VALUE_DEFAULT, "4000", "8000", "15000"},
                "AI 润色/整理 SSE 流式结果的最长等待时间。",
                false));

        list.add(tristate(
                "rc_super_asso_focus", PAGE_VOICE_AI, "AI 助聊与智能整理", "超联", C_PURPLE,
                "超级联想焦点兼容模式", SourceType.REMOTE_FIELD, "superAssoFocusConfig", "enable", null,
                "关闭",
                "超级联想面板的输入框焦点兼容策略，某些 App 弹超级联想导致光标丢失时可尝试开启。",
                false));

        list.add(tristate(
                "rc_intercept_pre_display", PAGE_VOICE_AI, "AI 助聊与智能整理", "预显", C_SLATE,
                "输入框预展示拦截机制", SourceType.REMOTE_FIELD, "interceptPreDisplayedConfig", "enable", null,
                "开启",
                "针对云端配置的黑名单场景拦截拼音/语音预展示（Composing）上屏，防止特殊 App 重复吞字。",
                false));

        // =====================================================================
        // 第 4 页：交互与性能（渲染、光标、剪贴板、线程与启动）
        // =====================================================================
        list.add(tristate(
                "lp_high_refresh_rate", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "高刷", C_GREEN,
                "高刷新率键盘渲染", SourceType.LOCAL_PREF, "commonConfig", "is_enable_high_refresh_rate", "is_support_high_refresh_rate",
                "本地关 / 云控开",
                "同时覆写本地开发者项 is_enable_high_refresh_rate 与云控 common_config.is_support_high_refresh_rate，在 120Hz 屏幕上允许键盘与候选栏以高刷新率绘制。",
                false));

        list.add(tristate(
                "rc_no_freq_render", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "满帧", C_GREEN,
                "取消键盘渲染限频", SourceType.REMOTE_FIELD, "commonConfig", "is_no_freq_render", null,
                "开启",
                "对应 PerformanceConfigImpl.isNoFreqRender()，解除渲染帧率节流限制；强制关闭可降低连续打字时的 GPU/CPU 功耗。",
                false));

        list.add(tristate(
                "rc_system_font", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "字体", C_BLUE,
                "候选栏跟随系统字体", SourceType.REMOTE_FIELD, "commonConfig", "is_support_system_font", null,
                "开启",
                "控制候选字与自适应界面是否使用系统字体；强制关闭则全部统一回退到豆包内置齐黑字体（qihei）。",
                true));

        list.add(enumInt(
                "lp_key_feedback_repose", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "响应", C_BLUE,
                "按键响应模式（跟手 / 质量）", SourceType.LOCAL_PREF, null, "key_feedback_repose_mode", null,
                "1（首选质量优先）",
                new String[]{"跟随默认 (质量优先)", "0（打字跟手优先 · 响应更快）", "1（首选质量优先 · 准确更高）"},
                new String[]{VALUE_DEFAULT, "0", "1"},
                "豆包内置双模式：0 优先保证极速打字时按键与候选跟手（约 50ms 首刷）；1 优先等待云端更准首选（约 100ms 首刷）。",
                false));

        list.add(enumInt(
                "rc_cursor_start_dis", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "滑距", C_BLUE,
                "空格滑动移光标触发距离", SourceType.REMOTE_FIELD, "keyboardConfig", "android_keyboard_cursor_start_dis", null,
                "15dp",
                new String[]{"跟随默认 (15dp)", "6dp（极灵敏）", "10dp（较灵敏）", "15dp（官方默认）", "22dp（防误触）", "30dp（极稳防误触）"},
                new String[]{VALUE_DEFAULT, "6", "10", "15", "22", "30"},
                "手指在空格键上横向滑动超过多少 dp 才进入光标移动模式。喜欢高频用空格移光标可调小到 8~10dp，老误触可调大。",
                false));

        list.add(enumLong(
                "rc_handwrite_stroke_timeout", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "手写", C_TEAL,
                "手写停笔自动识别超时", SourceType.REMOTE_FIELD, "commonConfig", "handwrite_stroke_timeout_ms", null,
                "800ms",
                new String[]{"跟随默认 (800ms)", "400ms（快出字）", "600ms（较快）", "800ms（官方默认）", "1100ms（慢写宽容）", "1500ms（超慢）"},
                new String[]{VALUE_DEFAULT, "400", "600", "800", "1100", "1500"},
                "手写模式下最后一笔抬起后等待多久自动上屏识别。",
                false));

        list.add(tristate(
                "lp_bluetooth_input", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "蓝牙", C_TEAL,
                "蓝牙外接物理键盘支持", SourceType.LOCAL_PREF, null, "enable_bluetooth_input", null,
                "关闭",
                "本地隐藏开关：允许豆包接管并辅助外接蓝牙/物理键盘的中文输入体验。",
                false));

        list.add(tristate(
                "lp_enter_send_msg", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "发送", C_TEAL,
                "回车键直接发送消息", SourceType.LOCAL_PREF, null, "enable_key_enter_send_msg", null,
                "关闭",
                "本地隐藏开关：在支持的聊天场景中按回车直接执行发送而非换行。",
                false));

        list.add(tristate(
                "rc_custom_toolbar_settings", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "工具", C_TEAL,
                "允许自定义顶部工具栏", SourceType.REMOTE_FIELD, "commonConfig", "is_custom_toolbar_settings_enabled", null,
                "开启",
                "控制顶部工具栏自定义排序与增删功能的云控总闸。",
                false));

        list.add(tristate(
                "rc_char_press_reset", PAGE_UI_PERF, "渲染与键盘交互隐藏项", "复位", C_SLATE,
                "字母按键按下状态自动复位", SourceType.REMOTE_FIELD, "keyboardConfig", "char_press_reset_enabled", null,
                "开启",
                "防止多指快打或手势中断时字母键卡在按压高亮态。",
                false));

        list.add(tristate(
                "rc_clipboard_commit_opt", PAGE_UI_PERF, "剪贴板与跨设备增强", "剪贴", C_AMBER,
                "工具栏剪贴板快捷上屏优化", SourceType.REMOTE_FIELD, "commonConfig", "enable_toolbar_clipboard_commit_opt", null,
                "开启",
                "优化点击顶部剪贴板快捷条粘贴文本时的兼容性和速度。",
                false));

        list.add(tristate(
                "rc_clipboard_restore_kbd", PAGE_UI_PERF, "剪贴板与跨设备增强", "回盘", C_AMBER,
                "剪贴板粘贴后自动切回键盘", SourceType.REMOTE_FIELD, "commonConfig", "restore_keyboard_on_clipboard", null,
                "开启",
                "从剪贴板列表点击内容上屏后是否自动收起剪贴板面板回到输入键盘。",
                false));

        list.add(tristate(
                "rc_clipboard_three_dots", PAGE_UI_PERF, "剪贴板与跨设备增强", "菜单", C_AMBER,
                "剪贴板快捷条三点扩展菜单", SourceType.REMOTE_FIELD, "commonConfig", "enable_clipboard_three_dots", null,
                "开启",
                "是否在顶部剪贴板预览条右侧显示三点更多操作按钮。",
                false));

        list.add(tristate(
                "rc_remote_clipboard_plain", PAGE_UI_PERF, "剪贴板与跨设备增强", "纯文", C_AMBER,
                "跨设备剪贴板仅纯文本上屏", SourceType.REMOTE_FIELD, "commonConfig", "enable_remote_clipboard_plain_text_commit", null,
                "开启",
                "跨设备同步过来的富文本/HTML 剪贴内容强制剥离格式以纯文本上屏。",
                false));

        list.add(enumLong(
                "rc_clipboard_dedup_ms", PAGE_UI_PERF, "剪贴板与跨设备增强", "去重", C_AMBER,
                "剪贴板重复内容去重窗口", SourceType.REMOTE_FIELD, "commonConfig", "clipboard_plain_text_deduplication_window_ms", null,
                "7000ms",
                new String[]{"跟随默认 (7000ms)", "1000ms（1 秒）", "3000ms（3 秒）", "7000ms（官方默认）", "15000ms（15 秒）"},
                new String[]{VALUE_DEFAULT, "1000", "3000", "7000", "15000"},
                "在此时间窗口内收到相同剪贴板文本不重复弹出顶部提示条。",
                false));

        list.add(tristate(
                "rc_engine_worker", PAGE_UI_PERF, "底层线程与启动性能", "线程", C_GREEN,
                "引擎独立工作线程（Worker）", SourceType.REMOTE_FIELD, "engineConfig", "enable_worker", null,
                "开启",
                "将 C++ 拼音检索与词库计算放到独立工作线程执行，避免阻塞 Android UI 主线程掉帧。",
                true));

        list.add(tristate(
                "rc_engine_rollout_worker", PAGE_UI_PERF, "底层线程与启动性能", "灰线", C_GREEN,
                "全链路异步 Worker 灰度", SourceType.REMOTE_FIELD, "engineConfig", "rollout_worker", null,
                "关闭",
                "云控灰度项：启用更激进的异步引擎工作线程调度路径（若出现偶发卡死或顺序异常请改回默认）。",
                true));

        list.add(tristate(
                "rc_startup_opt", PAGE_UI_PERF, "底层线程与启动性能", "冷启", C_GREEN,
                "冷启动视图与监听延迟优化", SourceType.REMOTE_FIELD, "perfConfig", "is_enable_startup_opt", null,
                "开启",
                "优化 IME 冷启动时序，延迟初始化非首帧必需组件加快键盘首帧弹出。",
                true));

        list.add(tristate(
                "rc_ic_opt_enable", PAGE_UI_PERF, "底层线程与启动性能", "通信", C_GREEN,
                "InputConnection 异步超时保护", SourceType.REMOTE_FIELD, "inputConnectionOptConfig", "enable_opt", null,
                "关闭",
                "云控默认关闭的保护机制：将容易阻塞的输入框 Binder IPC 放到线程池并加 50/200/500ms 超时限制，防止卡顿 App 拖死键盘。",
                true));

        list.add(tristate(
                "rc_freeze_opt", PAGE_UI_PERF, "底层线程与启动性能", "防冻", C_GREEN,
                "后台冻结兼容优化", SourceType.REMOTE_FIELD, "commonConfig", "is_support_freeze_opt", null,
                "开启",
                "配合系统墓碑/冻结机制减少恢复时的卡顿与连接失效。",
                false));

        list.add(tristate(
                "rc_enable_quic", PAGE_UI_PERF, "底层线程与启动性能", "QUIC", C_TEAL,
                "云端网络 QUIC/HTTP3 加速", SourceType.REMOTE_FIELD, "commonConfig", "enable_QUIC", null,
                "开启",
                "允许云端候选与语音通道使用 QUIC 协议降低握手延迟；若代理/梯子环境丢 UDP 包导致云端慢，可强制关闭回落 TCP。",
                true));

        // =====================================================================
        // 第 5 页：隐私与调试（遥测静音 + 官方隐藏开发者调试项）
        // =====================================================================
        list.add(tristate(
                "priv_report_inputdata", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "体验", C_RED,
                "输入数据体验改进上报", SourceType.LOCAL_PREF, "commonConfig", "enable_report_inputdata", "enable_report_inputdata",
                "本地关 / 云控开",
                "同时控制本地与云控的体验改进数据上报开关；注重隐私建议强制关闭。",
                false));

        list.add(tristate(
                "priv_upload_draw_path", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "路径", C_RED,
                "绘制耗时路径遥测上报", SourceType.REMOTE_FIELD, "commonConfig", "is_support_draw_path_upload", null,
                "开启",
                "豆包默认开启的键盘绘制链路埋点上报，强制关闭可减少后台日志与电量开销。",
                false));

        list.add(tristate(
                "priv_upload_fps", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "帧率", C_RED,
                "FPS 性能数据上报", SourceType.REMOTE_FIELD, "commonConfig", "is_support_fps_upload", null,
                "关闭",
                "是否采集并上报键盘渲染帧率统计数据。",
                false));

        list.add(tristate(
                "priv_upload_refresh_rate", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "刷率", C_RED,
                "屏幕刷新率遥测上报", SourceType.REMOTE_FIELD, "commonConfig", "is_support_refresh_rate_upload", null,
                "开启",
                "豆包默认开启的刷新率埋点上报，强制关闭不影响高刷功能本身。",
                false));

        list.add(tristate(
                "priv_process_exit_track", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "退追", C_RED,
                "进程退出原因追踪上报", SourceType.REMOTE_FIELD, "commonConfig", "enable_process_exit_track", null,
                "开启",
                "追踪 IME 进程被杀/退出信息并上报，强制关闭可进一步静音后台遥测。",
                false));

        list.add(tristate(
                "priv_dir_size_report", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "磁盘", C_RED,
                "数据目录磁盘体积上报", SourceType.REMOTE_FIELD, "commonConfig", "enable_directory_size_report", null,
                "开启",
                "定期统计应用目录大小并上报；关闭可免去后台扫描与上报。",
                false));

        list.add(tristate(
                "priv_online_log", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "网志", C_RED,
                "在线远程诊断日志通道", SourceType.REMOTE_FIELD, "commonConfig", "enable_online_log", null,
                "开启",
                "允许云端下发指令拉取本地运行日志；强制关闭可杜绝远程回捞日志。",
                false));

        list.add(tristate(
                "priv_log_desensitization", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "脱敏", C_GREEN,
                "日志敏感内容脱敏", SourceType.REMOTE_FIELD, "commonConfig", "enable_log_desensitization", null,
                "开启",
                "在写入日志前对用户输入内容进行脱敏掩码保护，强烈建议保持默认开启。",
                false));

        list.add(tristate(
                "priv_save_voice", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "音频", C_RED,
                "语音音频调试落盘/上报", SourceType.LOCAL_PREF, null, "enable_save_voice_v2", null,
                "关闭",
                "豆包隐藏开发者项：开启后会将语音音频保留/上报用于算法调试，日常务必保持关闭。",
                false));

        list.add(tristate(
                "priv_cloud_partial", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "上文", C_AMBER,
                "云端使用部分输入上下文", SourceType.LOCAL_PREF, null, "enable_cloud_use_partial_input", null,
                "开启",
                "允许云端候选请求携带输入框附近上下文以提高长句连贯度；关闭后仅发送当前拼音串。",
                false));

        list.add(tristate(
                "priv_cloud_lexicon", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "词库", C_AMBER,
                "云端使用个人词库辅助", SourceType.LOCAL_PREF, null, "enable_cloud_use_personal_lexicon", null,
                "开启",
                "允许云端语音/候选参考个人习惯词库；关闭可减少个人词汇偏好外发。",
                false));

        list.add(enumInt(
                "priv_upgrade_tips_gap", PAGE_PRIVACY_DEBUG, "隐私与遥测上报控制", "更新", C_SLATE,
                "应用内升级检查/提示周期", SourceType.REMOTE_FIELD, "commonConfig", "app_upgrade_tips_gap", "app_upgrade_check_gap",
                "3 天",
                new String[]{"跟随默认 (3 天)", "30 天（低频提醒）", "365 天（基本屏蔽弹窗）", "9999 天（彻底屏蔽升级提示）"},
                new String[]{VALUE_DEFAULT, "30", "365", "9999"},
                "同时拉大 common_config.app_upgrade_tips_gap 与 app_upgrade_check_gap，避免键盘内频繁弹出版本升级横幅。",
                false));

        list.add(tristate(
                "dbg_llm_corner_badge", PAGE_PRIVACY_DEBUG, "官方隐藏开发者调试项", "角标", C_PURPLE,
                "展示候选词来源角标（L / M+ / M-）", SourceType.GATE_HOOK, null, "enable_llm_color_v2", "enable_llm_color",
                "关闭",
                "突破正式版门禁！开启后候选词右上角会标出算法来源：L=大模型结果，M=融合结果，M+=融合提权，M-=融合降权，直观观察引擎决策。",
                false));

        list.add(tristate(
                "dbg_candidate_info", PAGE_PRIVACY_DEBUG, "官方隐藏开发者调试项", "详情", C_PURPLE,
                "打开候选词调试详情", SourceType.GATE_HOOK, null, "enable_open_candidate_Info", null,
                "关闭",
                "突破正式版门禁！在候选栏中暴露候选词来源、打分等内部调试详情。",
                false));

        list.add(tristate(
                "dbg_nbest_mark", PAGE_PRIVACY_DEBUG, "官方隐藏开发者调试项", "NB", C_PURPLE,
                "显示 N-Best 多路解码标记", SourceType.LOCAL_PREF, null, "enable_nbest_mark_v2", null,
                "关闭",
                "豆包内部调试开关：标记 N-Best 候选路径来源，适合对比不同解码路径。",
                false));

        list.add(tristate(
                "dbg_close_llm_cache", PAGE_PRIVACY_DEBUG, "官方隐藏开发者调试项", "无缓", C_AMBER,
                "关闭 LLM 候选本地缓存", SourceType.LOCAL_PREF, null, "enable_close_llm_cache", null,
                "关闭",
                "开启后每次输入强制重新向云端大模型拉取候选，不复用先前缓存（会增加延迟与流量，仅调试使用）。",
                false));

        list.add(tristate(
                "dbg_alog_log", PAGE_PRIVACY_DEBUG, "官方隐藏开发者调试项", "日志", C_SLATE,
                "开启 Android ALog 详细日志", SourceType.LOCAL_PREF, null, "enable_alog_log", null,
                "关闭",
                "允许豆包输出详细内部 ALog 日志（需重启豆包进程生效，日常建议关闭以省电）。",
                true));

        list.add(tristate(
                "dbg_unlock_project_mode", PAGE_PRIVACY_DEBUG, "官方隐藏开发者调试项", "门禁", C_RED,
                "解锁正式版工程模式门禁（慎用）", SourceType.GATE_HOOK, null, "unlock_project_mode", null,
                "关闭",
                "Hook IAppGlobals$b.c() 返回 true，全面解除豆包正式版对内部工程调试开关与诊断逻辑的校验限制。日常使用保持关闭即可。",
                true));

        ALL_OPTIONS = Collections.unmodifiableList(list);
        Map<String, Option> map = new LinkedHashMap<>();
        for (Option o : list) {
            map.put(o.id, o);
        }
        BY_ID = Collections.unmodifiableMap(map);
    }

    private HiddenConfigSpec() {
    }

    public static List<Option> optionsForPage(int page) {
        List<Option> res = new ArrayList<>();
        for (Option o : ALL_OPTIONS) {
            if (o.page == page) res.add(o);
        }
        return res;
    }

    /** 校验隐藏配置覆写值是否严格落在声明的合法值域内（过滤未知键、默认值占位与非法档位）。 */
    public static boolean isValidOverrideValue(Option opt, String raw) {
        if (opt == null || raw == null || raw.isEmpty() || VALUE_DEFAULT.equals(raw)) {
            return false;
        }
        if (opt.valueType == ValueType.TRISTATE_BOOL || opt.valueType == ValueType.DIRECT_BOOL) {
            return "true".equals(raw) || "false".equals(raw);
        }
        if (opt.choiceValues != null && opt.choiceValues.length > 0) {
            for (String allowed : opt.choiceValues) {
                if (raw.equals(allowed) && !VALUE_DEFAULT.equals(allowed)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    private static Option directBool(
            String id, int page, String group, String badge, int badgeColor,
            String title, boolean defaultVal, String detailDesc, boolean needRestart) {
        return new Option(
                id, page, group, badge, badgeColor, title,
                SourceType.TWEAK, null, id, null,
                ValueType.DIRECT_BOOL, defaultVal, defaultVal ? "开启" : "关闭",
                null, null, detailDesc, needRestart);
    }

    private static Option tristate(
            String id, int page, String group, String badge, int badgeColor,
            String title, SourceType sourceType, String remoteMethod, String targetKey, String extraKey,
            String defaultDesc, String detailDesc, boolean needRestart) {
        return new Option(
                id, page, group, badge, badgeColor, title,
                sourceType, remoteMethod, targetKey, extraKey,
                ValueType.TRISTATE_BOOL, false, defaultDesc,
                new String[]{"跟随默认 (" + defaultDesc + ")", "强制开启", "强制关闭"},
                new String[]{VALUE_DEFAULT, "true", "false"},
                detailDesc, needRestart);
    }

    private static Option enumInt(
            String id, int page, String group, String badge, int badgeColor,
            String title, SourceType sourceType, String remoteMethod, String targetKey, String extraKey,
            String defaultDesc, String[] labels, String[] values, String detailDesc, boolean needRestart) {
        return new Option(
                id, page, group, badge, badgeColor, title,
                sourceType, remoteMethod, targetKey, extraKey,
                ValueType.ENUM_INT, false, defaultDesc,
                labels, values, detailDesc, needRestart);
    }

    private static Option enumLong(
            String id, int page, String group, String badge, int badgeColor,
            String title, SourceType sourceType, String remoteMethod, String targetKey, String extraKey,
            String defaultDesc, String[] labels, String[] values, String detailDesc, boolean needRestart) {
        return new Option(
                id, page, group, badge, badgeColor, title,
                sourceType, remoteMethod, targetKey, extraKey,
                ValueType.ENUM_LONG, false, defaultDesc,
                labels, values, detailDesc, needRestart);
    }
}
