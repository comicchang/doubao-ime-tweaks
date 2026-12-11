<div align="center">

# doubao-ime-tweaks

**A lightweight (~69 KB), zero-dependency Xposed / Vector module for Doubao IME: English direct commit, raw CN→EN preedit commit, `1234` → IME switcher, smart top-bar hiding/shrinking, and 83 valid tweaks & hidden settings.**

[简体中文](README.md) | **English**

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)
[![Xposed / Vector](https://img.shields.io/badge/Hook-LSPosed%20%2F%20Vector-orange.svg)](#quick-start)
[![Target: Doubao IME](https://img.shields.io/badge/Target-Doubao%20IME%201.5.9-blue.svg)](#architecture)
[![Offline CI](https://img.shields.io/badge/CI-Java%20%2B%20Hygiene-brightgreen.svg)](.github/workflows/ci.yml)

</div>

---

## Features

- **English 26-Key Direct Commit**: Letters commit immediately in English 26-key mode without entering spell-check composition, by populating Doubao's native `EnglishDirectInput` trigger list with all 52 ASCII letters (`a–z`, `A–Z`). Chinese modes remain untouched.
- **Raw Letter Commit on CN → EN Switch**: Switching from Chinese to English mid-composition commits the exact raw preedit letters instead of converting them into a Chinese candidate (e.g. `a` + switch + `bc` → `abc`).
- **`1234` Key → Switch Input Method**: Replaces the 9-grid numeric `1234` button in the 26-key number+symbol board with a keyboard switcher icon and switches to the next IME (or opens the system IME picker). The glyph overlay is generated dynamically at runtime from the host app's own assets — zero proprietary XML files are distributed in this repo.
- **Top Toolbar / Candidate Bar Customization (Native C++ Skin + `InputViewModel` 1:1 Sync)**:
  - **Auto-hide in English 26-key mode**: Clones a dedicated zero-top-padding skin class (`cls_input_kbd_en_adaptive`) for `input_kbd_english26.xml` at runtime and syncs `InputViewModel` height getters so ~57dp is reclaimed with zero flicker, zero key stretching, and automatic restore in Chinese/symbol boards or overlays.
  - **20% shorter in Chinese mode (configurable 70%–95%)**: Scales C++ `padding1x` top padding and Java `InputViewModel` getters in lockstep while clipping and scaling `CandidateToolbarHostLayout` children at inverse logical width so more candidates fit cleanly on one row without overlapping keys. (Restart Doubao IME after changing top-bar height/hide settings.)
- **83 Valid Tweaks & Hidden Settings (6 Categorized Tabs + Live Search)**: Clean HyperOS-style companion app exposing 7 core tweaks plus 76 hidden native `liboime-config` keys, unexposed local preferences, 10 `InputSettings$$Impl` remote config groups, release-build debug gates (such as LLM corner badges `L/M+/M-`), and a one-tap preset to mute 7 background telemetry uploads. Untouched options stay 100% host-default.

## Architecture

<p align="center">
  <img src="docs/assets/architecture-overview.svg" alt="DoubaoImeTweaks Architecture Overview" width="100%" />
</p>

Cross-process configuration stays reliable even under aggressive background freezing (such as HyperOS Greezer) via dual sync: live broadcast when Doubao IME is active plus lightweight revision-checked pulls from `ConfigProvider` on `onStartInputView`.

## Quick Start

1. Install `DoubaoImeTweaks.apk`.
2. Enable the module in LSPosed / Vector with scope set to **Doubao IME** (`com.bytedance.android.doubaoime`), then force-stop and reopen the keyboard.
3. Open **DoubaoImeTweaks** to customize top-bar scale or toggle any hidden engine/remote setting.

## Offline Verification & Build

```bash
# 1. Run JVM unit tests + sanitization, binary allowlist & doc checks
make check

# 2. Build APK locally
mkdir -p .envs/config && cp .env.example .envs/config/build.env
chmod 700 .envs && chmod 600 .envs/config/build.env
ALLOW_NEW_KEYSTORE=1 ./build.sh
```

## License & Disclaimer

Licensed under [Apache-2.0](LICENSE); see [NOTICE](NOTICE). This repository contains no proprietary host APKs, layout XMLs, native libraries, signing keys, or user data.
