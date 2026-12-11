# Contributing

1. Fork the repository and create a feature branch.
2. Keep pure logic (such as XML patching rules in `SkinXmlPatcher.java` and configuration metadata in `HiddenConfigSpec.java`) testable on a standard JVM, with accompanying unit tests in `tests/`.
3. Run `make check` locally and verify Java tests, sanitization, binary allowlist, and `inject_dex.py` checks all pass.
4. Never commit local toolchain paths, signing keystores, proprietary host XML/APK assets, or `out/` build artifacts.
