package com.ooxxcc.doubaoime;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * SwipeDismissGesture 与 ApkSymbolCache 纯 JVM 行为回归测试。
 */
public final class SwipeAndCacheTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        testSwipeDismissGesture();
        testApkSymbolCache();
        System.out.println("SwipeAndCacheTest: ALL PASSED");
    }

    private static void testSwipeDismissGesture() {
        SwipeDismissGesture g = new SwipeDismissGesture();
        float density = 3.0f; // 36dp = 108px
        float slop = 24.0f;

        // 1. 顶栏内单指快速向下滑动超过 36dp -> 触发收起
        g.begin(true, 1, 200f, 100f, 1000L);
        check(!g.onMove(1, 205f, 160f, density, slop, 1060L), "60px < 108px should not trigger yet");
        check(g.onMove(1, 210f, 220f, density, slop, 1120L), "120px vertical swipe should trigger");
        check(g.isConsumed(), "gesture should remain consumed until finger up");
        check(g.finish(), "finish() must report consumed=true");
        check(!g.isConsumed() && !g.isActive(), "finish() must reset state");

        // 2. 顶栏外按下（键盘按键区域）不得触发
        g.begin(false, 1, 200f, 500f, 2000L);
        check(!g.onMove(1, 200f, 700f, density, slop, 2100L), "outside header must never trigger");

        // 3. 候选栏横向滑动不得误触发，且应尽早放弃
        g.begin(true, 1, 200f, 100f, 3000L);
        check(!g.onMove(1, 280f, 110f, density, slop, 3050L), "horizontal scroll must be rejected");
        check(!g.isActive(), "horizontal scroll should deactivate gesture early");

        // 4. 向上滑动不得触发
        g.begin(true, 1, 200f, 100f, 4000L);
        check(!g.onMove(1, 200f, 50f, density, slop, 4050L), "upward swipe must be rejected");

        // 5. 超过 450ms 的慢拖不得触发
        g.begin(true, 1, 200f, 100f, 5000L);
        check(!g.onMove(1, 200f, 300f, density, slop, 5600L), "slow drag > 450ms must not trigger");

        // 6. 多指按下取消未消费手势
        g.begin(true, 1, 200f, 100f, 6000L);
        g.cancelForMultiTouch();
        check(!g.onMove(1, 200f, 300f, density, slop, 6100L), "multitouch cancel must prevent trigger");
    }

    private static void testApkSymbolCache() throws Exception {
        File dir = Files.createTempDirectory("xdoubao_symcache_test").toFile();
        File cache = new File(dir, "ic_wrapper_cache");
        try {
            String stampV1 = ApkSymbolCache.buildStamp(123456L, 9999000L, "1.3");
            String stampV2 = ApkSymbolCache.buildStamp(123999L, 9999999L, "1.3");

            check(ApkSymbolCache.read(cache, stampV1) == null, "missing file should return null");

            // 命中缓存写入与读取
            check(ApkSymbolCache.writeHit(cache, stampV1, "com.bytedance.ImeService", "getIcWrapper"),
                    "writeHit must succeed");
            ApkSymbolCache.Entry hit = ApkSymbolCache.read(cache, stampV1);
            check(hit != null && hit.found
                    && "com.bytedance.ImeService".equals(hit.className)
                    && "getIcWrapper".equals(hit.memberName),
                    "hit entry should round-trip");

            // 宿主 APK 更新（版本戳变化）自动失效
            check(ApkSymbolCache.read(cache, stampV2) == null, "stale stamp must miss cache");

            // 负缓存（FAIL）写入与命中（防止每次冷启重复全量扫描）
            check(ApkSymbolCache.writeFail(cache, stampV2, "not_found"), "writeFail must succeed");
            ApkSymbolCache.Entry fail = ApkSymbolCache.read(cache, stampV2);
            check(fail != null && !fail.found && "not_found".equals(fail.reason),
                    "negative FAIL cache must round-trip");

            // 损坏文件内容安全自愈返回 null
            try (FileOutputStream fos = new FileOutputStream(cache)) {
                fos.write("corrupted\n".getBytes(StandardCharsets.UTF_8));
            }
            check(ApkSymbolCache.read(cache, stampV2) == null, "corrupted file must safely return null");
        } finally {
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) f.delete();
            }
            dir.delete();
        }
    }
}
