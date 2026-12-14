package com.ooxxcc.doubaoime;

public final class EvaPaletteTest {

    private static void assertTrue(String name, boolean cond) {
        if (!cond) throw new AssertionError("FAIL: " + name);
    }

    public static void main(String[] args) {
        EvaPalette orig = EvaPalette.forMode(EvaPalette.THEME_ORIGINAL);
        EvaPalette mod = EvaPalette.forMode(EvaPalette.THEME_MODERN);
        EvaPalette mono = EvaPalette.forMode(EvaPalette.THEME_MONO);

        assertTrue("original code", "ORIGINAL".equals(orig.themeCode));
        assertTrue("modern code", "MODERN".equals(mod.themeCode));
        assertTrue("mono code", "MONO".equals(mono.themeCode));

        // 核对 ff.bio/ui/evangelion Modern 核心 Token 精确匹配
        assertTrue("modern ink #09090b", mod.ink == 0xFF09090B);
        assertTrue("modern white #fafafa", mod.text == 0xFFFAFAFA);
        assertTrue("modern yellow #d5b465", mod.yellow == 0xFFD5B465);
        assertTrue("modern red #e0361c", mod.red == 0xFFE0361C);
        assertTrue("modern blue #5a69c4", mod.blue == 0xFF5A69C4);

        // 主题循环顺序 ORIGINAL -> MODERN -> MONO -> ORIGINAL
        assertTrue("cycle 0->1", EvaPalette.nextMode(EvaPalette.THEME_ORIGINAL) == EvaPalette.THEME_MODERN);
        assertTrue("cycle 1->2", EvaPalette.nextMode(EvaPalette.THEME_MODERN) == EvaPalette.THEME_MONO);
        assertTrue("cycle 2->0", EvaPalette.nextMode(EvaPalette.THEME_MONO) == EvaPalette.THEME_ORIGINAL);
        assertTrue("unknown fallback", EvaPalette.normalizeMode(99) == EvaPalette.THEME_ORIGINAL);

        // alpha 混合保持 RGB 不变
        int alphaed = EvaPalette.withAlpha(0xFFFF981A, 0x40);
        assertTrue("withAlpha exact", alphaed == 0x40FF981A);

        System.out.println("EvaPaletteTest OK");
    }
}
