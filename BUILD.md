# Building RadarHUD (Radar-Auto)

This guide covers building RadarHUD for local, non-Play use (BuildConfig.IS_PLAY_STORE = false). Avoid building a Play Store version unless you explicitly manage a Play Store release.

## Warning: Avoid Play Store Builds for Local Use
- Keep BuildConfig.IS_PLAY_STORE = false for normal local installs, testing, or casual forks.
- Do not pass -PisPlayStore=true or IS_PLAY_STORE=true unless you are preparing a Play Store release.
- Keep applicationId = "com.aistudio.radarhud.v8k2n" and namespace = "com.example" intact, and never commit .env, app/google-services.json, firebase_applet_config.xml, or keystores (.jks / .keystore).

## Quick Start
1. Copy .env.example to .env if you want compile-time BYOK keys, or enter them later in Settings.
2. Run: ./gradlew :app:assembleDebug -PisPlayStore=false
