package com.ooxxcc.doubaoime;

/**
 * PinyinDigitRewrite 决策回归测试：
 * 覆盖「拼音 + 数字 -> 原字母 + 数字」改写与全部防误伤守卫。
 */
public final class PinyinDigitRewriteTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void eq(String expected, String actual, String msg) {
        check(expected == null ? actual == null : expected.equals(actual),
                msg + " expected=" + expected + " actual=" + actual);
    }

    public static void main(String[] args) {
        // ===== 主诉求：拼音 composing 中按数字，输出 原字母+数字 =====
        eq("x2", PinyinDigitRewrite.rewrite("汉2", "x", false), "单字母+单数字");
        eq("x256", PinyinDigitRewrite.rewrite("汉256", "x", false), "单字母+多位数字合并提交");
        eq("nihao2", PinyinDigitRewrite.rewrite("你好2", "nihao", false), "多音节整词+数字");
        eq("xian2", PinyinDigitRewrite.rewrite("西安2", "xian", false), "带分隔符拼音（已 strip）");
        eq("X2", PinyinDigitRewrite.rewrite("汉2", "X", false), "大写原字母保持原样");
        eq("x２", PinyinDigitRewrite.rewrite("汉２", "x", false), "全角数字后缀同样改写");

        // ===== 守卫 1：候选点选绝不改写 =====
        eq(null, PinyinDigitRewrite.rewrite("汉2", "x", true), "候选点选不改写");
        eq(null, PinyinDigitRewrite.rewrite("汉", "x", true), "候选点选普通词不改写");

        // ===== 守卫 2：空格/回车/普通候选提交不改写 =====
        eq(null, PinyinDigitRewrite.rewrite("汉", "x", false), "无数字后缀（空格/回车确认）不改写");
        eq(null, PinyinDigitRewrite.rewrite("你好", "nihao", false), "整词确认不改写");
        eq(null, PinyinDigitRewrite.rewrite("2", "x", false), "纯数字提交不改写");
        eq(null, PinyinDigitRewrite.rewrite("256", "x", false), "纯多位数字提交不改写");
        eq(null, PinyinDigitRewrite.rewrite("", "x", false), "空提交不改写");

        // ===== 守卫 3：原文必须是纯拼音字母 =====
        eq(null, PinyinDigitRewrite.rewrite("汉2", null, false), "无 composing 不改写");
        eq(null, PinyinDigitRewrite.rewrite("汉2", "", false), "空 composing 不改写");
        eq(null, PinyinDigitRewrite.rewrite("汉2", "你hao", false), "半候选含汉字的 composing 不改写");
        eq(null, PinyinDigitRewrite.rewrite("汉2", "x2", false), "composing 含数字不改写");

        // ===== 守卫 4：候选面必须是纯 CJK 汉字 =====
        eq(null, PinyinDigitRewrite.rewrite("iphone2", "iph", false), "英文候选不改写（防误伤自动更正）");
        eq(null, PinyinDigitRewrite.rewrite("小米SU72", "xiaomi", false), "混合字母数字候选不改写");
        eq(null, PinyinDigitRewrite.rewrite("汉。2", "x", false), "候选面含标点不改写");
        eq(null, PinyinDigitRewrite.rewrite("x2", "x", false), "原样+数字（英文路径）不改写");
        eq(null, PinyinDigitRewrite.rewrite("X2", "x", false), "原样大小写变体不改写");
        eq(null, PinyinDigitRewrite.rewrite("x", "x", false), "原样提交不改写");

        // ===== 字符类工具 =====
        check(PinyinDigitRewrite.isDigit('0') && PinyinDigitRewrite.isDigit('9'), "半角数字");
        check(PinyinDigitRewrite.isDigit('０') && PinyinDigitRewrite.isDigit('９'), "全角数字");
        check(!PinyinDigitRewrite.isDigit('a') && !PinyinDigitRewrite.isDigit('。'), "非数字字符");
        check(PinyinDigitRewrite.isLatinLetters("xian"), "小写字母");
        check(PinyinDigitRewrite.isLatinLetters("Xian"), "大小写字母");
        check(!PinyinDigitRewrite.isLatinLetters("xi'an"), "分隔符不是字母");
        check(!PinyinDigitRewrite.isLatinLetters("x2"), "数字不是字母");
        check(PinyinDigitRewrite.isCjkIdeographs("你好"), "汉字");
        check(!PinyinDigitRewrite.isCjkIdeographs("你好。"), "含标点不是汉字面");
        check(!PinyinDigitRewrite.isCjkIdeographs("汉a"), "含字母不是汉字面");

        System.out.println("PinyinDigitRewriteTest: ALL PASSED");
    }
}
