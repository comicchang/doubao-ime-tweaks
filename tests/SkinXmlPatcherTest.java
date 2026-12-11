package com.local.doubaoime;

/**
 * 纯 JVM 行为单元测试：验证运行期皮肤 XML 补丁器的精确替换与边界保护。
 */
public final class SkinXmlPatcherTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
    }

    public static void main(String[] args) {
        // 1. 仅替换目标 button_switch_123，不触碰其他 ButtonSwitchBoard
        String sample = "<Window>\n"
                + "  <ButtonSwitchBoard target=\"0\" name=\"button_back\" text=\"\\ue31a\" textpadding=\"1,2,3,4\" />\n"
                + "  <ButtonSwitchBoard class=\"cls_button_1234\" target=\"10\"\n"
                + "      text=\"\\ue366\" textpadding=\"0,2,0,0\" name=\"button_switch_123\" />\n"
                + "</Window>";
        String patched = SkinXmlPatcher.patchNumberSymbolXml(sample);
        check(patched != null, "target tag should be patched");
        check(patched.contains("name=\"button_back\" text=\"\\ue31a\" textpadding=\"1,2,3,4\""),
                "unrelated button must stay untouched");
        check(patched.contains("text=\"\\ue327\"") && patched.contains("textpadding=\"0,0,0,0\""),
                "button_switch_123 must get switch glyph and zero padding");
        check(!patched.contains("\\ue366"), "old 1234 glyph should be replaced");

        // 2. 幂等性：再次修补应返回 null
        check(SkinXmlPatcher.patchNumberSymbolXml(patched) == null,
                "already patched xml must be a no-op");

        // 3. 目标标签缺少 textpadding 属性时自动补齐
        String noPadding = "<ButtonSwitchBoard target=\"10\" text=\"\\ue366\" name=\"button_switch_123\"/>";
        String patchedNoPad = SkinXmlPatcher.patchNumberSymbolXml(noPadding);
        check(patchedNoPad != null && patchedNoPad.contains("text=\"\\ue327\"")
                        && patchedNoPad.contains("textpadding=\"0,0,0,0\""),
                "missing textpadding should be inserted cleanly");

        // 4. 不含目标按钮的 XML 返回 null
        String unrelated = "<Window><ButtonChar text=\"Q\" /></Window>";
        check(SkinXmlPatcher.patchNumberSymbolXml(unrelated) == null,
                "unrelated xml must return null");
        check(SkinXmlPatcher.patchNumberSymbolXml(null) == null,
                "null input must return null");

        System.out.println("SkinXmlPatcherTest: 4/4 PASSED");
    }
}
