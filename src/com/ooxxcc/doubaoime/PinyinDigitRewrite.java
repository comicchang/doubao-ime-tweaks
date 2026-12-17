package com.ooxxcc.doubaoime;

/**
 * 拼音 composing 中触发数字输入时的上屏文本改写决策（纯函数，JVM 可直测）。
 *
 * 豆包在中文拼音未上屏时输入数字（顶行数字键 / 字母键上滑数字 / 数字面板按键），
 * 会先把拼音按首候选汉字上屏再补数字（"x" + "2" -> 上屏 "汉2"）。本类把该类
 * 「候选汉字 + 数字后缀」的提交改写为「原始拼音 + 数字后缀」（-> "x2"），
 * 使 "x256" 按数字后输出 "x256" 而不是 "汉256"。
 *
 * 守卫（全部命中才改写，保证正常选词 / 空格 / 回车 / 中切英提交零改写）：
 * 1. 候选点选（candidateClick）提交绝不改写；
 * 2. 无数字后缀的提交（空格/回车确认、普通候选）不改写；纯数字提交不改写；
 * 3. 未上屏原文必须是纯 ASCII 拼音字母；
 * 4. 数字前缀（候选面）必须是纯 CJK 汉字且不等于原文（防英文候选、原样提交误伤）。
 */
public final class PinyinDigitRewrite {

    private PinyinDigitRewrite() {
    }

    /**
     * @param commitText     引擎本次要上屏的文本
     * @param rawPinyin      当前未上屏的原始拼音（KeyboardJni.getCurrentPreeditCommitText()），无 composing 传 null
     * @param candidateClick 本次提交是否为候选点选（点选绝不改写）
     * @return 改写后的文本；无需改写返回 null
     */
    public static String rewrite(String commitText, String rawPinyin, boolean candidateClick) {
        if (candidateClick) {
            return null;
        }
        if (commitText == null || commitText.isEmpty()) {
            return null;
        }
        if (rawPinyin == null || rawPinyin.isEmpty()) {
            return null;
        }
        if (commitText.equals(rawPinyin)) {
            return null;
        }
        if (!isLatinLetters(rawPinyin)) {
            return null;
        }
        int cut = commitText.length();
        while (cut > 0 && isDigit(commitText.charAt(cut - 1))) {
            cut--;
        }
        if (cut == commitText.length() || cut == 0) {
            return null;
        }
        String head = commitText.substring(0, cut);
        if (head.equalsIgnoreCase(rawPinyin)) {
            return null;
        }
        if (!isCjkIdeographs(head)) {
            return null;
        }
        return rawPinyin + commitText.substring(cut);
    }

    /** 半角 0-9 与全角 ０-９（全角模式数字同样触发本改写）。 */
    static boolean isDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= '０' && c <= '９');
    }

    static boolean isLatinLetters(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))) {
                return false;
            }
        }
        return true;
    }

    /** 仅 CJK 统一汉字（含扩展 A），排除标点/字母/数字候选面。 */
    static boolean isCjkIdeographs(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!((c >= '一' && c <= '鿿') || (c >= '㐀' && c <= '䶿'))) {
                return false;
            }
        }
        return true;
    }
}
