package com.ooxxcc.doubaoime;

/**
 * HeadlessAsrProtocol 纯 Java 单元测试（运行于 host JVM）。
 */
public final class HeadlessAsrProtocolTest {

    public static void main(String[] args) {
        testSpeechLevelSilenceAndLoud();
        testTextStreamPartialFinalAndFlush();
        System.out.println("PASS: HeadlessAsrProtocolTest");
    }

    private static void testSpeechLevelSilenceAndLoud() {
        byte[] silence = new byte[1280];
        assertEq(0, HeadlessAsrProtocol.computeSpeechLevel(silence, silence.length), "silence level");

        byte[] loud = new byte[1280];
        for (int i = 0; i < loud.length; i += 2) {
            short v = 24000;
            loud[i] = (byte) (v & 0xFF);
            loud[i + 1] = (byte) ((v >>> 8) & 0xFF);
        }
        int lvl = HeadlessAsrProtocol.computeSpeechLevel(loud, loud.length);
        assertTrue(lvl >= 85 && lvl <= 100, "loud level=" + lvl);
    }

    private static void testTextStreamPartialFinalAndFlush() {
        HeadlessAsrProtocol.TextStreamTracker tracker = new HeadlessAsrProtocol.TextStreamTracker();

        // 1. 多段 ASR 累积在会话结束前保持 composing(isFinal=false)，以便 AI 润色可整段替换
        HeadlessAsrProtocol.TextStreamTracker.Emission e1 = tracker.onDoubaoText("呃你好", false);
        assertTrue(e1 != null && "呃你好".equals(e1.text) && !e1.isFinal, "first partial");
        assertTrue(tracker.onDoubaoText("呃你好", false) == null, "dup partial ignored");

        HeadlessAsrProtocol.TextStreamTracker.Emission e2 = tracker.onDoubaoText("你好世界。", true);
        assertTrue(e2 != null && "你好世界。".equals(e2.text) && !e2.isFinal, "seg1 kept composing");

        HeadlessAsrProtocol.TextStreamTracker.Emission e3 = tracker.onDoubaoText("那个测试一下", false);
        assertTrue(e3 != null && "你好世界。那个测试一下".equals(e3.text) && !e3.isFinal, "seg2 appended");

        // 2. deep_text_format_v2 AI 润色流式 delta + completed 覆盖原口水词并原子落盘
        HeadlessAsrProtocol.TextStreamTracker.Emission d1 = tracker.onOrganizeEvent("scene.delta", "你好世界，", false);
        assertTrue(d1 != null && "你好世界，".equals(d1.text) && !d1.isFinal, "organize delta1");
        HeadlessAsrProtocol.TextStreamTracker.Emission d2 = tracker.onOrganizeEvent("scene.delta", "测试一下。", false);
        assertTrue(d2 != null && "你好世界，测试一下。".equals(d2.text) && !d2.isFinal, "organize delta2");
        HeadlessAsrProtocol.TextStreamTracker.Emission c1 =
                tracker.onOrganizeEvent("scene.completed", "你好世界，测试一下。", false);
        assertTrue(c1 == null, "identical completed deduped");

        HeadlessAsrProtocol.TextStreamTracker.Emission fin = tracker.flushPendingAsFinal();
        assertTrue(fin != null && "你好世界，测试一下。".equals(fin.text) && fin.isFinal, "final polished commit");
        assertTrue(tracker.flushPendingAsFinal() == null, "idempotent final flush");
        assertTrue(tracker.hasEmittedAny(), "hasEmittedAny");

        // 3. no_rewrite=true 时回退提交 2/3-pass ASR 精修结果
        tracker.reset();
        tracker.onDoubaoText("今天天气很好。", true);
        tracker.onOrganizeEvent("scene.completed", "", true);
        HeadlessAsrProtocol.TextStreamTracker.Emission fin2 = tracker.flushPendingAsFinal();
        assertTrue(fin2 != null && "今天天气很好。".equals(fin2.text) && fin2.isFinal, "no_rewrite fallback");
    }

    private static void assertEq(int expected, int actual, String msg) {
        if (expected != actual) {
            throw new AssertionError(msg + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("assertion failed: " + msg);
        }
    }
}
