# Intercom

Android app (Kotlin, Compose) for hands-free two-person talk over Bluetooth headsets. Design:
`~/.claude/plans/can-you-design-and-jaunty-brooks.md`.

## Building

- No JDK or Android SDK on the dev machine. CI is the compiler: push a branch and
  `.github/workflows/android.yml` runs `gradle lint testDebugUnitTest assembleRelease`. Wait for the
  run to pass before calling a change done. Releases: tag `vX.Y.Z`, CI attaches `Intercom-X.Y.Z.apk`.
- `:audio` builds libopus via CMake/NDK (ndk 27.0.12077973, cmake 3.22.1); CI installs both.

## Modules

- `:app` UI, foreground service, Hilt wiring. `:audio` audio I/O, Opus, jitter buffer. `:link`
  discovery, pairing, BLE/Wi-Fi Aware transports, packet codec, crypto.

## Conventions (from MediaHub)

- Package `com.dstoneham.intercom`, sources in `src/main/kotlin`, versions in
  `gradle/libs.versions.toml`, Hilt via KSP, Java 17, no Gradle wrapper.
- UI is bottom-first and one-handed: no top title bars, primary actions bottom right.
- Keep logic out of composables and unit-test it (pure Kotlin with fakes for radios).
