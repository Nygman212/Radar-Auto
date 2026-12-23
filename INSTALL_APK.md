# Installing RadarHUD APK for Android Auto

Download the latest signed APK (`RadarAuto-v112.11.21.2.apk`) from the [GitHub Releases page](https://github.com/Nygman212/Radar-Auto/releases/latest).

Because Android Auto checks the installer source before showing third-party apps on a car display, install the APK using one of the options below.

---

## Option 1: KingInstaller (Recommended)

1. Install **KingInstaller** on your phone and grant it permission to install unknown apps.
2. Open KingInstaller and select the downloaded `RadarAuto-v112.11.21.2.apk`.
3. Choose **Classic** mode and tap install.
4. If **Android 14 / 15+** rejects Classic mode, switch to **Shizuku** mode in KingInstaller and install again.

> **Important:** Install future RadarHUD updates through KingInstaller as well. Updating directly from a browser or file manager can reset the install source and hide RadarHUD from Android Auto.

---

## Option 2: ADB (Computer)

With USB debugging enabled and the phone connected to a computer with Android Platform Tools:

```bash
adb install -i com.android.vending RadarAuto-v112.11.21.2.apk
```

---

## Option 3: UnknownAuto

1. Open **UnknownAuto** on your phone.
2. Select the downloaded `RadarAuto-v112.11.21.2.apk` and follow the prompts to install.

---

## Android Auto Visibility Check

If RadarHUD does not appear on your car display after installing:

1. Open **Android Auto** settings on your phone.
2. Scroll to **Version** and tap it **10 times** to unlock Developer mode.
3. Tap **⋮** (menu) → **Developer settings**.
4. Check **Unknown sources**.
5. Go back to Android Auto settings → **Customize launcher** and verify **RadarHUD** is enabled.

---

## Optional API Keys & Future Updates

- **Core features work out of the box with no API keys.** Optional keys (TomTom, Gemini) can be added later under **Settings → API Keys**.
- **In-place updates:** All GitHub Release APKs share the same signing key, so you can update directly over an existing GitHub Release install without losing settings or data.
- **Future Google Play Store release:** A future Play Store build will use Google Play's signing key and will require a one-time uninstall/reinstall when switching between GitHub Releases and Google Play.
