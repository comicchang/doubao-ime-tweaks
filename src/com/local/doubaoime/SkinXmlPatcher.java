package com.local.doubaoime;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯 Java 皮肤布局 XML 运行期补丁器（零专有资产、可直接在 JVM 单测）：
 * 从宿主输入法自身读取原厂数字符号键盘 XML，仅将 button_switch_123（原「1234」键）的
 * 图标字形替换为键盘切换字形（\ue327）并归零内边距，其余按键与未来版本布局 100% 透传。
 */
public final class SkinXmlPatcher {

    public static final String TARGET_BUTTON_NAME = "button_switch_123";
    public static final String SWITCH_IME_GLYPH = "\\ue327";

    private static final Pattern TAG_PATTERN = Pattern.compile("<ButtonSwitchBoard\\b[^>]*?>", Pattern.DOTALL);
    private static final Pattern TEXT_ATTR = Pattern.compile("\\btext=\"[^\"]*\"");
    private static final Pattern TEXT_PADDING_ATTR = Pattern.compile("\\btextpadding=\"[^\"]*\"");

    private SkinXmlPatcher() {
    }

    /**
     * 对单个数字符号盘 XML 执行精准最小补丁。
     * 若未找到目标按钮或已包含目标图标字形，返回 null 表示无需改写。
     */
    public static String patchNumberSymbolXml(String origXml) {
        if (origXml == null || origXml.isEmpty()) return null;
        Matcher m = TAG_PATTERN.matcher(origXml);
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
