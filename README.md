# Intercom

Local two-person Android intercom over Bluetooth headsets (BLE and Wi-Fi Aware, no internet).
Kotlin, Compose, Hilt. Built only by CI (`.github/workflows/android.yml`).

Modules: `:app` (UI, service), `:audio` (capture, Opus, jitter buffer, playback), `:link` (discovery,
pairing, transports, wire protocol).
