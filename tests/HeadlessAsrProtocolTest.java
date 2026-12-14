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

        HeadlessAsrProtocol.TextStreamTracker.Emission e1 = tracker.onDoubaoText("你好", false);
        assertTrue(e1 != null && "你好".equals(e1.text) && !e1.isFinal, "first partial");

        // 相同中间结果不重复推送
        assertTrue(tracker.onDoubaoText("你好", false) == null, "dup partial ignored");

        HeadlessAsrProtocol.TextStreamTracker.Emission e2 = tracker.onDoubaoText("你好世界。", true);
        assertTrue(e2 != null && "你好世界。".equals(e2.text) && e2.isFinal, "final emission");
        assertTrue(tracker.flushPendingAsFinal() == null, "nothing left after final");

        // 第二句未收到 isFinish=true 即结束 -> flush 补发 final 不吞字
        HeadlessAsrProtocol.TextStreamTracker.Emission e3 = tracker.onDoubaoText("测试尾巴", false);
        assertTrue(e3 != null && !e3.isFinal, "second partial");
        HeadlessAsrProtocol.TextStreamTracker.Emission e4 = tracker.flushPendingAsFinal();
        assertTrue(e4 != null && "测试尾巴".equals(e4.text) && e4.isFinal, "flushed tail final");
        assertTrue(tracker.hasEmittedAny(), "hasEmittedAny");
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
