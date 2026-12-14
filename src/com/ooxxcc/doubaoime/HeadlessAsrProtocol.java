package com.ooxxcc.doubaoime;

/**
 * Gboard ↔ 豆包无头语音引擎跨进程协议与纯 Java 辅助逻辑（无 Android 依赖，便于单测）。
 *
 * <p>数据流：Gboard 原生语音 UI -> DoubaoSpeechRecognizerProxy (前台 AudioRecord 16kHz PCM)
 * -> Messenger IPC -> 豆包主进程 DoubaoHeadlessAsrHost (IAsr / SdkImpl，零键盘 UI)
 * -> Messenger IPC -> Gboard RecognizerCallback (onTranscriptionUpdate / onSpeechLevelUpdate)。
 */
public final class HeadlessAsrProtocol {

    public static final String ACTION_HEADLESS_ASR_BIND = "com.ooxxcc.doubaoime.ACTION_HEADLESS_ASR_BIND";
    /** 豆包主进程已导出且免额外权限的 ContentProvider：同步 Binder 唤醒并解冻 HyperOS Greezer，会话期间持引用防中途冻结。 */
    public static final String DOUBAO_PROVIDER_AUTHORITY = "com.bytedance.android.doubaoime.SecShareProviderAuthority";
    public static final String DOUBAO_PROVIDER_CLASS = "com.ss.android.account.share.data.write.provider.SecShareDataProvider";
    public static final String PROVIDER_METHOD_BIND = "com.ooxxcc.doubaoime.BIND_HEADLESS_ASR";
    public static final String PROVIDER_METHOD_STOP = "com.ooxxcc.doubaoime.STOP_HEADLESS_ASR";
    /** 兜底静态 Receiver（仅作次选兼容）。 */
    public static final String DOUBAO_WAKE_RECEIVER = "com.xiaomi.push.service.receivers.MIPushMessageHandler";

    public static final String EXTRA_CLIENT_MESSENGER = "client_messenger";
    public static final String EXTRA_HOST_MESSENGER = "host_messenger";
    public static final String EXTRA_SESSION_ID = "session_id";
    public static final String EXTRA_PCM_BYTES = "pcm_bytes";
    public static final String EXTRA_PCM_LEN = "pcm_len";
    public static final String EXTRA_FORCE_VAD = "force_vad";
    public static final String EXTRA_TOUCH_UP = "touch_up";
    public static final String EXTRA_TEXT = "text";
    public static final String EXTRA_IS_VAD = "is_vad";
    public static final String EXTRA_IS_OFFLINE = "is_offline";
    public static final String EXTRA_ERROR_NAME = "error_name";
    public static final String EXTRA_CONTEXT_INFO = "context_info";
    public static final String EXTRA_ORGANIZE_EVENT = "organize_event";
    public static final String EXTRA_ORGANIZE_CONTENT = "organize_content";
    public static final String EXTRA_NO_REWRITE = "no_rewrite";

    /** 豆包 -> Gboard：通道绑定就绪，msg.replyTo 为豆包侧 Messenger。 */
    public static final int MSG_BOUND = 100;
    /** Gboard -> 豆包：开启新会话（arg1 = sessionId）。 */
    public static final int MSG_START = 101;
    /** Gboard -> 豆包：喂入 PCM 音频块（arg1 = sessionId）。 */
    public static final int MSG_AUDIO = 102;
    /** Gboard -> 豆包：麦克风已停录，等待服务端吐完最终结果（arg1 = sessionId）。 */
    public static final int MSG_STOP = 103;
    /** Gboard -> 豆包：立即中止并丢弃会话（arg1 = sessionId）。 */
    public static final int MSG_CANCEL = 104;

    /** 豆包 -> Gboard：IAsr 引擎建连成功（arg1 = sessionId）。 */
    public static final int MSG_READY = 201;
    /** 豆包 -> Gboard：流式/最终转写结果（arg1 = sessionId, arg2 = isFinish ? 1 : 0）。 */
    public static final int MSG_TEXT = 202;
    /** 豆包 -> Gboard：会话正常结束（arg1 = sessionId）。 */
    public static final int MSG_FINISHED = 203;
    /** 豆包 -> Gboard：会话异常（arg1 = sessionId, arg2 = errorCode）。 */
    public static final int MSG_ERROR = 204;
    /** 豆包 -> Gboard：AI 润色 / 智能整理流式事件（scene.delta / scene.completed / scene.error / abort）。 */
    public static final int MSG_ORGANIZE = 205;

    public static final int SAMPLE_RATE_HZ = 16000;
    /** 每 40ms 一帧：16000 * 2B * 0.04s = 1280 字节，低延迟且远低于 Binder 事务上限。 */
    public static final int FRAME_BYTES = 1280;

    private HeadlessAsrProtocol() {
    }

    /**
     * 将 16-bit little-endian PCM 帧换算为 0..100 音量等级，驱动 Gboard 原生麦克风波形动画。
     */
    public static int computeSpeechLevel(byte[] pcm, int len) {
        if (pcm == null || len < 2) return 0;
        int n = Math.min(len, pcm.length) & ~1;
        if (n < 2) return 0;
        double sumSq = 0.0;
        int samples = n / 2;
        for (int i = 0; i < n; i += 2) {
            short sample = (short) ((pcm[i] & 0xFF) | ((pcm[i + 1] & 0xFF) << 8));
            double norm = sample / 32768.0;
            sumSq += norm * norm;
        }
        double rms = Math.sqrt(sumSq / samples);
        if (rms <= 1e-5) return 0;
        double db = 20.0 * Math.log10(rms); // 典型人声 -45dB .. -6dB
        double scaled = (db + 50.0) * (100.0 / 44.0);
        if (scaled < 0.0) return 0;
        if (scaled > 100.0) return 100;
        return (int) Math.round(scaled);
    }

    /**
     * 全会话流式文本与 AI 润色对齐器：
     *
     * <ol>
     *   <li>豆包 {@code IAsr.a.o(text, isFinish, ...)} 为分段输出：未完成段更新 {@code activeAsr}，
     *       {@code isFinish=true} 时并入 {@code committedAsr}（与豆包原生 {@code z1.d.o / b3} 完全一致）；</li>
     *   <li>会话进行期间始终以 {@code isFinal=false}（composing 态）回传 Gboard，
     *       确保 2-pass/3-pass 强顺滑与最终 {@code deep_text_format_v2} AI 润色（{@code IAsr.a.g}）
     *       到达时能够整段原子替换去口水词，而不会被过早落盘锁死；</li>
     *   <li>会话结束 {@link #flushPendingAsFinal()} 时按优先级
     *       「AI 润色完成稿 &gt; AI 流式润色稿 &gt; 2/3-pass ASR 精修稿」一次性提交 {@code isFinal=true}。</li>
     * </ol>
     */
    public static final class TextStreamTracker {
        private final StringBuilder committedAsr = new StringBuilder();
        private String activeAsr = "";
        private final StringBuilder organizeDelta = new StringBuilder();
        private String organizeCompleted = "";
        private boolean organizeRejected = false;
        private String lastEmittedDisplay = "";
        private boolean anyEmitted = false;
        private boolean finalCommitted = false;

        public static final class Emission {
            public final String text;
            public final boolean isFinal;

            public Emission(String text, boolean isFinal) {
                this.text = text;
                this.isFinal = isFinal;
            }
        }

        public synchronized Emission onDoubaoText(String rawText, boolean isFinish) {
            if (finalCommitted) return null;
            String text = (rawText == null) ? "" : rawText;
            if (text.isEmpty()) {
                return null;
            }
            if (isFinish) {
                committedAsr.append(text);
                activeAsr = "";
            } else {
                activeAsr = text;
            }
            // 若 AI 润色已经开始输出，不再用旧 ASR 回退覆盖润色预览
            if (!organizeRejected && (organizeDelta.length() > 0 || !organizeCompleted.isEmpty())) {
                return null;
            }
            return emitComposingIfChanged(currentAsrText());
        }

        public synchronized Emission onOrganizeEvent(String event, String content, boolean noRewrite) {
            if (finalCommitted || event == null) return null;
            String safeContent = (content == null) ? "" : content;
            if ("scene.delta".equals(event)) {
                if (noRewrite) {
                    organizeRejected = true;
                    return null;
                }
                if (safeContent.isEmpty()) return null;
                organizeDelta.append(safeContent);
                return emitComposingIfChanged(organizeDelta.toString());
            }
            if ("scene.completed".equals(event)) {
                if (noRewrite) {
                    organizeRejected = true;
                    return emitComposingIfChanged(currentAsrText());
                }
                String best = !safeContent.isEmpty() ? safeContent : organizeDelta.toString();
                if (!best.isEmpty()) {
                    organizeCompleted = best;
                    return emitComposingIfChanged(best);
                }
                return null;
            }
            if ("scene.error".equals(event) || "abort".equals(event)) {
                organizeRejected = true;
                return emitComposingIfChanged(currentAsrText());
            }
            return null;
        }

        /**
         * 会话结束时统一按「AI 润色完成稿 > AI 流式润色稿 > 2/3-pass ASR 精修稿」原子落盘一次 {@code isFinal=true}。
         */
        public synchronized Emission flushPendingAsFinal() {
            if (finalCommitted) return null;
            String best = resolveBestFinalText();
            if (best.isEmpty()) {
                return null;
            }
            finalCommitted = true;
            anyEmitted = true;
            lastEmittedDisplay = best;
            return new Emission(best, true);
        }

        private String currentAsrText() {
            if (committedAsr.length() == 0) return activeAsr;
            if (activeAsr.isEmpty()) return committedAsr.toString();
            return committedAsr.toString() + activeAsr;
        }

        private String resolveBestFinalText() {
            if (!organizeRejected) {
                if (!organizeCompleted.isEmpty()) return organizeCompleted;
                if (organizeDelta.length() > 0) return organizeDelta.toString();
            }
            return currentAsrText();
        }

        private Emission emitComposingIfChanged(String display) {
            if (display == null || display.isEmpty()) return null;
            if (display.equals(lastEmittedDisplay)) return null;
            lastEmittedDisplay = display;
            anyEmitted = true;
            return new Emission(display, false);
        }

        public synchronized boolean hasEmittedAny() {
            return anyEmitted;
        }

        public synchronized void reset() {
            committedAsr.setLength(0);
            activeAsr = "";
            organizeDelta.setLength(0);
            organizeCompleted = "";
            organizeRejected = false;
            lastEmittedDisplay = "";
            anyEmitted = false;
            finalCommitted = false;
        }
    }
}
