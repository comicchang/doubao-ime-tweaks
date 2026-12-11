package com.local.doubaoime;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 Java 皮肤布局 XML 运行期补丁器（零专有资产、可直接在 JVM 单测）：
 * 1. 数字符号盘：仅将 button_switch_123（原「1234」键）字形替换为键盘切换字形（\ue327）并归零内边距；
 * 2. 顶部栏样式（style.xml / land/style.xml）：
 *    - 中文模式缩小顶部栏时，按比例缩放 cls_input_kbd*_adaptive* 的 padding1x 顶部值，
 *      与 Java 侧 InputViewModel 保持 1:1 像素对齐，消除负 topMargin 造成的按键遮挡与闪跳；
 *    - 英文模式隐藏顶部栏时，克隆原厂 cls_input_kbd_adaptive / cls_input_kbd 为独立的
 *      cls_input_kbd_en_adaptive（padding1x 顶部归零）/ cls_input_kbd_en，
 *      使 C++ SyncPinyinEditorLayout 切换输入框拼音模式时绝不覆盖英文盘零留白。
 * 3. 英文 26 键布局（input_kbd_english26.xml）：将 English26Layout 的 class 指向 cls_input_kbd_en。
 */
public final class SkinXmlPatcher {

    public static final String TARGET_BUTTON_NAME = "button_switch_123";
    public static final String SWITCH_IME_GLYPH = "\\ue327";

    public static final String EN_ADAPTIVE_CLASS = "cls_input_kbd_en_adaptive";
    public static final String EN_BOARD_CLASS = "cls_input_kbd_en";

    private static final Pattern BUTTON_TAG_PATTERN = Pattern.compile("<ButtonSwitchBoard\\b[^>]*?>", Pattern.DOTALL);
    private static final Pattern TEXT_ATTR = Pattern.compile("\\btext=\"[^\"]*\"");
    private static final Pattern TEXT_PADDING_ATTR = Pattern.compile("\\btextpadding=\"[^\"]*\"");

    private static final Pattern CLASS_TAG_PATTERN = Pattern.compile("<Class\\b[^>]*?/>", Pattern.DOTALL);
    private static final Pattern NAME_ATTR = Pattern.compile("\\bname=\"([^\"]*)\"");
    private static final Pattern PADDING1X_ATTR = Pattern.compile("\\bpadding1x=\"([^\"]*)\"");
    private static final Pattern CLASS_ADAPTIVE_ATTR = Pattern.compile("\\bclass_adaptive=\"([^\"]*)\"");

    private static final Pattern EN26_TAG_PATTERN = Pattern.compile("<English26Layout\\b[^>]*?>", Pattern.DOTALL);
    private static final Pattern CLASS_ATTR = Pattern.compile("\\bclass=\"([^\"]*)\"");

    private SkinXmlPatcher() {
    }

    /**
     * 对单个数字符号盘 XML 执行精准最小补丁。
     * 若未找到目标按钮或已包含目标图标字形，返回 null 表示无需改写。
     */
    public static String patchNumberSymbolXml(String origXml) {
        if (origXml == null || origXml.isEmpty()) return null;
        Matcher m = BUTTON_TAG_PATTERN.matcher(origXml);
        StringBuffer sb = new StringBuffer();
        boolean patched = false;
        while (m.find()) {
            String tag = m.group();
            if (!tag.contains("name=\"" + TARGET_BUTTON_NAME + "\"")) {
                continue;
            }
            String updated = tag;
            if (TEXT_ATTR.matcher(updated).find()) {
                updated = TEXT_ATTR.matcher(updated).replaceFirst(Matcher.quoteReplacement("text=\"" + SWITCH_IME_GLYPH + "\""));
            } else {
                updated = insertBeforeClose(updated, " text=\"" + SWITCH_IME_GLYPH + "\"");
            }
            if (TEXT_PADDING_ATTR.matcher(updated).find()) {
                updated = TEXT_PADDING_ATTR.matcher(updated).replaceFirst("textpadding=\"0,0,0,0\"");
            } else {
                updated = insertBeforeClose(updated, " textpadding=\"0,0,0,0\"");
            }
            if (!updated.equals(tag)) {
                patched = true;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(updated));
        }
        if (!patched) return null;
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 对 skin/default/style.xml 或 skin/default/land/style.xml 执行顶部留白运行期补丁：
     * - cnScale < 0.995f：将 cls_input_kbd_adaptive、cls_input_kbd_adaptive_editor、
     *   cls_input_kbd9_adaptive、cls_input_kbd9_adaptive_editor 的 padding1x 顶部值乘以 cnScale；
     * - enableEnZeroTop == true：基于原厂 cls_input_kbd_adaptive / cls_input_kbd 克隆出
     *   cls_input_kbd_en_adaptive（padding1x 顶部值归零）与 cls_input_kbd_en。
     * 幂等：若无任何改动则返回 null。
     */
    public static String patchStyleXml(String origXml, float cnScale, boolean enableEnZeroTop) {
        if (origXml == null || origXml.isEmpty()) return null;
        boolean doScale = cnScale > 0.05f && cnScale < 0.995f;
        if (!doScale && !enableEnZeroTop) return null;

        boolean hasEnAdaptive = origXml.contains("name=\"" + EN_ADAPTIVE_CLASS + "\"");
        boolean hasEnBoard = origXml.contains("name=\"" + EN_BOARD_CLASS + "\"");

        Matcher m = CLASS_TAG_PATTERN.matcher(origXml);
        StringBuffer sb = new StringBuffer();
        boolean patched = false;

        while (m.find()) {
            String tag = m.group();
            Matcher nm = NAME_ATTR.matcher(tag);
            if (!nm.find()) continue;
            String name = nm.group(1);

            if (isKeyboardAdaptiveClass(name)) {
                String updated = doScale ? scalePaddingTop(tag, cnScale) : tag;
                StringBuilder replacement = new StringBuilder(updated);
                boolean tagChanged = !updated.equals(tag);
                if (enableEnZeroTop && !hasEnAdaptive && "cls_input_kbd_adaptive".equals(name)) {
                    String enAdaptive = buildZeroTopClone(tag);
                    if (enAdaptive != null) {
                        replacement.append("\n    ").append(enAdaptive);
                        hasEnAdaptive = true;
                        tagChanged = true;
                    }
                }
                if (tagChanged) {
                    patched = true;
                    m.appendReplacement(sb, Matcher.quoteReplacement(replacement.toString()));
                }
            } else if (enableEnZeroTop && !hasEnBoard && "cls_input_kbd".equals(name)) {
                String enBoard = buildEnBoardClone(tag);
                if (enBoard != null) {
                    String replacement = tag + "\n    " + enBoard;
                    hasEnBoard = true;
                    patched = true;
                    m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
                }
            }
        }
        if (!patched) return null;
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 对 skin/default/layout/input_kbd_english26.xml 执行运行期补丁：
     * 当 enableEnZeroTop 为真时，将 English26Layout 的 class="cls_input_kbd" 改为 class="cls_input_kbd_en"。
     * 幂等：已修补或无需修改时返回 null。
     */
    public static String patchEnglish26LayoutXml(String origXml, boolean enableEnZeroTop) {
        if (!enableEnZeroTop || origXml == null || origXml.isEmpty()) return null;
        Matcher m = EN26_TAG_PATTERN.matcher(origXml);
        StringBuffer sb = new StringBuffer();
        boolean patched = false;
        while (m.find()) {
            String tag = m.group();
            Matcher cm = CLASS_ATTR.matcher(tag);
            if (!cm.find()) continue;
            String curClass = cm.group(1);
            if (!"cls_input_kbd".equals(curClass)) continue;
            String updated = cm.replaceFirst("class=\"" + EN_BOARD_CLASS + "\"");
            if (!updated.equals(tag)) {
                patched = true;
                m.appendReplacement(sb, Matcher.quoteReplacement(updated));
            }
        }
        if (!patched) return null;
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean isKeyboardAdaptiveClass(String name) {
        return "cls_input_kbd_adaptive".equals(name)
                || "cls_input_kbd_adaptive_editor".equals(name)
                || "cls_input_kbd9_adaptive".equals(name)
                || "cls_input_kbd9_adaptive_editor".equals(name);
    }

    private static String scalePaddingTop(String tag, float scale) {
        Matcher pm = PADDING1X_ATTR.matcher(tag);
        if (!pm.find()) return tag;
        String[] parts = pm.group(1).split(",");
        if (parts.length != 4) return tag;
        float top;
        try {
            top = Float.parseFloat(parts[1].trim());
        } catch (NumberFormatException e) {
            return tag;
        }
        if (top <= 0f) return tag;
        String newTop = formatDp(top * scale);
        String newVal = parts[0].trim() + "," + newTop + "," + parts[2].trim() + "," + parts[3].trim();
        return pm.replaceFirst(Matcher.quoteReplacement("padding1x=\"" + newVal + "\""));
    }

    private static String buildZeroTopClone(String origAdaptiveTag) {
        Matcher pm = PADDING1X_ATTR.matcher(origAdaptiveTag);
        if (!pm.find()) return null;
        String[] parts = pm.group(1).split(",");
        if (parts.length != 4) return null;
        String newVal = parts[0].trim() + ",0," + parts[2].trim() + "," + parts[3].trim();
        String cloned = NAME_ATTR.matcher(origAdaptiveTag)
                .replaceFirst("name=\"" + EN_ADAPTIVE_CLASS + "\"");
        cloned = PADDING1X_ATTR.matcher(cloned)
                .replaceFirst(Matcher.quoteReplacement("padding1x=\"" + newVal + "\""));
        return cloned;
    }

    private static String buildEnBoardClone(String origBoardTag) {
        Matcher cam = CLASS_ADAPTIVE_ATTR.matcher(origBoardTag);
        if (!cam.find()) return null;
        String adaptiveVal = cam.group(1);
        if (!adaptiveVal.contains("cls_input_kbd_adaptive")) return null;
        String newAdaptiveVal = adaptiveVal.replace("cls_input_kbd_adaptive", EN_ADAPTIVE_CLASS);
        String cloned = NAME_ATTR.matcher(origBoardTag)
                .replaceFirst("name=\"" + EN_BOARD_CLASS + "\"");
        cloned = CLASS_ADAPTIVE_ATTR.matcher(cloned)
                .replaceFirst(Matcher.quoteReplacement("class_adaptive=\"" + newAdaptiveVal + "\""));
        return cloned;
    }

    static String formatDp(float v) {
        String s = String.format(Locale.US, "%.2f", v);
        while (s.contains(".") && (s.endsWith("0") || s.endsWith("."))) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String insertBeforeClose(String tag, String attr) {
        if (tag.endsWith("/>")) {
            return tag.substring(0, tag.length() - 2) + attr + " />";
        }
        if (tag.endsWith(">")) {
            return tag.substring(0, tag.length() - 1) + attr + ">";
        }
        return tag + attr;
    }
}
