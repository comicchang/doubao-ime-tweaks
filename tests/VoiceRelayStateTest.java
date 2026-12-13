package com.ooxxcc.doubaoime;

/**
 * VoiceRelayState 纯 JVM 行为回归测试：正常桥接、TTL 过期、一次性消费、无上屏取消、
 * 多段口述不误切、超时自动失效与重复 arm 覆盖。
 */
public final class VoiceRelayStateTest {

    private static final long T = 1000L; // 任意时间基准

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        testNormalBridge();
        testTtlExpiry();
        testOneShotConsume();
        testNoCommitCancels();
        testMultiSentenceNoEarlyReturn();
        testSessionTimeout();
        testRearmAOverrides();
        testPanelCloseAfterCommit();
        testBlankAndEmptyGuards();
        System.out.println("VoiceRelayStateTest: ALL PASSED");
    }

    private static void testNormalBridge() {
        VoiceRelayState s = new VoiceRelayState();
        check(s.arm("gboard_id", "hyper_bar", T), "arm should succeed");
        VoiceRelayState.Pending p = s.consumePending(T + 100);
        check(p != null, "pending should be consumable within TTL");
        check("gboard_id".equals(p.returnImeId), "return ime id must be preserved");
        check("hyper_bar".equals(p.triggerSource), "trigger source must be preserved");
        check(s.startSession(p.returnImeId, T + 200), "session should start");
        check(s.hasActiveSession(T + 300), "session active right after start");

        s.onCommitText("你好世界", T + 500);
        check(!s.shouldReturnNow(T + 800), "must wait for quiet debounce after commit");
        check(s.shouldReturnNow(T + 500 + VoiceRelayState.QUIET_RETURN_DEBOUNCE_MS),
                "should return once commit has been quiet for debounce window");
        check("gboard_id".equals(s.activeReturnImeId(T + 1600)), "return id still available");

        s.clearSession();
        check(!s.hasActiveSession(T + 1700), "clearSession must end session");
        check(s.activeReturnImeId(T + 1700) == null, "cleared session has no return id");
        check(!s.shouldReturnNow(T + 5000), "cleared session must never auto return");
    }

    private static void testTtlExpiry() {
        VoiceRelayState s = new VoiceRelayState();
        check(s.arm("gboard_id", "mic", T), "arm ok");
        check(s.consumePending(T + VoiceRelayState.PENDING_TTL_MS) != null,
                "still valid at exact TTL boundary");
        check(s.arm("gboard_id", "mic", T), "re-arm ok");
        check(s.consumePending(T + VoiceRelayState.PENDING_TTL_MS + 1) == null,
                "expired token must not be consumable");
        check(s.peekPending(T + VoiceRelayState.PENDING_TTL_MS + 2) == null,
                "expired token must be dropped");
        check(!s.startSession(null, T), "null return id rejected");
        check(!s.startSession("", T), "empty return id rejected");
    }

    private static void testOneShotConsume() {
        VoiceRelayState s = new VoiceRelayState();
        check(s.arm("gboard_id", "mic", T), "arm ok");
        check(s.consumePending(T + 10) != null, "first consume wins");
        check(s.consumePending(T + 11) == null, "second consume must be empty");
    }

    private static void testNoCommitCancels() {
        VoiceRelayState s = new VoiceRelayState();
        check(s.startSession("gboard_id", T), "session start");
        s.onVoicePanelClosed(T + 200);
        check(!s.shouldReturnNow(T + 200), "no committed text means no auto return");
        check(!s.hasActiveSession(T + 201), "closing without speech cancels the session");
    }

    private static void testMultiSentenceNoEarlyReturn() {
        VoiceRelayState s = new VoiceRelayState();
        check(s.startSession("gboard_id", T), "session start");
        s.onCommitText("第一句", T + 100);
        check(!s.shouldReturnNow(T + 700), "700ms quiet is not enough");
        s.onCommitText("第二句", T + 700);
        check(!s.shouldReturnNow(T + 1200), "second sentence must restart debounce window");
        check(!s.shouldReturnNow(T + 700 + VoiceRelayState.QUIET_RETURN_DEBOUNCE_MS - 1),
                "just before debounce must still wait");
        check(s.shouldReturnNow(T + 700 + VoiceRelayState.QUIET_RETURN_DEBOUNCE_MS),
                "returns after quiet window following last commit");
    }

    private static void testSessionTimeout() {
        VoiceRelayState s = new VoiceRelayState();
        check(s.startSession("gboard_id", T), "session start");
        s.onCommitText("你好", T + 100);
        check(s.hasActiveSession(T + VoiceRelayState.SESSION_MAX_MS), "still alive at max boundary");
        check(!s.hasActiveSession(T + VoiceRelayState.SESSION_MAX_MS + 1),
                "session must expire after max lifetime");
        check(!s.shouldReturnNow(T + VoiceRelayState.SESSION_MAX_MS + 2),
                "expired session must never auto return");
    }

    private static void testRearmAOverrides() {
        VoiceRelayState s = new VoiceRelayState();
        check(s.arm("gboard_a", "mic", T), "arm a");
        check(s.arm("gboard_b", "hyper_bar", T + 5), "arm b overrides");
        VoiceRelayState.Pending p = s.consumePending(T + 10);
        check(p != null && "gboard_b".equals(p.returnImeId), "latest arm wins");
        check("hyper_bar".equals(p.triggerSource), "latest trigger source wins");
        check(!s.arm("", "x", T + 20), "empty arm must be rejected");
        check(!s.arm(null, "x", T + 20), "null arm must be rejected");
    }

    private static void testPanelCloseAfterCommit() {
        VoiceRelayState s = new VoiceRelayState();
        check(s.startSession("gboard_id", T), "session start");
        s.onCommitText("已完成", T + 100);
        check(!s.shouldReturnNow(T + 150), "panel still open, debounce not elapsed");
        s.onVoicePanelClosed(T + 200);
        check(s.shouldReturnNow(T + 200), "panel close after commit should return immediately");
    }

    private static void testBlankAndEmptyGuards() {
        VoiceRelayState s = new VoiceRelayState();
        check(s.startSession("gboard_id", T), "session start");
        s.onCommitText("", T + 10);
        s.onCommitText("   ", T + 20);
        s.onCommitText(null, T + 30);
        check(!s.shouldReturnNow(T + 5000), "blank commits must not arm auto return");
        check(!s.hasCommittedText(), "blank commits must not count as text on screen");
    }
}
