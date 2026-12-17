<div align="center">

<img src="docs/assets/icon.svg" width="84" height="84" alt="DoubaoImeTweaks Icon" />

# doubao-ime-tweaks

**A lightweight (~70 KB), zero-dependency Xposed / Vector module for Doubao IME: English direct commit, raw CN→EN preedit commit, `1234` → IME switcher, uniform top-bar compact scaling, and 91 valid tweaks & hidden settings.**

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
- **Raw Letter + Digit Commit Mid-Pinyin**: Typing a digit while a pinyin composition is pending (top number row, swipe-up digit on letter keys, or the `123` number panel) commits the raw pinyin letters plus the digits (`x256` → `x256`, not `汉256`). Candidate taps, space/enter confirmation and the CN→EN behavior stay untouched.
- **Gboard → Doubao Voice Relay (off by default)**: While typing on Gboard, tapping Gboard's mic key or the HyperOS bottom-bar voice key transparently switches to Doubao IME and starts speech recognition, then returns to Gboard about 0.9s after recognized text is committed (or when the voice panel closes). IME IDs are resolved at runtime; if Doubao is not enabled, Gboard keeps its native behavior. Enable both `com.google.android.inputmethod.latin` and `com.bytedance.android.doubaoime` in the module's Xposed scope.
- **`1234` Key → Switch Input Method**: Replaces the 9-grid numeric `1234` button in the 26-key number+symbol board with a keyboard switcher icon and switches to the next IME (or opens the system IME picker). The glyph overlay is generated dynamically at runtime from the host app's own assets — zero proprietary XML files are distributed in this repo.
- **Uniform Top Toolbar / Candidate Bar Compact Scaling (Native C++ Skin + `InputViewModel` 1:1 Sync)**:
  - **20% shorter across both Chinese & English modes (configurable 70%–95%)**: Scales C++ `padding1x` top padding and Java `InputViewModel` getters in lockstep with a constant height across all boards (preserving natural top breathing room, zero CN↔EN flicker, and `mViewStretchScale = 1.0` with zero stretching), while scaling all top-bar slot children (`CandidateToolbarHostLayout`, `ImeToolBarContainer` cross-platform paste bar, `AsrWaveView`, etc.) uniformly from their shared parent `keyboard_main_container_area`. (Restart Doubao IME after changing top-bar height scale.)
- **91 Valid Tweaks & Hidden Settings (6 Categorized Tabs + Live Search)**: Clean HyperOS-style companion app exposing 6 core tweaks plus 76 hidden native `liboime-config` keys, unexposed local preferences, 10 `InputSettings$$Impl` remote config groups, release-build debug gates (such as LLM corner badges `L/M+/M-`), and a one-tap preset to mute 7 background telemetry uploads. Untouched options stay 100% host-default.

## Architecture

<p align="center">
  <img src="docs/assets/architecture-overview.svg" alt="DoubaoImeTweaks Architecture Overview" width="100%" />
</p>

Cross-process configuration stays reliable even under aggressive background freezing (such as HyperOS Greezer) via dual sync: live broadcast when Doubao IME is active plus lightweight revision-checked pulls from `ConfigProvider` on `onStartInputView`.

## Quick Start

1. Install `DoubaoImeTweaks.apk`.
2. Enable the module in LSPosed / Vector with scope set to **Doubao IME** (`com.bytedance.android.doubaoime`); for the Gboard voice relay, also check **Gboard** (`com.google.android.inputmethod.latin`), then force-stop and reopen the keyboard.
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
