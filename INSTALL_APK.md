# Installing RadarHUD APK for Android Auto

Download the latest signed APK (`RadarAuto-v116.11.21.6.apk`, package ID `com.aistudio.radarhud.v8k2m`) from the [GitHub Releases page](https://github.com/Nygman212/Radar-Auto/releases/latest).

Because Android Auto checks the installer source before showing third-party apps on a car display, install the APK using one of the options below.

---

## Option 1: KingInstaller (Recommended)

1. Install **KingInstaller** on your phone and grant it permission to install unknown apps.
2. Open KingInstaller and select the downloaded `RadarAuto-v116.11.21.6.apk`.
3. Choose **Classic** mode and tap install.
4. If **Android 14 / 15+** rejects Classic mode, switch to **Shizuku** mode in KingInstaller and install again.

> **Important:** Install future RadarHUD updates through KingInstaller as well. Updating directly from a browser or file manager can reset the install source and hide RadarHUD from Android Auto.

---

## Option 2: ADB (Computer)

With USB debugging enabled and the phone connected to a computer with Android Platform Tools:

```bash
adb install -i com.android.vending RadarAuto-v116.11.21.6.apk
```

---

## Option 3: UnknownAuto

1. Open **UnknownAuto** on your phone.
2. Select the downloaded `RadarAuto-v116.11.21.6.apk` and follow the prompts to install.

---

## Android Auto Visibility Check

If RadarHUD does not appear on your car display after installing:

1. Open **Android Auto** settings on your phone.
2. Scroll to **Version** and tap it **10 times** to unlock Developer mode.
3. Tap **⋮** (menu) → **Developer settings**.
4. Check **Unknown sources**.
5. Go back to Android Auto settings → **Customize launcher** and verify **RadarHUD** is enabled.

---

## Optional API Keys, One-File Backup & Future Updates

- **Core features work out of the box with no API keys.** Optional keys (TomTom, Gemini) can be added later under **Settings → API Keys & Services**.
- **Active package ID & one-file migration (`com.aistudio.radarhud.v8k2m`):** Starting in `v116.11.21.6`, RadarHUD uses package ID `com.aistudio.radarhud.v8k2m`. When upgrading from an earlier package ID, switching phones, or moving between install tracks, export a single **Master Backup (`.zip`)** under **Settings → Trips & Storage** first, then tap **Restore Master Backup (`.zip`)** on the Welcome screen (or in **Settings → Trips & Storage**) to bring over your settings, optional saved API keys, Garage vehicles and display trims, downloaded cameras, traffic lights & stop signs, heatmap/lockouts, favorites, trips, performance runs, and custom themes in one step.
- **In-place updates:** Subsequent builds sharing the `com.aistudio.radarhud.v8k2m` package ID and signing key update directly in place without losing settings or data.
- **Future Google Play Store release:** A future public Play Store listing will use its own Play-signed package track and can be migrated seamlessly using **Master App Backup & Restore (`.zip`)**.
