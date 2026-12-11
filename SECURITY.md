# Security Policy

## Reporting a Vulnerability

If you discover a security or privacy issue (for example, accidental logging of typed plaintext, unintended exposure of `ConfigProvider` data, or credential leakage), please open a private security advisory rather than posting sensitive logs publicly.

## Scope & Safety Boundaries

- Never log user-typed plaintext or sensitive input buffers in release diagnostic traces beyond minimal operational counters.
- Never commit signing keystores (`*.jks`, `*.keystore`), `.envs/` local configuration files, or proprietary host APK assets.
- `ConfigProvider` exposes only non-sensitive module preference flags and override keys for cross-process sync with the host IME.
