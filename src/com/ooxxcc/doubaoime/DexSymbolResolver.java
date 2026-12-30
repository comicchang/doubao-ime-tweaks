package com.ooxxcc.doubaoime;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 轻量 DEX 字节码符号解析器（纯 Java，无 Android 依赖）。
 *
 * 针对豆包输入法版本升级后混淆方法名漂移（如 1.5.13 中 InputViewRoot 的 c0/E/n1/s0/r1
 * 偏移至 g0/H/w0/t1/x1、ImeService 的 b0 偏移至 l0），按稳定的语义锚点（方法签名 +
 * 字节码常量字符串与跨类调用目标）一次解析全部混淆入口，避免硬编码版本绑定。
 */
public final class DexSymbolResolver {

    static final String DESC_INPUT_VIEW_ROOT =
            "Lcom/bytedance/android/input/keyboard/areacontrol/InputViewRoot;";
    static final String DESC_INPUT_VIEW_MODEL =
            "Lcom/bytedance/android/input/keyboard/areacontrol/InputViewModel;";
    static final String DESC_IME_SERVICE =
            "Lcom/bytedance/android/doubaoime/ImeService;";
    static final String DESC_KEYBOARD_JNI =
            "Lcom/bytedance/android/doubaoime/KeyboardJni;";
    static final String DESC_RESOURCES =
            "Landroid/content/res/Resources;";

    public static final class DoubaoSymbols {
        public final String rootUseEditor;
        public final String rootTargetBarHeight;
        public final String rootRefreshMainArea;
        public final String rootApplyCandidateRefactor;
        public final String rootUpdateCandidateBarHeight;
        public final String imeGetWindowState;

        public DoubaoSymbols(
                String rootUseEditor,
                String rootTargetBarHeight,
                String rootRefreshMainArea,
                String rootApplyCandidateRefactor,
                String rootUpdateCandidateBarHeight,
                String imeGetWindowState) {
            this.rootUseEditor = rootUseEditor;
            this.rootTargetBarHeight = rootTargetBarHeight;
            this.rootRefreshMainArea = rootRefreshMainArea;
            this.rootApplyCandidateRefactor = rootApplyCandidateRefactor;
            this.rootUpdateCandidateBarHeight = rootUpdateCandidateBarHeight;
            this.imeGetWindowState = imeGetWindowState;
        }

        public static DoubaoSymbols empty() {
            return new DoubaoSymbols(null, null, null, null, null, null);
        }

        @Override
        public String toString() {
            return "useEditor=" + rootUseEditor
                    + " barH=" + rootTargetBarHeight
                    + " refreshMain=" + rootRefreshMainArea
                    + " applyCand=" + rootApplyCandidateRefactor
                    + " updateCandH=" + rootUpdateCandidateBarHeight
                    + " winState=" + imeGetWindowState;
        }
    }

    private DexSymbolResolver() {
    }

    public static DoubaoSymbols resolveFromApk(String apkPath) {
        if (apkPath == null || apkPath.isEmpty()) {
            return DoubaoSymbols.empty();
        }
        File file = new File(apkPath);
        if (!file.isFile()) {
            return DoubaoSymbols.empty();
        }
        Builder out = new Builder();
        try (ZipFile zip = new ZipFile(file)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".dex") || name.indexOf('/') >= 0) {
                    continue;
                }
                byte[] dex = readAll(zip.getInputStream(entry), (int) entry.getSize());
                scanDex(dex, out);
                if (out.isComplete()) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        return out.build();
    }

    public static DoubaoSymbols resolveFromDexBytes(byte[] dex) {
        Builder out = new Builder();
        if (dex != null && dex.length >= 112) {
            scanDex(dex, out);
        }
        return out.build();
    }

    private static final class Builder {
        String rootUseEditor;
        String rootTargetBarHeight;
        String rootRefreshMainArea;
        String rootApplyCandidateRefactor;
        String rootUpdateCandidateBarHeight;
        String imeGetWindowState;
        boolean visitedRoot;
        boolean visitedIme;

        boolean isComplete() {
            return visitedRoot && visitedIme;
        }

        DoubaoSymbols build() {
            return new DoubaoSymbols(
                    rootUseEditor,
                    rootTargetBarHeight,
                    rootRefreshMainArea,
                    rootApplyCandidateRefactor,
                    rootUpdateCandidateBarHeight,
                    imeGetWindowState);
        }
    }

    private static void scanDex(byte[] data, Builder out) {
        if (data == null || data.length < 112) return;
        if (data[0] != 'd' || data[1] != 'e' || data[2] != 'x' || data[3] != '\n') return;

        DexReader dex = new DexReader(data);
        int clsSize = dex.classDefsSize;
        int clsOff = dex.classDefsOff;
        for (int ci = 0; ci < clsSize; ci++) {
            int off = clsOff + ci * 32;
            int classIdx = dex.u32(off);
            String cname = dex.type(classIdx);
            if (DESC_INPUT_VIEW_ROOT.equals(cname)) {
                out.visitedRoot = true;
                int classDataOff = dex.u32(off + 24);
                if (classDataOff != 0) {
                    inspectInputViewRoot(dex, classDataOff, out);
                }
            } else if (DESC_IME_SERVICE.equals(cname)) {
                out.visitedIme = true;
                int classDataOff = dex.u32(off + 24);
                if (classDataOff != 0) {
                    inspectImeService(dex, classDataOff, out);
                }
            }
            if (out.isComplete()) {
                return;
            }
        }
    }

    private static void inspectInputViewRoot(DexReader dex, int classDataOff, Builder out) {
        int[] p = {classDataOff};
        int sfCnt = dex.uleb(p);
        int ifCnt = dex.uleb(p);
        int dmCnt = dex.uleb(p);
        int vmCnt = dex.uleb(p);
        dex.skipFields(p, sfCnt);
        dex.skipFields(p, ifCnt);

        for (int kind = 0; kind < 2; kind++) {
            int cnt = (kind == 0) ? dmCnt : vmCnt;
            int methodIdx = 0;
            for (int i = 0; i < cnt; i++) {
                methodIdx += dex.uleb(p);
                dex.uleb(p); // accessFlags
                int codeOff = dex.uleb(p);
                if (codeOff == 0) continue;

                String mName = dex.methodName(methodIdx);
                String proto = dex.methodProto(methodIdx);

                if ("()I".equals(proto)) {
                    CodeRefs refs = dex.scanCode(codeOff);
                    boolean callsIvmBar = refs.calls.contains(DESC_INPUT_VIEW_MODEL + "->a()I")
                            || refs.calls.contains(DESC_INPUT_VIEW_MODEL + "->b()I");
                    if (callsIvmBar) {
                        out.rootTargetBarHeight = mName;
                        for (String call : refs.calls) {
                            if (call.startsWith(DESC_INPUT_VIEW_ROOT + "->") && call.endsWith("()Z")) {
                                out.rootUseEditor = call.substring(
                                        DESC_INPUT_VIEW_ROOT.length() + 2, call.length() - 3);
                                break;
                            }
                        }
                    }
                } else if ("()V".equals(proto)) {
                    CodeRefs refs = dex.scanCode(codeOff);
                    if (refs.strings.contains("applyCandidateRefactorConfig")) {
                        out.rootApplyCandidateRefactor = mName;
                    }
                    if (refs.strings.contains("updateNativeCandidateBarHeight")) {
                        out.rootUpdateCandidateBarHeight = mName;
                    }
                    if (refs.calls.contains(DESC_KEYBOARD_JNI + "->syncPinyinEditorLayout(Z)V")
                            && (refs.calls.contains(DESC_INPUT_VIEW_MODEL + "->p(Z)I")
                            || refs.calls.contains(DESC_INPUT_VIEW_MODEL + "->i(Z)I"))) {
                        out.rootRefreshMainArea = mName;
                    }
                }
            }
        }
    }

    private static void inspectImeService(DexReader dex, int classDataOff, Builder out) {
        int[] p = {classDataOff};
        int sfCnt = dex.uleb(p);
        int ifCnt = dex.uleb(p);
        int dmCnt = dex.uleb(p);
        int vmCnt = dex.uleb(p);
        dex.skipFields(p, sfCnt);
        dex.skipFields(p, ifCnt);

        for (int kind = 0; kind < 2; kind++) {
            int cnt = (kind == 0) ? dmCnt : vmCnt;
            int methodIdx = 0;
            for (int i = 0; i < cnt; i++) {
                methodIdx += dex.uleb(p);
                int access = dex.uleb(p);
                int codeOff = dex.uleb(p);
                if (codeOff == 0 || (access & 0x0008) != 0) continue; // skip static

                String proto = dex.methodProto(methodIdx);
                if (!"()I".equals(proto)) continue;

                CodeRefs refs = dex.scanCode(codeOff);
                if (refs.strings.contains("status_bar_height")) continue;
                if (refs.calls.contains(DESC_RESOURCES + "->getConfiguration()Landroid/content/res/Configuration;")) {
                    out.imeGetWindowState = dex.methodName(methodIdx);
                    return;
                }
            }
        }
    }

    private static final class CodeRefs {
        final Set<String> calls = new HashSet<>();
        final Set<String> strings = new HashSet<>();
    }

    private static final class DexReader {
        final byte[] d;
        final int stringIdsSize, stringIdsOff;
        final int typeIdsSize, typeIdsOff;
        final int protoIdsSize, protoIdsOff;
        final int methodIdsSize, methodIdsOff;
        final int classDefsSize, classDefsOff;

        DexReader(byte[] data) {
            this.d = data;
            this.stringIdsSize = u32(56);
            this.stringIdsOff = u32(60);
            this.typeIdsSize = u32(64);
            this.typeIdsOff = u32(68);
            this.protoIdsSize = u32(72);
            this.protoIdsOff = u32(76);
            this.methodIdsSize = u32(88);
            this.methodIdsOff = u32(92);
            this.classDefsSize = u32(96);
            this.classDefsOff = u32(100);
        }

        int u16(int off) {
            return (d[off] & 0xff) | ((d[off + 1] & 0xff) << 8);
        }

        int u32(int off) {
            return (d[off] & 0xff)
                    | ((d[off + 1] & 0xff) << 8)
                    | ((d[off + 2] & 0xff) << 16)
                    | ((d[off + 3] & 0xff) << 24);
        }

        int uleb(int[] pos) {
            int res = 0;
            int shift = 0;
            int o = pos[0];
            while (true) {
                int b = d[o++] & 0xff;
                res |= (b & 0x7f) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            pos[0] = o;
            return res;
        }

        void skipFields(int[] pos, int count) {
            for (int i = 0; i < count; i++) {
                uleb(pos);
                uleb(pos);
            }
        }

        String string(int idx) {
            if (idx < 0 || idx >= stringIdsSize) return "";
            int off = u32(stringIdsOff + idx * 4);
            int[] p = {off};
            uleb(p); // utf16_size
            int start = p[0];
            int end = start;
            while (end < d.length && d[end] != 0) end++;
            return new String(d, start, end - start, StandardCharsets.UTF_8);
        }

        String type(int idx) {
            if (idx < 0 || idx >= typeIdsSize) return "";
            return string(u32(typeIdsOff + idx * 4));
        }

        String proto(int idx) {
            if (idx < 0 || idx >= protoIdsSize) return "";
            int off = protoIdsOff + idx * 12;
            String ret = type(u32(off + 4));
            int paramsOff = u32(off + 8);
            StringBuilder sb = new StringBuilder();
            sb.append('(');
            if (paramsOff != 0) {
                int len = u32(paramsOff);
                for (int i = 0; i < len; i++) {
                    sb.append(type(u16(paramsOff + 4 + i * 2)));
                }
            }
            sb.append(')').append(ret);
            return sb.toString();
        }

        String methodName(int idx) {
            if (idx < 0 || idx >= methodIdsSize) return "";
            return string(u32(methodIdsOff + idx * 8 + 4));
        }

        String methodProto(int idx) {
            if (idx < 0 || idx >= methodIdsSize) return "";
            return proto(u16(methodIdsOff + idx * 8 + 2));
        }

        String methodFull(int idx) {
            if (idx < 0 || idx >= methodIdsSize) return "";
            int off = methodIdsOff + idx * 8;
            return type(u16(off)) + "->" + string(u32(off + 4)) + proto(u16(off + 2));
        }

        CodeRefs scanCode(int codeOff) {
            CodeRefs refs = new CodeRefs();
            int insnsSize = u32(codeOff + 12);
            int base = codeOff + 16;
            int i = 0;
            while (i < insnsSize) {
                int w0 = u16(base + i * 2);
                if (w0 == 0x0100) {
                    int sz = u16(base + (i + 1) * 2);
                    i += 4 + sz * 2;
                    continue;
                }
                if (w0 == 0x0200) {
                    int sz = u16(base + (i + 1) * 2);
                    i += 2 + sz * 4;
                    continue;
                }
                if (w0 == 0x0300) {
                    int ew = u16(base + (i + 1) * 2);
                    int sz = u32(base + (i + 2) * 2);
                    i += 4 + (sz * ew + 1) / 2;
                    continue;
                }
                int op = w0 & 0xff;
                if (op == 0x1a) {
                    refs.strings.add(string(u16(base + (i + 1) * 2)));
                    i += 2;
                } else if (op == 0x1b) {
                    refs.strings.add(string(u32(base + (i + 1) * 2)));
                    i += 3;
                } else if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)) {
                    refs.calls.add(methodFull(u16(base + (i + 1) * 2)));
                    i += 3;
                } else {
                    i += opcodeWidth(op);
                }
            }
            return refs;
        }
    }

    private static int opcodeWidth(int op) {
        if (op == 0x18) return 5;
        if (op == 0x03 || op == 0x06 || op == 0x09 || op == 0x14 || op == 0x17
                || (op >= 0x24 && op <= 0x26) || (op >= 0x2a && op <= 0x2c)
                || (op >= 0xfa && op <= 0xfd)) {
            return 3;
        }
        if (op == 0x02 || op == 0x05 || op == 0x08 || op == 0x13 || op == 0x15
                || op == 0x16 || op == 0x19 || op == 0x1c || (op >= 0x1f && op <= 0x23)
                || op == 0x29 || (op >= 0x2d && op <= 0x3d)
                || (op >= 0x44 && op <= 0x6d) || (op >= 0x90 && op <= 0xaf)
                || (op >= 0xd0 && op <= 0xe2) || op == 0xfe || op == 0xff) {
            return 2;
        }
        return 1;
    }

    private static byte[] readAll(InputStream in, int sizeHint) throws Exception {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(sizeHint > 0 ? sizeHint : 65536);
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) >= 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }
}
