# Changelog

## 1.2.1 (2026-12-11)
- 重构顶部栏缩高/隐藏为 **C++ 皮肤 + Java `InputViewModel` 单一真源 1:1 对齐**，彻底移除负 `topMargin` 方案，解决布局回弹闪跳、灰边错位与按钮遮挡按键区问题。
- 扩展 `SkinXmlPatcher` 运行期补丁：同步缩放 `style.xml` / `land/style.xml` 顶部 `padding1x`，并为 `input_kbd_english26.xml` 独立克隆 `cls_input_kbd_en_adaptive`（避免被 C++ `SyncPinyinEditorLayout` 覆写），补充全套 JVM 单测。
- 同步适配 `ImeToolBarContainer`（跨平台粘贴、本机剪贴板快捷粘贴与提示条）的等比缩放、满宽重排与英文隐藏态自动展开/收起，使跨平台粘贴条字体与候选栏保持一致。
- 修复多 `AssetManager` 实例场景（`App.onCreate` / `ImeService.onCreate` / `KeyboardJni.beginKeyboardStartup`）下运行期皮肤叠加被跳过的问题；完善英文 26 键面板检测（结合 `getCurrentKbdType`、`IsEnglishKeyboard` 与 `getBoardEventName`）。

## 1.2.0 (2026-12-11)
- 新增顶部工具/候选栏改造：英文 26 键主键盘隐藏顶部栏并同步收起顶部留白（按键不变形），中文模式高度减少 20%（70%–95% 可调）且内部按钮与候选词等比缩放满宽重排。
- 新增 6 分页、83 项合法增强与隐藏配置面板（核心增强 7 项 + 隐藏配置 76 项，覆盖引擎候选 / 语音 AI / 交互性能 / 隐私调试 / 状态管理），覆盖底层 `liboime-config.so`、本地未开放设置、10 组云控配置及正式版工程调试门禁，支持实时搜索与一键静音 7 项遥测上报。
- 新增 `ConfigProvider` 只读配置提供器，避免系统墓碑冻结（如 HyperOS Greezer）丢广播导致配置不同步。
- 将 `1234` 改切换输入法图标改造升级为纯运行期动态补丁（`SkinXmlPatcher`），仓库零专有皮肤 XML 资产且跨宿主版本自适应。

## 1.1.0 (2026-12-11)
- 新增将 26 键数字符号盘中的 `1234` 键改为「切换系统输入法」（直切下一个或弹出系统选择框）。

## 1.0.0 (2026-12-11)
- 初始版本：英文 26 键直接上屏（注入 52 个大小写英文字母触发集）与中文输入中途切英文直接上屏原字母。
