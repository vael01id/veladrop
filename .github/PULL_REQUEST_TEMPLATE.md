## Summary

<!-- Briefly describe what this PR changes and why. -->

## Platforms Affected

- [ ] Windows (`desktop-tauri/`)
- [ ] Linux (`desktop-tauri/`)
- [ ] Android (`android/`)
- [ ] Shared / Packaging / Docs

## Verification Checklist

- [ ] `npm run typecheck` and `npm run build` pass in `desktop-tauri/` (if desktop changed)
- [ ] `cargo test` passes in `desktop-tauri/src-tauri/` (if Rust changed)
- [ ] `./gradlew lintDebug testDebugUnitTest --no-daemon` passes with `0` `NewApi` errors (if Android changed)
- [ ] No cloud dependencies, external CDNs, hardcoded IPs, or tracked binaries introduced
- [ ] Idle memory and visual behavior checked on affected platform(s)
