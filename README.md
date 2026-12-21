<div align="center">

<img src="docs/assets/icon.svg" width="84" height="84" alt="DoubaoImeTweaks Icon" />

# XDoubaoIME / doubao-ime-tweaks（豆包输入法增强）

**极简、零依赖、约 129 KB 的 Xposed / Vector 模块：修复豆包输入法英文直出、中切英与拼音+数字痛点，改造 1234 键与顶部栏，新增 HyperOS 全面屏底栏瘦身/毛玻璃、实时底边距、顶栏下滑收起键盘，并开放 91 项增强与隐藏配置**

**简体中文** | [English](README.en.md)

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)
[![Xposed / Vector](https://img.shields.io/badge/Hook-LSPosed%20%2F%20Vector-orange.svg)](#三步上手)
[![Target: Doubao IME](https://img.shields.io/badge/Target-Doubao%20IME%201.5.9-blue.svg)](#工作原理)
[![Offline CI](https://img.shields.io/badge/CI-Java%20%2B%20Hygiene-brightgreen.svg)](.github/workflows/ci.yml)

[核心功能](#核心功能) · [工作原理](#工作原理) · [三步上手](#三步上手) · [91 项配置分页总览](#91-项配置分页总览) · [离线验证与构建](#离线验证与构建)

</div>

---

## 核心功能

针对豆包输入法（`com.bytedance.android.doubaoime`）日常高频痛点做的轻量原生增强：

- **英文 26 键直接上屏**：敲下英文字母立刻上屏，不再进入带下划线的拼写检查候选状态，无需按空格或回车确认；底层复用豆包原生 `EnglishDirectInput` 引擎，中文模式零影响。
- **中切英直接上屏原字母**：中文模式打了一半字母（例如 `a`）再点中/英切换继续打 `bc`，直接把已输入原字母上屏输出 `abc`，彻底消除「啊bc」误转中文问题。
- **拼音+数字直接上屏原字母**：中文拼音打了一半（例如 `x`）直接按数字（顶行数字键 / 字母键上滑数字 / 切 123 数字面板），把未上屏的原始拼音字母与数字一起上屏，`x256` 输出 `x256` 而不是 `汉256`；候选点选、空格/回车确认与中切英逻辑零影响。
- **`1234` 键改为切换输入法**：26 键数字符号盘左下角的 `1234`（九宫格数字盘）替换为键盘切换图标，点击一键切到下一个输入法（如豆包 ↔ Gboard）或弹出系统选择框。图标通过运行期动态补丁生成，本仓库不携带任何豆包专有 XML 资源。
- **Gboard ↔ 豆包语音桥接（默认关闭）**：日常用 Gboard 打字时，点 Gboard 原生麦克风或 HyperOS 底部栏语音键自动切到豆包输入法并开启语音识别，识别文本上屏后静默约 0.9 秒（或语音面板关闭）自动切回 Gboard；IME ID 全部运行期解析，豆包未启用时保留 Gboard 原生行为。需在 LSPosed/Vector 中同时勾选 Gboard 与豆包两个作用域。
- **顶部工具/候选栏统一缩高（默认 80%）**：
  - 在中/英/符号等所有键盘模式下，默认将顶部栏高度统一减少 **20%**（`70%`–`95%` 可调），保留自然顶边留白且中英切换恒定高度零闪烁、零拉伸。
  - 在共同父容器 `keyboard_main_container_area` 层对所有顶栏槽位组件（候选/工具栏、跨平台粘贴条、语音波形条、智能整理提示条等）统一施加等比缩放与满宽重排（单行自然多显示约 25% 候选词）。
- **HyperOS 全面屏底部栏瘦身与原生毛玻璃**：将小米全面屏底部增强栏（切换键盘 / 剪贴板）从 `55dp` 压缩至 `32–44dp`（默认 `36dp`），保留双按钮并将光标滑动条上移 `12dp` 避开底部手势条；可选开启系统级 `BackgroundBlurDrawable` 原生毛玻璃（可调透明度/模糊半径，剪贴板/切换器弹窗重叠时自动暂切纯色防穿透），关闭开关即刻无重启还原。
- **键盘底部实时抬高（0–48dp）与顶栏下滑收起键盘**：双 Tag 记录原厂底边距基准，横竖屏与单手模式切换不漂移、无需重启即时生效；顶栏区域单指快速向下滑动超过 `36dp` 自动取消按钮误触并丝滑收起键盘。
- **全量隐藏配置面板（6 分页 / 91 项合法配置）**：内置 HyperOS / Miuix 风格配置 App（**XDoubaoIME**），按「核心增强 / 引擎候选 / 语音 AI / 交互性能 / 隐私调试 / 状态管理」分组分页，带实时搜索、合法值档位选择与详细中文行为解释；未改项 100% 透传原厂默认值，并支持「一键静音 7 项后台遥测上报」和突破正式版门禁展示候选来源角标（`L / M+ / M-`）。

## 工作原理

<p align="center">
  <img src="docs/assets/architecture-overview.svg" alt="DoubaoImeTweaks 架构图" width="100%" />
</p>

1. **英文直出、中切英与拼音+数字原字母**：向 `KeyboardJni.setEnglishDirectTriggers` 注入 52 个大小写英文字母触发集；在 `finishModeConfig` 切入英文 26 键且原生引擎保留中文组词时，直接同步提交原始预编辑字母并清空残留候选；在 `executeCommit` 提交漏斗拦截拼音 composing 中的数字触发提交（顶行数字键 / 上滑数字 / 数字面板），把「首候选汉字+数字」改写为「原字母+数字」，并在切入数字面板时抢先原字母上屏。
2. **运行期皮肤补丁（零专有资产）**：模块对宿主主进程中每个活跃的 `AssetManager`（应用级、服务级与 C++ 引擎启动传入实例）按需读取原厂 `input_kbd_number_symbol_{cn,en}.xml`、`style.xml` 与 `land/style.xml`，经 [SkinXmlPatcher.java](src/com/ooxxcc/doubaoime/SkinXmlPatcher.java) 生成极小运行期补丁并写入宿主私有缓存叠加生效，跨版本自动兼容。
3. **C++ 皮肤 + `InputViewModel` 同源顶部栏缩减**：在 [TopBarController.java](src/com/ooxxcc/doubaoime/TopBarController.java) 中直接 Hook `InputViewModel.a/b/o/l/i/p/q` 并锁定与本进程 C++ 皮肤 `padding1x` 完全一致的恒定几何比例，`KeyboardView` 保持 `MATCH_PARENT`、`topMargin=0` 与 `mViewStretchScale=1.0`，彻底消除语言切换闪跳、内容拉伸与按钮遮挡；并在父容器 `keyboard_main_container_area` 层对所有顶栏槽位子视图（候选/工具栏、跨平台粘贴条、语音条等）统一裁剪并等比缩放满宽重排，原生兼容触摸逆矩阵映射。顶部栏高度比例变更后重启豆包输入法生效。
4. **四通道隐藏配置与防冻结同步**：[HiddenConfigHook.java](src/com/ooxxcc/doubaoime/HiddenConfigHook.java) 分别覆盖云控 POJO（基于 `@SerializedName` 运行期反射，不依赖混淆字段名）、本地 `SettingsConfigNext` 无损读拦截、C++ `ReloadConfig` JSON 注入与正式版调试门禁；并通过广播 + [ConfigProvider.java](src/com/ooxxcc/doubaoime/ConfigProvider.java) 双通道同步，防止 HyperOS Greezer 等系统冻结机制丢配置。

## 三步上手

1. **安装模块**：安装 `DoubaoImeTweaks.apk`。
2. **在 LSPosed / Vector 启用**：勾选模块，作用域仅勾选 **豆包输入法**（`com.bytedance.android.doubaoime`），随后强停重开豆包输入法。
3. **按需自定义**：打开桌面图标「豆包输入法增强」，顶部 6 个分页可随时调整顶部栏缩放比例或任意隐藏配置（支持顶部搜索框直达）。

## 91 项配置分页总览

| 分页 | 覆盖范围 | 代表项 |
|---|---|---|
| **核心增强** | 15 项内置体验改造 | 英文直出、中切英原字母、拼音+数字原字母、1234 改切输入法、顶部栏缩高比例、HyperOS 底栏瘦身/毛玻璃、实时底边距、顶栏下滑收起 |
| **引擎候选** | 22 项引擎与云端候选调优 | 本地 GPT2 候选、智能纠错与间隔阈值、自适应智能模糊音、大模型限流、三阶段刷新、首刷与云端超时 |
| **语音 AI** | 15 项语音与 AI 助聊阈值 | VAD 静音断句时长（400–2000ms）、语音口令发送、聊天历史上下文、二次精修超时、智能整理触发字数 |
| **交互性能** | 21 项渲染、剪贴板与性能项 | 高刷渲染、取消渲染限频、跟随系统字体、空格滑距、手写超时、蓝牙键盘、引擎独立 Worker、InputConnection 超时保护、QUIC |
| **隐私调试** | 18 项遥测静音与隐藏调试项 | 一键关闭 7 项遥测上报、屏蔽升级弹窗、候选来源角标（`L/M+/M-`）、候选详情、N-Best 标记、关闭 LLM 缓存 |
| **状态管理** | 实时诊断与批量管理 | Hook 命中计数、顶部栏实测高度、已覆写配置清单、一键重置全部隐藏项、运行轨迹 |

## 目录结构

| 路径 | 用途 |
|---|---|
| `src/com/ooxxcc/doubaoime/MainHook.java` | Xposed 入口、英文直出、中切英、拼音+数字原字母、1234 切输入法、运行期皮肤补丁与双通道配置同步 |
| `src/com/ooxxcc/doubaoime/TopBarController.java` | 顶部工具/候选栏中英统一等比缩高与父容器缩放控制器 |
| `src/com/ooxxcc/doubaoime/HiddenConfigSpec.java` | 91 项合法配置元数据、合法档位与详细行为说明（UI 与 Hook 共享单一真源） |
| `src/com/ooxxcc/doubaoime/HiddenConfigHook.java` | 云控 / 本地 / 底层引擎 / 调试门禁四通道统一覆写引擎 |
| `src/com/ooxxcc/doubaoime/SkinXmlPatcher.java` | 纯 Java 运行期皮肤 XML 补丁器（可 JVM 直测） |
| `src/com/ooxxcc/doubaoime/ConfigActivity.java` | 6 分页 + 搜索 + HyperOS 风格配置界面 |
| `src/com/ooxxcc/doubaoime/ConfigProvider.java` | 抗系统冻结的只读配置同步提供器 |
| `tests/SkinXmlPatcherTest.java` | 皮肤 XML 补丁器纯 JVM 行为单测 |
| `tests/test_repo_hygiene.py` | 脱敏、二进制白名单、无专有皮肤资源与 `inject_dex.py` 自动化门禁 |

## 离线验证与构建

```bash
# 1. 运行纯 JVM 单测 + 脱敏/二进制/专有资源门禁 + 文档检查
make check

# 2. 本地构建 APK（需配置 Android SDK / AOSP prebuilts 与 build-tools 路径）
mkdir -p .envs/config && cp .env.example .envs/config/build.env
chmod 700 .envs && chmod 600 .envs/config/build.env
ALLOW_NEW_KEYSTORE=1 ./build.sh
```

## 开源协议与免责声明

本项目采用 [Apache-2.0](LICENSE) 开源协议，详见 [NOTICE](NOTICE)。仓库不包含任何豆包输入法原厂 APK、专有布局 XML、原生库、签名私钥或用户数据，仅供个人设备定制与授权互操作研究使用。
