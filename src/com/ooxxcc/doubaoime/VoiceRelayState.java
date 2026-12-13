package com.ooxxcc.doubaoime;

/**
 * Gboard → 豆包语音桥接的纯 Java 状态机（零 {@code android.*} 依赖，可在主机 JVM 直接单测）。
 *
 * <p>两段状态：
 * <ul>
 *   <li><b>pending 令牌</b>：Gboard 侧在切换输入法前写入待消费的 {@code return_ime_id}，
 *       豆包侧在新键盘视图弹起时一次性消费；超时（默认 8s）或重复 arm 即覆盖/失效。</li>
 *   <li><b>active 会话</b>：豆包侧消费成功后开启，记录语音上屏时刻；面板关闭或上屏后静默
 *       900ms 触发一次切回，最多存活 90s 防止忘记关闭导致后续误切。</li>
 * </ul>
 *
 * 所有方法均为 {@code synchronized}，且时间统一由调用方传入 {@code SystemClock.uptimeMillis()}，
 * 便于测试注入时间而无需 sleep。状态机自身不做任何 IO。
 */
public final class VoiceRelayState {

    /** pending 令牌有效期。 */
    public static final long PENDING_TTL_MS = 8000L;
    /** active 会话最大存活时间（防止用户长时间停留在豆包导致后续误切回）。 */
    public static final long SESSION_MAX_MS = 90000L;
    /** 识别文本上屏后的静默收尾窗口（避免连说两句被中途打断）。 */
    public static final long QUIET_RETURN_DEBOUNCE_MS = 900L;

    /** 一次待消费的桥接令牌（不可变快照）。 */
    public static final class Pending {
        public final String returnImeId;
        public final String triggerSource;
        public final long armedAtMs;

        Pending(String returnImeId, String triggerSource, long armedAtMs) {
            this.returnImeId = returnImeId;
            this.triggerSource = triggerSource;
            this.armedAtMs = armedAtMs;
        }
    }

    private Pending pending;

    private String sessionReturnImeId;
    private long sessionStartMs;
    private long lastCommitMs;
    private boolean sawCommit;
    private boolean panelClosed;

    // ---------------------------------------------------------------- pending

    /**
     * 写入（覆盖）待消费令牌。空的 returnImeId 视为无效 arm，返回 false 且不改动现有令牌。
     */
    public synchronized boolean arm(String returnImeId, String triggerSource, long nowMs) {
        if (returnImeId == null || returnImeId.isEmpty()) return false;
        pending = new Pending(returnImeId, triggerSource == null ? "" : triggerSource, nowMs);
        return true;
    }

    /** 只读查看当前有效令牌（诊断用，不消费）。过期自动清除。 */
    public synchronized Pending peekPending(long nowMs) {
        expirePending(nowMs);
        return pending;
    }

    /** 原子读取并消费令牌；无令牌或已过期返回 null，且同一令牌只会被成功消费一次。 */
    public synchronized Pending consumePending(long nowMs) {
        expirePending(nowMs);
        Pending p = pending;
        pending = null;
        return p;
    }

    private void expirePending(long nowMs) {
        if (pending != null && nowMs - pending.armedAtMs > PENDING_TTL_MS) {
            pending = null;
        }
    }

    // ---------------------------------------------------------------- session

    /**
     * 开启一次豆包侧接力会话。重复开启会重置所有会话状态（新令牌覆盖旧会话）。
     *
     * @return returnImeId 合法则 true
     */
    public synchronized boolean startSession(String returnImeId, long nowMs) {
        if (returnImeId == null || returnImeId.isEmpty()) return false;
        sessionReturnImeId = returnImeId;
        sessionStartMs = nowMs;
        lastCommitMs = 0L;
        sawCommit = false;
        panelClosed = false;
        return true;
    }

    /** 会话是否仍然有效（超时会自动清除并返回 false）。 */
    public synchronized boolean hasActiveSession(long nowMs) {
        return !expireSession(nowMs) && sessionReturnImeId != null;
    }

    /** 当前会话要切回的 IME ID；无有效会话返回 null。 */
    public synchronized String activeReturnImeId(long nowMs) {
        if (expireSession(nowMs)) return null;
        return sessionReturnImeId;
    }

    /** 是否已有识别文本上屏（仅诊断/面板判定用）。 */
    public synchronized boolean hasCommittedText() {
        return sawCommit;
    }

    /** 记录一次上屏文本；空白文本忽略（部分输入法会提交空串）。线程安全。 */
    public synchronized void onCommitText(String text, long nowMs) {
        if (sessionReturnImeId == null) return;
        if (text == null || text.trim().isEmpty()) return;
        sawCommit = true;
        lastCommitMs = nowMs;
        panelClosed = false;
    }

    /**
     * 通知语音面板/语音键盘已关闭。
     *
     * <p>已有文本上屏：立即满足切回条件；尚未上屏：视为用户放弃本次语音，直接取消会话，
     * 避免后续无关的上屏误触发切回。
     */
    public synchronized void onVoicePanelClosed(long nowMs) {
        if (sessionReturnImeId == null) return;
        if (!sawCommit) {
            clearSession();
            return;
        }
        panelClosed = true;
        if (nowMs < lastCommitMs) lastCommitMs = nowMs;
    }

    /** 是否应当立刻切回：已上屏且（面板已关闭 或 静默超过 900ms）。 */
    public synchronized boolean shouldReturnNow(long nowMs) {
        if (expireSession(nowMs)) return false;
        if (sessionReturnImeId == null || !sawCommit) return false;
        return panelClosed || (nowMs - lastCommitMs >= QUIET_RETURN_DEBOUNCE_MS);
    }

    /** 清空一次会话（不影响 pending 令牌）。 */
    public synchronized void clearSession() {
        sessionReturnImeId = null;
        sessionStartMs = 0L;
        lastCommitMs = 0L;
        sawCommit = false;
        panelClosed = false;
    }

    /** 清空全部状态（pending + session），用于输入视图结束后的兜底。 */
    public synchronized void clear() {
        pending = null;
        clearSession();
    }

    private boolean expireSession(long nowMs) {
        if (sessionReturnImeId == null) return false;
        if (nowMs - sessionStartMs > SESSION_MAX_MS) {
            clearSession();
            return true;
        }
        return false;
    }
}
