# Contributing to RadarHUD

Thanks for checking out RadarHUD. Whether you are reporting a bug, sharing detector logs, submitting a fix, or building a custom theme pack, your help is welcome.

## Ways to Contribute
* **Bug Reports & Edge Cases:** Share clear steps to reproduce an issue, what you expected to happen, and what happened instead.
* **Detector & Head-Unit Logs:** Include your app build/version, detector model and connection type, Android Auto head unit or phone setup, and sanitized logs with any personal details or API keys removed.
* **Code & Fixes:** Keep changes focused on the issue or feature at hand and avoid unrelated edits.
* **Custom Themes:** Review [`THEME_SPEC.md`](THEME_SPEC.md) and the sample packs under `themes/samples/` before submitting theme changes or sample packs.

## Building & Testing
* **Local Gradle Build:** Clone the repo, copy `.env.example` to `.env` if needed, and run `./gradlew :app:assembleDebug` along with relevant unit tests. No API keys or `google-services.json` are required to build or run core features.
* **Google AI Studio:** You can fork the repository and import it into Google AI Studio. If publishing to a Google Play track (including Internal Testing), use your own unique `applicationId` while keeping `namespace = "com.example"` intact.

## Important Project Rules
* **Play Store vs. Enthusiast Behavior:** Respect `BuildConfig.IS_PLAY_STORE` boundaries and keep Android Auto screens distraction-safe and compliant with car app guidelines.
* **No Secrets in Git:** Never commit `.env`, `app/google-services.json`, `firebase_applet_config.xml`, keystores, or personal data.
* **License:** By contributing code to this repository, you agree to license your contributions under the **GNU General Public License v3.0 (GPL-3.0)** as stated in [`LICENSE`](LICENSE).
