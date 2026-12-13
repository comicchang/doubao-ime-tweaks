package com.ooxxcc.doubaoime;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 Java 皮肤布局 XML 运行期补丁器（零专有资产、可直接在 JVM 单测）：
 * 1. 数字符号盘：仅将 button_switch_123（原「1234」键）字形替换为键盘切换字形（\ue327）并归零内边距；
 * 2. 顶部栏样式（style.xml / land/style.xml）：
 *    按比例缩放 cls_input_kbd*_adaptive* 的 padding1x 顶部值，
 *    使所有中/英/符号面板统一与 Java 侧 InputViewModel 保持 1:1 恒定高度对齐，
 *    彻底杜绝切换语言时的窗体闪烁、内容拉伸与按键顶边紧贴边框问题。
 */
public final class SkinXmlPatcher {

    public static final String TARGET_BUTTON_NAME = "button_switch_123";
    public static final String SWITCH_IME_GLYPH = "\\ue327";

    private static final Pattern BUTTON_TAG_PATTERN = Pattern.compile("<ButtonSwitchBoard\\b[^>]*?>", Pattern.DOTALL);
    private static final Pattern TEXT_ATTR = Pattern.compile("\\btext=\"[^\"]*\"");
    private static final Pattern TEXT_PADDING_ATTR = Pattern.compile("\\btextpadding=\"[^\"]*\"");

    private static final Pattern CLASS_TAG_PATTERN = Pattern.compile("<Class\\b[^>]*?/>", Pattern.DOTALL);
    private static final Pattern NAME_ATTR = Pattern.compile("\\bname=\"([^\"]*)\"");
    private static final Pattern PADDING1X_ATTR = Pattern.compile("\\bpadding1x=\"([^\"]*)\"");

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
     * 当 barScale < 0.995f 时，将 cls_input_kbd_adaptive、cls_input_kbd_adaptive_editor、
     * cls_input_kbd9_adaptive、cls_input_kbd9_adaptive_editor 的 padding1x 顶部值乘以 barScale。
     * 幂等：若无任何改动则返回 null。
     */
    public static String patchStyleXml(String origXml, float barScale) {
        if (origXml == null || origXml.isEmpty()) return null;
        if (!(barScale > 0.05f && barScale < 0.995f)) return null;

        Matcher m = CLASS_TAG_PATTERN.matcher(origXml);
        StringBuffer sb = new StringBuffer();
        boolean patched = false;

        while (m.find()) {
            String tag = m.group();
            Matcher nm = NAME_ATTR.matcher(tag);
            if (!nm.find()) continue;
            String name = nm.group(1);

            if (isKeyboardAdaptiveClass(name)) {
                String updated = scalePaddingTop(tag, barScale);
                if (!updated.equals(tag)) {
                    patched = true;
                    m.appendReplacement(sb, Matcher.quoteReplacement(updated));
                }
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
