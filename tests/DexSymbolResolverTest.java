package com.ooxxcc.doubaoime;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * DexSymbolResolver 行为测试：
 * 1. 验证任意重命名混淆方法（模拟 1.5.12 与 1.5.13 及未来版本）均可按语义锚点精准解析；
 * 2. 验证无效/缺失 APK 与畸形字节流安全返回空结果不抛异常；
 * 3. 若传入 DOUBAO_APK 环境变量，则额外验证真实宿主 APK 全量 6 个符号解析命中。
 */
public final class DexSymbolResolverTest {

    public static void main(String[] args) {
        testMissingAndMalformed();
        testSyntheticDex("g0", "H", "w0", "t1", "x1", "l0");
        testSyntheticDex("z9", "Q", "m2", "k8", "p3", "r7");

        String realApk = System.getenv("DOUBAO_APK");
        if (realApk != null && !realApk.isEmpty()) {
            DexSymbolResolver.DoubaoSymbols syms = DexSymbolResolver.resolveFromApk(realApk);
            assertEq("real.useEditor", "g0", syms.rootUseEditor);
            assertEq("real.barH", "H", syms.rootTargetBarHeight);
            assertEq("real.refreshMain", "w0", syms.rootRefreshMainArea);
            assertEq("real.applyCand", "t1", syms.rootApplyCandidateRefactor);
            assertEq("real.updateCandH", "x1", syms.rootUpdateCandidateBarHeight);
            assertEq("real.winState", "l0", syms.imeGetWindowState);
            System.out.println("DexSymbolResolverTest real APK PASS: " + syms);
        }
        System.out.println("DexSymbolResolverTest PASS");
    }

    private static void testMissingAndMalformed() {
        DexSymbolResolver.DoubaoSymbols empty1 = DexSymbolResolver.resolveFromApk(null);
        DexSymbolResolver.DoubaoSymbols empty2 = DexSymbolResolver.resolveFromApk("/nonexistent/does_not_exist.apk");
        DexSymbolResolver.DoubaoSymbols empty3 = DexSymbolResolver.resolveFromDexBytes(new byte[]{1, 2, 3});
        assertNull("null apk", empty1.rootUseEditor);
        assertNull("missing apk", empty2.rootTargetBarHeight);
        assertNull("bad dex", empty3.imeGetWindowState);
    }

    private static void testSyntheticDex(
            String useEditor, String barH, String refreshMain,
            String applyCand, String updateCandH, String winState) {
        byte[] dex = buildSyntheticDoubaoDex(useEditor, barH, refreshMain, applyCand, updateCandH, winState);
        DexSymbolResolver.DoubaoSymbols syms = DexSymbolResolver.resolveFromDexBytes(dex);
        assertEq("useEditor", useEditor, syms.rootUseEditor);
        assertEq("barH", barH, syms.rootTargetBarHeight);
        assertEq("refreshMain", refreshMain, syms.rootRefreshMainArea);
        assertEq("applyCand", applyCand, syms.rootApplyCandidateRefactor);
        assertEq("updateCandH", updateCandH, syms.rootUpdateCandidateBarHeight);
        assertEq("winState", winState, syms.imeGetWindowState);
    }

    private static byte[] buildSyntheticDoubaoDex(
            String useEditor, String barH, String refreshMain,
            String applyCand, String updateCandH, String winState) {
        MiniDexBuilder b = new MiniDexBuilder();
        String root = DexSymbolResolver.DESC_INPUT_VIEW_ROOT;
        String ivm = DexSymbolResolver.DESC_INPUT_VIEW_MODEL;
        String ime = DexSymbolResolver.DESC_IME_SERVICE;
        String jni = DexSymbolResolver.DESC_KEYBOARD_JNI;
        String res = DexSymbolResolver.DESC_RESOURCES;
        String cfg = "Landroid/content/res/Configuration;";

        int mIvmA = b.method(ivm, "a", "I");
        int mIvmP = b.method(ivm, "p", "I", "Z");
        int mSync = b.method(jni, "syncPinyinEditorLayout", "V", "Z");
        int mGetCfg = b.method(res, "getConfiguration", cfg);
        int mRootUseEditor = b.method(root, useEditor, "Z");

        // InputViewRoot: barH()I calls useEditor()Z and InputViewModel.a()I
        b.addClassMethod(root, barH, "I", new String[0], 0x1,
                new short[]{0x006e, (short) mRootUseEditor, 0, 0x0071, (short) mIvmA, 0, 0x000f});
        // InputViewRoot: unrelated ()I (should be ignored)
        b.addClassMethod(root, "K", "I", new String[0], 0x1, new short[]{0x000f});
        // InputViewRoot: refreshMain()V calls syncPinyinEditorLayout(Z)V and InputViewModel.p(Z)I
        b.addClassMethod(root, refreshMain, "V", new String[0], 0x1,
                new short[]{0x006e, (short) mSync, 0, 0x0071, (short) mIvmP, 0, 0x000e});
        // InputViewRoot: applyCand()V has const-string "applyCandidateRefactorConfig"
        int sApply = b.str("applyCandidateRefactorConfig");
        b.addClassMethod(root, applyCand, "V", new String[0], 0x1,
                new short[]{0x001a, (short) sApply, 0x000e});
        // InputViewRoot: updateCandH()V has const-string "updateNativeCandidateBarHeight"
        int sUpdate = b.str("updateNativeCandidateBarHeight");
        b.addClassMethod(root, updateCandH, "V", new String[0], 0x1,
                new short[]{0x001a, (short) sUpdate, 0x000e});

        // ImeService: P()I has "status_bar_height" (should be skipped)
        int sStatus = b.str("status_bar_height");
        b.addClassMethod(ime, "P", "I", new String[0], 0x1,
                new short[]{0x001a, (short) sStatus, 0x006e, (short) mGetCfg, 0, 0x000f});
        // ImeService: winState()I calls Resources.getConfiguration() without status_bar_height
        b.addClassMethod(ime, winState, "I", new String[0], 0x1,
                new short[]{0x006e, (short) mGetCfg, 0, 0x000f});

        return b.build();
    }

    private static void assertEq(String label, String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void assertNull(String label, Object actual) {
        if (actual != null) {
            throw new AssertionError(label + ": expected null, got " + actual);
        }
    }

    /** 最小合成 DEX 构造器，仅填充 string/type/proto/method/class_def/code_item。 */
    private static final class MiniDexBuilder {
        final List<String> strings = new ArrayList<>();
        final Map<String, Integer> strMap = new HashMap<>();
        final List<Integer> types = new ArrayList<>();
        final Map<String, Integer> typeMap = new HashMap<>();
        final List<int[]> protos = new ArrayList<>(); // [shortyStr, retType, paramTypes...]
        final Map<String, Integer> protoMap = new HashMap<>();
        final List<int[]> methods = new ArrayList<>(); // [clsType, protoIdx, nameStr]
        final Map<String, Integer> methodMap = new HashMap<>();
        final Map<String, List<MethodDef>> classMethods = new HashMap<>();

        static final class MethodDef {
            final int methodIdx;
            final int access;
            final short[] insns;
            MethodDef(int methodIdx, int access, short[] insns) {
                this.methodIdx = methodIdx;
                this.access = access;
                this.insns = insns;
            }
        }

        int str(String s) {
            Integer id = strMap.get(s);
            if (id != null) return id;
            int idx = strings.size();
            strings.add(s);
            strMap.put(s, idx);
            return idx;
        }

        int type(String desc) {
            Integer id = typeMap.get(desc);
            if (id != null) return id;
            int sid = str(desc);
            int idx = types.size();
            types.add(sid);
            typeMap.put(desc, idx);
            return idx;
        }

        int proto(String retDesc, String... paramDescs) {
            String key = retDesc + Arrays.toString(paramDescs);
            Integer id = protoMap.get(key);
            if (id != null) return id;
            StringBuilder shorty = new StringBuilder();
            shorty.append(shortyChar(retDesc));
            int[] rec = new int[2 + paramDescs.length];
            rec[1] = type(retDesc);
            for (int i = 0; i < paramDescs.length; i++) {
                shorty.append(shortyChar(paramDescs[i]));
                rec[2 + i] = type(paramDescs[i]);
            }
            rec[0] = str(shorty.toString());
            int idx = protos.size();
            protos.add(rec);
            protoMap.put(key, idx);
            return idx;
        }

        private static char shortyChar(String desc) {
            return (desc.startsWith("L") || desc.startsWith("[")) ? 'L' : desc.charAt(0);
        }

        int method(String clsDesc, String name, String retDesc, String... paramDescs) {
            int ct = type(clsDesc);
            int pi = proto(retDesc, paramDescs);
            int ni = str(name);
            String key = ct + ":" + pi + ":" + ni;
            Integer id = methodMap.get(key);
            if (id != null) return id;
            int idx = methods.size();
            methods.add(new int[]{ct, pi, ni});
            methodMap.put(key, idx);
            return idx;
        }

        void addClassMethod(String clsDesc, String name, String retDesc, String[] paramDescs,
                            int access, short[] insns) {
            int mid = method(clsDesc, name, retDesc, paramDescs);
            classMethods.computeIfAbsent(clsDesc, k -> new ArrayList<>()).add(new MethodDef(mid, access, insns));
        }

        byte[] build() {
            int objType = type("Ljava/lang/Object;");
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            int headerSize = 112;
            int strIdsOff = headerSize;
            int typeIdsOff = strIdsOff + strings.size() * 4;
            int protoIdsOff = typeIdsOff + types.size() * 4;
            int methodIdsOff = protoIdsOff + protos.size() * 12;
            int classDefsOff = methodIdsOff + methods.size() * 8;
            int dataBase = classDefsOff + classMethods.size() * 32;

            // String data
            int[] strDataOff = new int[strings.size()];
            for (int i = 0; i < strings.size(); i++) {
                strDataOff[i] = dataBase + data.size();
                byte[] utf = strings.get(i).getBytes(StandardCharsets.UTF_8);
                writeUleb(data, strings.get(i).length());
                data.write(utf, 0, utf.length);
                data.write(0);
            }
            align4(data);

            // TypeLists for protos with params
            int[] protoParamOff = new int[protos.size()];
            for (int i = 0; i < protos.size(); i++) {
                int[] rec = protos.get(i);
                int plen = rec.length - 2;
                if (plen > 0) {
                    align4(data);
                    protoParamOff[i] = dataBase + data.size();
                    writeU32(data, plen);
                    for (int k = 0; k < plen; k++) writeU16(data, rec[2 + k]);
                }
            }

            // Code items & class_data items
            List<String> clsKeys = new ArrayList<>(classMethods.keySet());
            int[] clsDataOff = new int[clsKeys.size()];
            for (int ci = 0; ci < clsKeys.size(); ci++) {
                List<MethodDef> mlist = classMethods.get(clsKeys.get(ci));
                Collections.sort(mlist, (a, b) -> Integer.compare(a.methodIdx, b.methodIdx));
                int[] codeOffs = new int[mlist.size()];
                for (int i = 0; i < mlist.size(); i++) {
                    align4(data);
                    codeOffs[i] = dataBase + data.size();
                    short[] ins = mlist.get(i).insns;
                    writeU16(data, 4); // registers_size
                    writeU16(data, 1); // ins_size
                    writeU16(data, 1); // outs_size
                    writeU16(data, 0); // tries_size
                    writeU32(data, 0); // debug_info_off
                    writeU32(data, ins.length);
                    for (short w : ins) writeU16(data, w & 0xffff);
                }
                clsDataOff[ci] = dataBase + data.size();
                writeUleb(data, 0); // static_fields
                writeUleb(data, 0); // instance_fields
                writeUleb(data, 0); // direct_methods
                writeUleb(data, mlist.size()); // virtual_methods
                int prev = 0;
                for (int i = 0; i < mlist.size(); i++) {
                    MethodDef md = mlist.get(i);
                    writeUleb(data, md.methodIdx - prev);
                    prev = md.methodIdx;
                    writeUleb(data, md.access);
                    writeUleb(data, codeOffs[i]);
                }
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] magic = {'d', 'e', 'x', '\n', '0', '3', '5', 0};
            out.write(magic, 0, 8);
            for (int i = 8; i < 56; i++) out.write(0);
            writeU32(out, strings.size());
            writeU32(out, strIdsOff);
            writeU32(out, types.size());
            writeU32(out, typeIdsOff);
            writeU32(out, protos.size());
            writeU32(out, protoIdsOff);
            writeU32(out, 0); // field_ids_size
            writeU32(out, 0); // field_ids_off
            writeU32(out, methods.size());
            writeU32(out, methodIdsOff);
            writeU32(out, clsKeys.size());
            writeU32(out, classDefsOff);
            writeU32(out, data.size());
            writeU32(out, dataBase);

            for (int off : strDataOff) writeU32(out, off);
            for (int sid : types) writeU32(out, sid);
            for (int i = 0; i < protos.size(); i++) {
                writeU32(out, protos.get(i)[0]);
                writeU32(out, protos.get(i)[1]);
                writeU32(out, protoParamOff[i]);
            }
            for (int[] m : methods) {
                writeU16(out, m[0]);
                writeU16(out, m[1]);
                writeU32(out, m[2]);
            }
            for (int ci = 0; ci < clsKeys.size(); ci++) {
                writeU32(out, type(clsKeys.get(ci)));
                writeU32(out, 1); // access
                writeU32(out, objType);
                writeU32(out, 0); // interfaces
                writeU32(out, -1); // source_file
                writeU32(out, 0); // annotations
                writeU32(out, clsDataOff[ci]);
                writeU32(out, 0); // static_values
            }
            byte[] tail = data.toByteArray();
            out.write(tail, 0, tail.length);
            return out.toByteArray();
        }

        private static void align4(ByteArrayOutputStream o) {
            while ((o.size() & 3) != 0) o.write(0);
        }

        private static void writeU16(ByteArrayOutputStream o, int v) {
            o.write(v & 0xff);
            o.write((v >>> 8) & 0xff);
        }

        private static void writeU32(ByteArrayOutputStream o, int v) {
            o.write(v & 0xff);
            o.write((v >>> 8) & 0xff);
            o.write((v >>> 16) & 0xff);
            o.write((v >>> 24) & 0xff);
        }

        private static void writeUleb(ByteArrayOutputStream o, int v) {
            do {
                int b = v & 0x7f;
                v >>>= 7;
                if (v != 0) b |= 0x80;
                o.write(b);
            } while (v != 0);
        }
    }
}
