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
     * 流式文本分段对齐器：将豆包 {@code IAsr.a.o(text, isFinish, ...)} 回调转换为
     * Gboard {@code onTranscriptionUpdate(text, isFinal)} 推送序列，防重复闪烁、防停录丢尾字。
     */
    public static final class TextStreamTracker {
        private String lastPartial = "";
        private boolean anyEmitted = false;

        public static final class Emission {
            public final String text;
            public final boolean isFinal;

            public Emission(String text, boolean isFinal) {
                this.text = text;
                this.isFinal = isFinal;
            }
        }

        public synchronized Emission onDoubaoText(String rawText, boolean isFinish) {
            String text = (rawText == null) ? "" : rawText;
            if (text.isEmpty()) {
                return null;
            }
            if (isFinish) {
                lastPartial = "";
                anyEmitted = true;
                return new Emission(text, true);
            }
            if (text.equals(lastPartial)) {
                return null;
            }
            lastPartial = text;
            anyEmitted = true;
            return new Emission(text, false);
        }

        /**
         * 会话收尾时若仍存在未最终确认的中间文本，自动补发一条 final 确认，避免最后一个词消失。
         */
        public synchronized Emission flushPendingAsFinal() {
            if (lastPartial == null || lastPartial.isEmpty()) {
                return null;
            }
            String pending = lastPartial;
            lastPartial = "";
            anyEmitted = true;
            return new Emission(pending, true);
        }

        public synchronized boolean hasEmittedAny() {
            return anyEmitted;
        }

        public synchronized void reset() {
            lastPartial = "";
            anyEmitted = false;
        }
    }
}
