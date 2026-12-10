# Contributing to Vela

Thanks for contributing to Vela. Keep pull requests focused, minimal, and free of external cloud dependencies or telemetry.

## Prerequisites

- **Windows (`desktop-tauri/`)**: Rust (`stable`), Node.js `20+`, and Windows WebView2 Runtime.
- **Linux (`desktop-tauri/`)**: Rust (`stable`), Node.js `20+`, and GTK3, WebKitGTK 4.1, gtk-layer-shell, and D-Bus development headers.
- **Android (`android/`)**: JDK `17+` and Android SDK (`compileSdk 35`, `minSdk 26`).

## Local Development, Build, and Tests

### Windows Desktop (`desktop-tauri/`)

```bash
cd desktop-tauri
npm ci
npm run typecheck
npm run build
cargo test --manifest-path src-tauri/Cargo.toml

# Local development
npm run tauri:dev

# Release binary with embedded frontend assets (custom-protocol)
npx tauri build --no-bundle

# Full NSIS installer bundle
npm run tauri:build
```

### Linux Desktop (`desktop-tauri/`)

```bash
cd desktop-tauri
npm ci
npm run typecheck
npm run build
cd src-tauri
cargo test
cargo build --release --no-default-features --features linux-daemon --bin veladrop
cargo build --release --features linux-ui,custom-protocol --bin veladrop-ui
```

### Android (`android/`)

```bash
cd android
./gradlew lintDebug testDebugUnitTest --no-daemon
./gradlew assembleRelease --no-daemon
```

## Commit & Pull Request Guidelines

- **Conventional Commits**: Prefix commits with `feat:`, `fix:`, `refactor:`, `perf:`, `docs:`, `test:`, or `chore:` (with optional scopes like `feat(android):` or `fix(desktop):`).
- **PR Scope**: Keep each PR focused on a single feature or bug fix. Avoid bundling unrelated refactors, formatting churn, or prebuilt binaries.
- **Architecture Invariants**:
  - Maintain 100% local peer-to-peer operation (zero cloud relays, zero external CDNs, non-root).
  - Preserve `0` idle WebView2 / WebKitGTK background memory footprint on desktop.
  - Keep Android `lintDebug` at `0` `NewApi` errors (`minSdk 26`) and request optional permissions just-in-time.
  - Add or update unit tests for protocol, transfer, and state-machine changes.
