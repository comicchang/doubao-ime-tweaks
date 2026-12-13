package com.ooxxcc.doubaoime;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 基于宿主 APK 版本戳的反射符号缓存（纯 Java，无 Android 依赖，便于 JVM 回归测试）。
 *
 * 借鉴 XGboard 的设计：
 * - 以 hostApkLength:hostApkLastModified:moduleStamp 作为版本戳，宿主更新后自动失效重查；
 * - 写入采用 tmp + rename 原子落盘，读取侧绝不会看到半写文件；
 * - 不仅缓存命中结果，也缓存确定性查找失败（FAIL），避免宿主不兼容时每次弹起键盘重复扫描。
 */
public final class ApkSymbolCache {

    public static final String STATUS_HIT = "HIT";
    public static final String STATUS_FAIL = "FAIL";

    public static final class Entry {
        public final boolean found;
        public final String className;
        public final String memberName;
        public final String reason;

        private Entry(boolean found, String className, String memberName, String reason) {
            this.found = found;
            this.className = className;
            this.memberName = memberName;
            this.reason = reason;
        }

        public static Entry hit(String className, String memberName) {
            return new Entry(true, className, memberName, "");
        }

        public static Entry fail(String reason) {
            return new Entry(false, "", "", reason == null ? "" : reason);
        }
    }

    private ApkSymbolCache() {
    }

    public static String buildStamp(long apkLength, long apkLastModified, String moduleVersion) {
        String ver = (moduleVersion == null || moduleVersion.isEmpty()) ? "0" : moduleVersion.trim();
        return apkLength + ":" + apkLastModified + ":" + ver;
    }

    public static Entry read(File cacheFile, String expectedStamp) {
        if (cacheFile == null || expectedStamp == null || expectedStamp.isEmpty() || !cacheFile.isFile()) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(cacheFile)) {
            byte[] buf = new byte[4096];
            int len = fis.read(buf);
            if (len <= 0) return null;
            String content = new String(buf, 0, len, StandardCharsets.UTF_8);
            String[] lines = content.split("\n", -1);
            if (lines.length < 2 || !expectedStamp.equals(lines[0])) {
                return null;
            }
            if (STATUS_FAIL.equals(lines[1])) {
                String reason = lines.length >= 3 ? lines[2] : "";
                return Entry.fail(reason);
            }
            if (STATUS_HIT.equals(lines[1]) && lines.length >= 4
                    && !lines[2].isEmpty() && !lines[3].isEmpty()) {
                return Entry.hit(lines[2], lines[3]);
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean writeHit(File cacheFile, String stamp, String className, String memberName) {
        if (className == null || className.isEmpty() || memberName == null || memberName.isEmpty()) {
            return false;
        }
        String payload = stamp + "\n" + STATUS_HIT + "\n" + className + "\n" + memberName + "\n";
        return atomicWrite(cacheFile, payload);
    }

    public static boolean writeFail(File cacheFile, String stamp, String reason) {
        String cleanReason = (reason == null) ? "" : reason.replace('\n', ' ').replace('\r', ' ');
        String payload = stamp + "\n" + STATUS_FAIL + "\n" + cleanReason + "\n";
        return atomicWrite(cacheFile, payload);
    }

    private static boolean atomicWrite(File cacheFile, String payload) {
        if (cacheFile == null || payload == null) return false;
        try {
            File parent = cacheFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File tmp = new File(parent, cacheFile.getName() + "." + System.nanoTime() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                fos.write(payload.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            if (!tmp.renameTo(cacheFile)) {
                // 兼容某些文件系统目标存在时 renameTo 返回 false 的情况
                if (cacheFile.exists() && cacheFile.delete() && tmp.renameTo(cacheFile)) {
                    return true;
                }
                tmp.delete();
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
