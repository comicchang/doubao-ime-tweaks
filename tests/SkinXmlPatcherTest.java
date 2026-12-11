package com.local.doubaoime;

/**
 * 纯 JVM 行为单元测试：验证运行期皮肤 XML 补丁器的精确替换、顶部留白缩放、英文零留白与幂等性。
 */
public final class SkinXmlPatcherTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
    }

    public static void main(String[] args) {
        testNumberSymbolPatch();
        testPortraitStylePatch();
        testLandStylePatch();
        testEnglish26LayoutPatch();
        System.out.println("SkinXmlPatcherTest: ALL PASSED");
    }

    private static void testNumberSymbolPatch() {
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

        check(SkinXmlPatcher.patchNumberSymbolXml(patched) == null,
                "already patched xml must be a no-op");

        String noPadding = "<ButtonSwitchBoard target=\"10\" text=\"\\ue366\" name=\"button_switch_123\"/>";
        String patchedNoPad = SkinXmlPatcher.patchNumberSymbolXml(noPadding);
        check(patchedNoPad != null && patchedNoPad.contains("text=\"\\ue327\"")
                        && patchedNoPad.contains("textpadding=\"0,0,0,0\""),
                "missing textpadding should be inserted cleanly");

        check(SkinXmlPatcher.patchNumberSymbolXml("<Window><ButtonChar text=\"Q\" /></Window>") == null,
                "unrelated xml must return null");
        check(SkinXmlPatcher.patchNumberSymbolXml(null) == null,
                "null input must return null");
    }

    private static void testPortraitStylePatch() {
        String sample = "<Window>\n"
                + "    <Class name=\"cls_input_kbd_adaptive\" padding_decimal=\"0,0,0,0\" padding1x=\"0,57,0,1.25\" />\n"
                + "    <Class name=\"cls_input_kbd_adaptive_editor\" padding_decimal=\"0,0,0,0\" padding1x=\"0,51,0,1.25\" />\n"
                + "    <Class name=\"cls_input_kbd9_adaptive\" padding_decimal=\"0,0,0,0\" padding1x=\"0,57,0,3.25\" />\n"
                + "    <Class name=\"cls_input_kbd9_adaptive_editor\" padding_decimal=\"0,0,0,0\" padding1x=\"0,51,0,3.25\" />\n"
                + "    <Class name=\"cls_input_kbd\" mouse=\"false\" class=\"cls_default_bk\" width=\"match_parent\" height=\"match_parent\"\n"
                + "        class_adaptive=\"cls_input_kbd_adaptive, cls_input_kbd_inset_adaptive\" />\n"
                + "    <Class name=\"cls_other\" padding1x=\"8,10,2.25,0\" />\n"
                + "</Window>";

        String patched = SkinXmlPatcher.patchStyleXml(sample, 0.80f, true);
        check(patched != null, "portrait style should be patched");
        check(patched.contains("name=\"cls_input_kbd_adaptive\" padding_decimal=\"0,0,0,0\" padding1x=\"0,45.6,0,1.25\""),
                "cls_input_kbd_adaptive top padding should scale 57 -> 45.6");
        check(patched.contains("name=\"cls_input_kbd_adaptive_editor\" padding_decimal=\"0,0,0,0\" padding1x=\"0,40.8,0,1.25\""),
                "cls_input_kbd_adaptive_editor top padding should scale 51 -> 40.8");
        check(patched.contains("name=\"cls_input_kbd9_adaptive\" padding_decimal=\"0,0,0,0\" padding1x=\"0,45.6,0,3.25\""),
                "cls_input_kbd9_adaptive should preserve bottom 3.25");
        check(patched.contains("name=\"cls_input_kbd9_adaptive_editor\" padding_decimal=\"0,0,0,0\" padding1x=\"0,40.8,0,3.25\""),
                "cls_input_kbd9_adaptive_editor should scale 51 -> 40.8");
        check(patched.contains("name=\"cls_input_kbd_en_adaptive\" padding_decimal=\"0,0,0,0\" padding1x=\"0,0,0,1.25\""),
                "en adaptive clone must have zero top padding and keep bottom 1.25");
        check(patched.contains("name=\"cls_input_kbd_en\"")
                        && patched.contains("class=\"cls_default_bk\"")
                        && patched.contains("class_adaptive=\"cls_input_kbd_en_adaptive, cls_input_kbd_inset_adaptive\""),
                "en board class clone must keep default background and inset adaptive");
        check(patched.contains("name=\"cls_other\" padding1x=\"8,10,2.25,0\""),
                "unrelated class must remain untouched");

        // 仅英文零留白、中文不缩放
        String enOnly = SkinXmlPatcher.patchStyleXml(sample, 1.0f, true);
        check(enOnly != null, "en-only patch should succeed");
        check(enOnly.contains("name=\"cls_input_kbd_adaptive\" padding_decimal=\"0,0,0,0\" padding1x=\"0,57,0,1.25\""),
                "cn padding must remain 57 when scale=1.0");
        check(enOnly.contains("name=\"cls_input_kbd_en_adaptive\" padding_decimal=\"0,0,0,0\" padding1x=\"0,0,0,1.25\""),
                "en adaptive class should still be injected");
        check(SkinXmlPatcher.patchStyleXml(enOnly, 1.0f, true) == null,
                "en-only patch must be idempotent");

        // 都关闭返回 null
        check(SkinXmlPatcher.patchStyleXml(sample, 1.0f, false) == null,
                "disabled patch must return null");
    }

    private static void testLandStylePatch() {
        String land = "<Window>\n"
                + "    <Class name=\"cls_input_kbd_adaptive\" padding1x=\"0,50,0,0\" padding_decimal=\"0,0,0,0\" />\n"
                + "    <Class name=\"cls_input_kbd_adaptive_editor\" padding1x=\"0,50,0,0\" padding_decimal=\"0,0,0,0\" />\n"
                + "</Window>";
        String patched = SkinXmlPatcher.patchStyleXml(land, 0.80f, true);
        check(patched != null, "land style should be patched");
        check(patched.contains("name=\"cls_input_kbd_adaptive\" padding1x=\"0,40,0,0\""),
                "land 50 -> 40");
        check(patched.contains("name=\"cls_input_kbd_en_adaptive\" padding1x=\"0,0,0,0\""),
                "land en adaptive should have 0,0,0,0");
    }

    private static void testEnglish26LayoutPatch() {
        String en26 = "<Window>\n"
                + "    <English26Layout name=\"input_kbd_english26\" class=\"cls_input_kbd\"\n"
                + "        can_slide_cursor=\"true\">\n"
                + "    </English26Layout>\n"
                + "</Window>";
        String patched = SkinXmlPatcher.patchEnglish26LayoutXml(en26, true);
        check(patched != null && patched.contains("class=\"cls_input_kbd_en\""),
                "English26Layout class should switch to cls_input_kbd_en");
        check(SkinXmlPatcher.patchEnglish26LayoutXml(patched, true) == null,
                "English26Layout patch must be idempotent");
        check(SkinXmlPatcher.patchEnglish26LayoutXml(en26, false) == null,
                "disabled English26Layout patch must return null");
    }
}
