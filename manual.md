# RadarHUD Owner's Manual

**Version:** `v122.11.21.12` (Build 122, `versionCode = 122`, package `com.aistudio.radarhud.v8k2n`) • **Platforms:** Android (8.0+) & Android Auto • **License:** GPL-3.0

RadarHUD is an open-source driving cockpit for Android and Android Auto. It brings your radar detector, navigation, road-control alerts, speed and red-light cameras, and vehicle telemetry into one calm, glanceable screen—so real threats and driving decisions stand out while everyday false alarms stay quiet.

---

## Contents

1. [What RadarHUD Does & Out-of-the-Box Setup](#1-what-radarhud-does--out-of-the-box-setup)
2. [Connecting Your Radar Detector & Laser Jammer](#2-connecting-your-radar-detector--laser-jammer)
3. [Driving on Android Auto & Phone Cockpit](#3-driving-on-android-auto--phone-cockpit)
4. [Quiet Ride, Smart Lockouts & Garage Mode](#4-quiet-ride-smart-lockouts--garage-mode)
5. [Road Controls, Verified Cameras & Heatmap Triage](#5-road-controls-verified-cameras--heatmap-triage)
6. [Sharing Map Intel Safely](#6-sharing-map-intel-safely)
7. [Garage Vehicle Profiles, Custom Themes, Voice Commands, Backups & Troubleshooting](#7-garage-vehicle-profiles-custom-themes-voice-commands-backups--troubleshooting)

---

## 1. What RadarHUD Does & Out-of-the-Box Setup

### Two Ways to Drive
- **With a Bluetooth Radar Detector:** Pair a supported **Uniden** or **Valentine One** detector over Bluetooth to see live radar bands, signal strength, directional arrows, multi-signal tracking, and smart GPS lockouts right on your car's screen and phone.
- **Standalone GPS Mode (No Detector Required):** Even without a radar detector, you get full turn-by-turn navigation, posted speed limits, speed and red-light cameras, upcoming traffic lights and stop signs, weather radar, aerial patrol alerts, optional crowd alerts, and telemetry gauges.

### Works Out of the Box — Zero API Keys Needed
You do not need an account, a subscription, or any API keys to start driving. Everything core works immediately on free, open services:

| Feature | Included Out of the Box | Optional Free BYOK Upgrade |
| :--- | :--- | :--- |
| **Maps & Offline Cache** | OpenStreetMap & CARTO Day/Night maps with a 21-day offline cache | **TomTom Key:** Adds Satellite & Satellite Hybrid views |
| **Search & Places** | Built-in address and place search | **TomTom Key:** Adds smarter fuzzy search, along-route stops, and live EV charger stall status |
| **Navigation & Traffic** | Turn-by-turn routing with alternate routes | **TomTom Key:** Adds live traffic flow lines, incident badges, live Favorite ETAs, and faster-route offers |
| **Cameras & Road Controls** | Regional OpenStreetMap speed cameras, red-light cameras, traffic lights, and stop signs (auto-refreshed weekly on Wi-Fi) | Optional custom Overpass server & encrypted key |
| **Weather & Aerial Patrol** | Live weather, sunrise/sunset headlights, precipitation radar, and nearby aircraft orbit alerts | Included out of the box |
| **AI Co-Pilot** | Off until you add a key | **Google Gemini Key:** Unlocks interactive Q&A, spoken drive briefs, and encounter tagging |

If you ever want to add your own free-tier **TomTom** or **Google Gemini** key, open **Settings → API Keys & Services** while parked. For Gemini, you can choose **`Auto | Paid | Free`** under the API Key Tier selector (with updated **Gemini 4 Helium / Hydrogen** defaults, automatic Free-tier fallback, and queue-safe timeouts). Keys are encrypted on your phone, masked after saving, never included in shared logs or standard JSON exports, and only included in a full **Master Backup (`.zip`)** when you keep **Include & Restore Saved API Keys** turned on. If a TomTom free-tier key hits its daily limit, RadarHUD automatically falls back to free maps and routing until midnight UTC so your drive is never interrupted.

### First-Time Setup on Your Phone
Before plugging into your car, open RadarHUD on your phone first so you can grant permissions cleanly:

1. **Install for Android Auto:** If you downloaded the APK from GitHub Releases, follow the sideload steps in [`INSTALL_APK.md`](INSTALL_APK.md) so Android Auto displays RadarHUD in your car's launcher.
2. **Grant Permissions:**
   - **Precise Location** — needed for speed, navigation, speed limits, and GPS lockouts. RadarHUD only uses location while open or while its visible driving notification is active (never hidden in the background).
   - **Nearby Devices / Bluetooth** — needed to connect to your radar detector and automatically switch Garage profiles when you get in your car.
   - **Notifications** — keeps live radar and navigation alerts running reliably while your phone screen is off.
   - **Microphone (Optional)** — only needed if you use hands-free voice commands.
   - **Unrestricted Battery (Recommended)** — in Android App Info, set battery usage to **Unrestricted** so Android doesn't pause Bluetooth or GPS when your phone is locked.
3. **Run the Setup Wizard (or Restore a Master `.zip` Backup):** On a fresh install, a quick parked-only Welcome screen walks you through choosing your Driver Mode, reviewing map/API options, and picking your radar detector (or Standalone GPS). If you're upgrading builds or switching phones, tap **Restore Master Backup (.zip)** right at the top of the Welcome screen to bring over your entire setup in one step. You can also re-run the wizard anytime from **Settings → General & Setup**.

### Standard Mode vs. Enthusiast Mode
You can switch between **Standard** and **Enthusiast** modes at any time at the top of **Settings** while parked. Switching never erases your tuning—RadarHUD keeps your Standard and Enthusiast preferences separate so you can hand the car to a guest or simplify your commute without losing your custom setup.

- **Standard Mode:** Clean, distraction-free defaults with simple master switches. Shows radar bands and signal bars without cluttering the screen with raw GHz frequencies or gun classifications, hides the Performance tab, and keeps tuned presets for City/Highway alert distances.
- **Enthusiast Mode:** Unlocks the full toolkit—multi-signal GHz frequency readouts, radar gun families, granular lockout and corridor sliders, the **Performance** benchmark tab (0–60, 1/4 mile, braking runs), cockpit **G-Force** and **Altimeter** gauges, the **Driver's Route (Twisty Route)** option on trips over 5 miles, and the **Pit Wall** motorsport theme suite plus custom `.zip` theme packs.

### Motion Safety Lock (Above 5 mph)
For driver safety, complex editing screens—such as switching Driver Mode, editing Garage vehicles, pasting API keys, or changing camera and Waze filters—automatically lock whenever you are moving faster than **5 mph** on Android Auto. If a passenger is using the phone while you drive, they can tap **I'm a Passenger** (or **Passenger Unlock**) to unlock editing for the current session.

---

## 2. Connecting Your Radar Detector & Laser Jammer

Open **More → Devices** on your phone (or tap the **Detector Status Pill** on Android Auto to run an immediate 8-second Bluetooth scan).

### Supported Hardware
| Hardware | Connection | Arrows | Frequency | Remote Mute | Notes |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **Uniden R8 / R8w** | Native Bluetooth | Front / Side / Rear | Yes | Yes (2-way) | Multi-signal tracking, remote User Mark, laser jammer status |
| **Uniden R9 / R9w** | Native Bluetooth | Front / Side / Rear | Yes | Yes (2-way) | Dual-antenna support, remote User Mark, front/rear laser jammer status |
| **Uniden R4 / R4w** | Native Bluetooth | Omni | Yes | Yes (2-way) | Automatically uses omnidirectional HUD and lockout behavior |
| **Valentine One Gen2** | Native Bluetooth | Front / Side / Rear | Yes | Yes (2-way) | Direct bond-free connection, V1 Analyzer modes, K-Verifier filtering |
| **Valentine One Gen1** | Via V1connection LE | Front / Side / Rear | Yes | Yes (2-way) | Connects through the V1connection LE Bluetooth dongle |
| **Standalone GPS** | None | — | — | — | Full navigation, cameras, road controls, and crowd alerts |

### Auto-Reconnect & Two-Way Mute Sync
- **Automatic Reconnect:** Select **Auto-Detect** (or your specific brand) in **Devices** and pair your detector once. RadarHUD remembers your detector and reconnects automatically whenever you start driving—even with your phone screen off. *(Tip: close other radar apps like Highway Radar, JBV1, or R8 Companion so they don't hold the detector's Bluetooth link.)*
- **Two-Way Mute Sync:** Tapping the **Enforcement Risk** badge, tapping an active radar alert card, pressing your phone's **Volume Up / Volume Down** key (when enabled in **Settings → Audio & Voice**), or pressing the physical mute button on your detector stays in sync across both the app and the detector without mute ping-ponging.
- **Instant-On (IO) Ka Ghost Tail:** Brief Instant-On Ka trigger pulls stay visible on the screen for **6 seconds** by default (adjustable `0–10 s` in Enthusiast Mode) so you never miss a quick hit.

### Connected Laser Jammers & 1-Tap Disarm
If your Uniden R4/R8/R9 is paired with a supported laser jammer, RadarHUD automatically displays live jammer status (**JAMMING**, **DISARMED**, or **RECEIVE ONLY** / **RCV ONLY** on compact car screens), identifies the LIDAR gun when reported, and shows front/rear arrows on R9w systems.

- **One-Tap Disarm:** While actively jamming, tapping the laser alert card or **DISARM** button immediately switches your jammer off (transitioning the button to **MUTE**).
- **One-Way Safety Rule:** RadarHUD can **only disarm** a laser jammer—it will never remotely re-arm it. Re-arming always stays strictly on your physical detector or jammer controls.

---

## 3. Driving on Android Auto & Phone Cockpit

### Smooth Motion & Automatic GPS Fallback
When connected to Android Auto, RadarHUD uses your **car's built-in GPS** for smooth, steady map movement without bouncing between your car and phone sensors. If your car's GPS signal drops (for example, in a tunnel or parking deck), RadarHUD automatically falls back to your phone's GPS and wheel-speed data, then seamlessly hands back once a clean signal returns.

### Android Auto HUD Layout & Touch Controls
RadarHUD supports two Android Auto layouts:
- **Custom Edge-to-Edge HUD (Default):** Full-screen map with turn cards on the top-left, a compact **Session** bar on the top-right (showing `Ka`, `K`, `L`, `X`, `M`, `W` encounter counts—empty bands show `-` instead of `0`), radar and road-hazard alert cards, a right-side action rail, and a bottom-right Speed / Speed Limit / Radar pod. On shorter head units, the Session bar automatically tucks away while a live radar alert is active and reappears 6 seconds after the alert clears.
- **Standard Android Auto Navigation Layout:** Uses Android Auto's native top turn banner and bottom-left ETA card, paired with right-side radar and road-alert cards.
- **Adaptive Non-Rectangular & Wing Displays:** On cars with **Right-Wing / Teardrop**, **Slanted / Trapezoid**, or **Circular / 4-Corner** screens, RadarHUD automatically adjusts **Session** bar tucking, switches the 3-button map controls between a vertical right rail and a horizontal row above the speed pod, keeps pop-up dialogs inside visible bounds, and offers a 1-tap wing confirmation banner in **Garage** (plus per-car **Advanced AA HUD & Dialog Trims** if your head unit has curved bezels).

#### Quick Touch Guide on Your Car Screen
| Tap Here | What It Does |
| :--- | :--- |
| **Enforcement Risk Circle** (bottom-left) | Toggles unified mute for active radar and road alerts |
| **Active Radar Alert Card** | Mutes that signal (or **DISARM**s an active laser jammer) |
| **Waze / Road Hazard Banner** | Dismisses and silences that alert (pin stays grayed out on the map until you pass it) |
| **END TRIP** (on Turn Card) | Ends turn-by-turn guidance while keeping radar and camera monitoring active |
| **Turn-Card Status Badge** (`<= 5 mph`) | Quick-toggles **Compact Trip Pill ("Thin Nav")** while parked or moving at `<= 5 mph` |
| **Home / Work Startup Chips** | One-tap route launch when starting a drive (automatically hides the place you're already at) |
| **Faster Route Offer** | Accepts a faster TomTom route outside your ETA deadband with dynamic top and right-alert clearance (auto-dismisses after 30 seconds) |
| **Right Rail — Search** | Opens destination search, Favorites (with live ETAs), Recents, and Voice |
| **Right Rail — Detour / Radar Bands** | Shows **Detour** while navigating (1-tap **Quick Reroute** with signed green `-X min` / amber `+X min` ETA delta badges outside your deadband) or **Radar Bands** in Free Drive |
| **Right Rail — Settings** | Opens quick car settings (Day/Night, TTS, Map Style, Quiet Filters, BLE Scan) |
| **REPORT** (bottom-left) | Opens the 2×3 quick-report grid *(only shown if WzSabre is installed)* |
| **Telemetry Pod** (Enthusiast Mode) | On mid-width screens set to `Both`, tap to swap between G-Force and Altimeter |

### Navigation, Route Shields & Quick Reroute
- **Clear Street Names, Cleaner Turn Cards & Highway Shields:** Interstates stay shield-first (`I-287 E`), while US Highways, State Routes, and County Routes show the local street name alongside the shield (`Boston Post Rd • [US-1 N]`, street-first county route shields). Co-signed US/State highway shields (such as `US-9W`) and parenthesized exit/signage tokens are cleaned up automatically while preserving Tappan Zee Bridge naming and parkway **`[EXIT]`** badges. Active navigation updates your current road immediately across turns, speed-limit shifts, and highway ramps, Free Drive automatically refreshes parked starting addresses once you drive more than 75 meters away, fork phrasing is kept clear, and short final arrival legs suppress duplicate back-to-back street echoes while keeping exact destination house numbers visible. Long street names in the **NEXT** and **THEN** preview pills trim cleanly instead of disappearing, and highway traffic slowdowns won't let nearby residential side streets bleed onto your HUD.
- **Compact Trip Pill ("Thin Nav") & Per-Mode ETA Deadbands:** Optional under **Settings → HUD, Gauges & Timing** (off by default), Compact Trip Pill collapses the turn card into a calm 1-line pill during steady cruise so more of the map stays open. It wakes back to the full turn card automatically as you approach a turn (with wake hysteresis to prevent threshold flicker), holds the full card for **5 seconds** at the start of every new leg, expands immediately whenever a high-priority alert arrives, can be quick-toggled via the turn-card status badge while parked or at **`<= 5 mph`**, and pairs with **`±2` / `±3` / `±5 min` Quick Reroute / ETA Deadband** chips stored independently for Standard and Enthusiast modes.
- **Route Overview, Signed `+/-` Quick Reroute Badges & Native AA Handoff:** Picking a destination—or sending one natively through Android Auto (`geo:` / `NAVIGATE` handoff, which starts visual turn guidance immediately while preserving Quiet Ride with **zero** automatic navigation voice prompts)—shows route alternatives on the map with signed green (**`-X min`** faster) and amber (**`+X min`** slower) ETA delta badges outside your chosen deadband (staying neutral inside the deadband). While driving, tap **Detour** on the right rail for a 1-tap **Quick Reroute** with matching signed ETA delta badges, while faster-route prompts automatically maintain dynamic clearance below the top HUD and beside right-side alert cards.
- **Post-Disconnect Walk Guard & Auto-End:** After disconnecting from Android Auto, walking away on foot (`< 3.5 mph`) freezes off-route walk reroutes and automatically ends any short remaining `< 1.0 mi` foot leg after **3 minutes**—while keeping vehicle-Bluetooth and standalone phone drives active without interruption.
- **Driver's Route (Enthusiast Mode):** On initial route plans longer than **5 miles**, Enthusiast Mode can automatically look for a more engaging **Twisty / Driver's Route** within sensible detour limits and highlight it with a steering-wheel badge on the route overview.
- **Speed Auto-Zoom & Auto-Recenter:** The map zooms in automatically for city turns and pulls back on the highway (choose **Tight** or **Wide** highway zoom in **Settings → Navigation & Map**). If you pan or zoom manually, the map automatically recenters after **20 seconds** while moving (or **150 seconds** while stopped).
- **Instrument Cluster Turn-by-Turn:** On supported vehicles (such as Ford SYNC 4A and modern clusters that support Android Auto cluster projection), upcoming maneuvers, lane guidance, and ETAs project directly behind your steering wheel.
- **End-of-Trip Summary:** When you arrive, RadarHUD frames your route and shows trip stats with a 20-second countdown bar. Tap once to pause and read; tap again to return to Free Drive.

### EV Range, Efficiency & Battery Preconditioning
If your active Garage vehicle is configured as an **EV** (non-EV profiles never see EV widgets):
- **Live Efficiency & Arrival Estimates:** See Trip **Avg** and recent **Ins** efficiency (`mi/kWh` or `km/kWh`), estimated arrival battery `%` on route previews, and signed `+/-` energy comparisons between alternate routes. Free-Drive efficiency stays visible after you finish a trip.
- **Low-Range Alerts:** Clear amber (`< 50 mi` / `< 80 km`) and red (`< 20 mi` / `< 32 km`) warnings when range gets low.
- **EV Battery Preconditioning Handoff:** Browse **Map Layers → Route POIs → EV Charging** on Android Auto, pick a station, and tap **PREHEAT VIA GOOGLE MAPS**. Google Maps takes over navigation so your car's thermal system warms the battery for fast charging, while RadarHUD stays alive in the background to keep radar detector and voice alerts running uninterrupted.

### Altimeter & G-Force Gauges (Enthusiast Mode)
In Enthusiast Mode, choose **G-Force**, **Altimeter**, **Both**, or **None** under **Settings → HUD, Gauges & Timing**. On Android Auto, RadarHUD automatically adapts to your screen width so gauges never crowd your speed or turn cards:
- **Wide Head Units (e.g., 12"+ / SYNC 4A):** Shows both the live G-Force Meter (with peak pips and comet trail) and Altimeter side-by-side.
- **Standard Widescreen Displays:** Shows one gauge at a time; tap it to swap between G-Force and Altimeter when set to **Both**.
- **Compact 800×480 Screens (e.g., SYNC 3):** Automatically hides the gauge pod to keep speed, speed limits, and radar alerts unobstructed.

You can also track **Live (L)**, **Trip 1**, and **Trip 2** peak G-force and elevation stats (press and hold **1** or **2** to reset), and calibrate resting phone-mount offsets while parked. False peak G-force spikes from picking up or handling your phone while parked and unprojected are automatically ignored.

### Entrance Pins, Parked-Car Pin & Underground Garage Exits
- **Favorite Entrance Pins:** When saving a Favorite (like a shopping center or office park), you can drop the **Entrance Pin** right on the actual driveway entrance so routing doesn't send you to the wrong side of the building.
- **Separate Parking Pin:** When you park—especially inside a multi-level garage—RadarHUD keeps your indoor **Parked Car Pin** (and elevation) separate from your street-side Entrance Pin so finding your car later stays accurate. The parked-pin card automatically stays hidden when you're parked within 120 feet of Home.
- **Smooth Garage Departures:** Leaving an underground garage without GPS uses your barometer and dead-reckoning to keep breadcrumbs tidy and your street name steady until your first crisp outdoor GPS fix arrives. You can also set an optional **Pin Zone Street Override** on a Favorite if you want a custom label while inside a dead zone.

### Phone Companion Cockpit & Adaptive Layout
- **Phones (`< 600 dp`):** 4-tab bottom bar (**Cockpit**, **Map**, **Heatmap**, **Settings**) plus a **More** sheet for **Performance** *(Enthusiast)*, **Garage**, **Devices**, **Co-Pilot**, and **About** (including the Help Guide and **Voice Commands Cheat Sheet**).
- **Foldables & Tablets (`>= 600 dp`):** Persistent left-side navigation rail with side-by-side two-column layouts.
- **Cockpit Highlights:** Live multi-bogey radar cards with 1-tap **Mute** and **Lockout**, a floating **60-second Instant Mute** button, Favorite speed dials, nearby WzSabre alerts, and a **30-trip Saved Trips** history (pin up to **5 trips** to keep them permanently).
- **Phone Map Highlights & Thermal Saver:** Same turn-by-turn engine as Android Auto, compact **Street / Satellite / Hybrid** toggle, 7-day electric-cyan **Breadcrumbs** toggle, and a floating speed/limit/radar pod. During active Android Auto projection, the phone map automatically enters a thermal saver to keep long drives smooth and cool—tap the **60-second wake** button anytime you want to view the phone map directly.
- **AI Co-Pilot (`More → Co-Pilot`):** Available when you add an optional Google Gemini API key in **Settings → API Keys & Services**. Ask questions about recent radar bands or local corridors, request a spoken drive brief, or auto-tag ambiguous encounters.

---

## 4. Quiet Ride, Smart Lockouts & Garage Mode

RadarHUD is built to keep routine drives peaceful while never letting a real enforcement threat slip past.

### Quiet Ride & Speed-Based Auto-Mute
Configure these under **Settings → Radar & Quiet Ride** (and quick-toggle them on Android Auto under **Car Settings → Driving Filters**):
- **Low-Speed Quiet Ride:** Silences lower-priority radar audio below your chosen speed (`Off`, `20`, `25`, `35`, or `45 mph`) so parking lots and drive-thrus stay quiet.
- **Mute All Under Speed Limit:** Optionally quiets alert audio whenever you're driving at or below the posted speed limit (with smooth hysteresis so hovering near the limit doesn't chirp on and off).
- **Auto-Mute Timers:** Drops alert volume after the initial chime so long encounters don't drone on (Standard defaults: `4 s` for X/K, `10 s` for Ka/MRCD; customizable in Enthusiast Mode).
- **BSM Filter & K-Band Verifier:** Filters out false K-band signals from other cars' Blind Spot Monitoring sensors by automaker signature and signal stability while keeping real police K-band alerts active.

### Smart GPS Lockouts (K, X & MRCD)
- **Manual Lockout:** Tap **Lockout** on a recurring false K, X, or MRCD signal (such as a grocery store door opener) from Cockpit, Android Auto Quick Actions, or by saying `"lockout"`.
- **Auto-Lockout:** When enabled, RadarHUD watches for repeated stationary K/X alerts at the same spot and frequency (only learning while you're actually moving past, not while parked). After enough passes (configurable **2–8 passes** in Enthusiast Mode), it automatically creates a GPS lockout.
- **Frequency-Windowed & Directional:** Lockouts only silence the narrow frequency of the false source—if real police radar appears at the same intersection on a different frequency, it breaks through immediately. On arrow-capable detectors, lockouts also respect your direction of travel (and show a full 360° ring on the map when omnidirectional).

### Automatic Garage Mode (Saved Garage Zones)
Parking inside a covered deck or home garage often causes detectors to pick up stray garage-door or sensor signals while GPS is lost.
- **Saving a Garage Zone:** When GPS repeatedly drops out in a garage, RadarHUD offers a 1-tap banner in the Driving Session panel to save that spot as a **Garage Zone** (you can also toggle a **Garage Mute Zone** on saved Favorites or manage them under **Settings → Lockouts & Garage Zones**).
- **How It Works:** Inside a saved garage zone at low speed (`<= 15 mph`), sustained satellite or detector GPS loss arms **Garage Mode** promptly and displays a **Garage Mode** badge in Free Drive. By default, saved garages mute all bands (customizable in **Settings → Lockouts & Garage Zones**).
- **Fast 3–5 Second Outdoor Release:** Confirmed outdoor satellite sky-lock and corroborated vehicle departure fixes release saved Garage Mute promptly within **3–5 seconds** of pulling out into open sky—without waiting on slow windshield-detector cold GPS locks—while keeping multi-level concrete parking decks safely muted.

### Non-Negotiable Safety Guarantees
- **Ka, Laser & POP Are Always Protected:** You can never lock out Ka-band, Laser, or POP alerts—either manually, automatically, via voice command, or through an imported Share Intel pack.
- **Unplanned Road GPS Loss Fails Open:** If GPS drops unexpectedly out on the open road (like a tunnel or urban canyon outside a saved garage), **Ka, Laser, and POP stay unmuted**.
- **Safety Colors Stay Locked:** No custom theme can ever hide or wash out critical threat colors (Ka/Laser crimson/amber, high-risk red, `END TRIP` red, or live-detector emerald).

---

## 5. Road Controls, Verified Cameras & Heatmap Triage

### Traffic Lights & Stop Signs Ahead
Under **Settings → Road Controls**, turn on upcoming **Traffic Lights** and **Stop Signs** within 0.5 miles along your route or heading cone (powered by OpenStreetMap, refreshed additively on Wi-Fi every 7 days with a `10 / 15 / 25 mi` radius and a manual **Sync Now** button). OpenStreetMap camera and road-control syncs use fast exact tag filters, prioritize a dedicated North America Overpass server with automatic international fallbacks, and protect your cached cameras and road controls if a server has a temporary hiccup.
- **Street-Matched Stop-Sign Accuracy, Intersection Clutter Filtering & Compact Camera Cards:** OpenStreetMap road-control syncs include parent-street names and road classes to filter out parking-lot and driveway stop bars along main arterials, rescue T-junction and off-route detour stop signs, hold active stop-sign icons through the stop line, and cap distant forward clutter—while still hiding subordinate cross-street stop signs right next to a Red-Light Camera or Traffic Light, displaying compact **`RED LIGHT`** and **`SPEED CAM`** alert cards, and waiting to show stop signs around sharp turns until you actually make the turn.
- **Two-Pass Behavioral Stop-Sign Auto-Hide:** In either Free Drive or Active Navigation, stop-sign alerts that you pass twice without stopping (above `5.5 mph`) automatically hide for that approach direction. Making a valid stop resets the count, and manually locked pins are always kept protected.

### MRCD-Verified Red-Light Cameras (No Double-Chiming)
Many modern red-light cameras use **MRCD** radar. RadarHUD combines your detector's live MRCD hits with intersection data so you get higher-confidence alerts without stacked banners or double chimes:
- **Automatic Verification:** After repeated confirmed MRCD radar passes at a signalized intersection (or immediately if you manually lock the pin), RadarHUD promotes that intersection to a verified Red-Light Camera and merges it with any nearby OpenStreetMap camera into a **single verified-ring icon** across Android Auto, Phone Map, and Heatmap.
- **Live RF Wins Without Double-Alerting:** When your detector picks up live MRCD radar right next to a verified camera, RadarHUD shows your live radar alert with a crisp crimson **`RLC`** badge instead of stacking a separate camera chime on top.
- **False-Positive Triage ("Not a Camera"):** Some intersections use radar purely to detect waiting cars for traffic light timing—not for red-light enforcement. While parked, tap that intersection in **Heatmap** and tap **Not a Camera** to demote it back to a normal traffic light (tap **Restore Camera** anytime if you change your mind). If you later delete, mute, or mark the underlying MRCD hotspot as false, the camera promotion reverts automatically.

### Heatmap Triage & Manual Road-Control Pins
Open the **Heatmap** tab on your phone to review your driving history:
- **Filter by Band, Timeframe & Source:** View historical Ka, K, X, MRCD, and Laser clusters over 7 days, 30 days, 90 days, or All Time. Heatmap defaults to **Radar-Only** for clarity—hiding the standalone Radar source chip when **Show Waze on Heatmap** is off, and presenting **`All Alerts`** and **`SABRE`** source chips whenever **Show Waze on Heatmap** is enabled in Settings.
- **Organized Accordions:** Expand **Verified/Manual Road Controls**, **Auto-Mute Suggestions**, or **Mute Zones** and tap any item to jump straight to it on the map. Tap any map cluster to inspect its hit count, frequency breakdown, and direction spread.
- **Long-Press to Add or Hide Pins:** Zoom in close on the Heatmap (`16.5×` or closer) and **long-press** any intersection to manually add a Traffic Light, Stop Sign, or Camera pin—or hide an inaccurate one (with a confirmation prompt before deleting and ignoring).

### Optional WzSabre Crowd Alerts
If you have the separate **WzSabre (v2.3+)** companion app installed on your phone, RadarHUD receives live crowd-sourced **Police**, **Speed Trap**, **Crash**, **Hazard**, **Roadwork**, **Weather**, and **Traffic Jam** alerts locally on-device:
- **Zero-Clutter When Not Installed:** If WzSabre isn't installed, the Android Auto `REPORT` button hides automatically with zero errors.
- **Corridor Filtering, Speed-Tier Hysteresis & Voting:** Crowd polling uses **`±2 mph` speed-tier hysteresis** so cruising near a speed boundary stays smooth, and only alerts ahead of you along your road trigger banners and voice callouts. Confirm (**Still There**) or clear (**Not There**) alerts from Cockpit, Android Auto Quick Actions, or by voice. Dismissed pins stay grayed out on the map until you pass them.
- **Correlated Threats:** When a crowd Police/Speed Trap report lines up with a live radar hit, RadarHUD upgrades the callout to a confirmed correlated threat.
- **Custom Filters:** Toggle each of the 7 Waze categories individually under **Settings → Cameras & WzSabre → Waze Filters** *(Stopped Car on Shoulder defaults to OFF)*.

---

## 6. Sharing Map Intel Safely

**Share Intel Mode** lets you trade regional radar hotspots, verified cameras, and false-alert lockouts with fellow drivers as portable `.json` **Intel Packs**—while protecting your privacy and safety.

### Exporting an Intel Pack
1. Open the **Heatmap** tab and tap **Share Intel**.
2. Tap the map squares (regions) you want to include.
3. Choose a **Road Filter**:
   - **All Roads** — includes all eligible road intel in the selected squares.
   - **Thin Surface** — trims minor neighborhood clutter while keeping main corridors.
   - **Highways Only** — shares highway corridors only.
4. Review the export preview and save the `.json` pack.

### Built-In Privacy & Safety Guardrails
RadarHUD automatically scrubs personal driving patterns before anything leaves your phone:
- **Blurs Exact Coordinates & Clusters Hits:** Coordinates are rounded and nearby same-band hits are grouped together with broad hit counts rather than exact timestamps or personal trip trails (only your intentionally locked manual pins keep tighter placement).
- **Strips Neighborhood Street Names:** Only highway names are kept in exported packs; local residential streets are removed, and your export handle rotates per export.
- **Home & Work Privacy Warning:** If your selected map squares overlap your saved **Home** or **Work** location, RadarHUD warns you immediately and gives you a 1-tap **Drop Home/Work Tiles** button before you export.
- **No Raw Map Dumps:** Only corroborated cameras and your real intel are exported—never raw OpenStreetMap caches or API keys.
- **Safety Always Wins on Import:** Imported packs can **never** lock out or suppress **Ka**, **Laser**, or **POP** alerts.

### Importing & Removing Packs
- **Import Preview:** Opening a shared `.json` pack shows an **Import Preview** of every hotspot, camera, and suggested lockout before anything is added to your map.
- **1-Tap Removal:** Open **Manage Packs** anytime to see installed Intel Packs and remove any pack completely with a single tap (**Remove Imported Pack**).

---

## 7. Garage Vehicle Profiles, Custom Themes, Voice Commands, Backups & Troubleshooting

### Garage Vehicle Profiles (`More → Garage`)
- **Starter Car Tip:** New installs include a ready-to-use **Vapor Blue Mustang Mach-E** example profile so you can test the app right away. Once you pair or create your own vehicle, toggle **Keep in Garage**, move it to **#1** with **↑ / ↓** for standalone launches, and optionally remove the starter car with a **1.5-second hold-to-forget**.
- **Automatic Bluetooth Switching:** Link each vehicle profile to your car's Bluetooth head unit. Whenever your phone connects to that car, RadarHUD automatically loads that vehicle's avatar, EV/ICE settings, and preferences.
- **16+ Customizable Top-Down Avatars:** Choose from 5 featured models (**Mustang Mach-E**, **Mustang Fastback/Convertible**, **Ford Flex**, **BMW E93**, **Lucid Air**), 10 everyday archetypes (**Sedan**, **Station Wagon**, **Hot Hatch**, **Sports Coupe**, **Muscle Car**, **Convertible**, **Crossover**, **SUV / 4×4**, **Pickup Truck**, **Motorcycle**), plus 5 fun **Mystery (`?`)** vehicles with animated effects (and a **Test Animations** switch while parked).
- **Paint, Roof & Reactive Effects:** Pick factory paint swatches or any custom hex color, **Gloss / Matte / Metallic** finishes, racing stripes, headlight color temperature, **Weather-Actuated Convertible/Sunroof** (automatically opens when dry and above your chosen temperature, closes if rain starts), and opt-in **Reactive Brake Lights**, **Alert Halo**, and **High-Speed Slipstream**.
- **Per-Car Android Auto Screen Shape, Smooth Heading-Up Car-Position Glide & HUD/Dialog Trims (`Advanced AA HUD & Dialog Trims`):** Auto-detect or override your car's display shape (**Standard Rectangle**, **Right-Wing / Teardrop**, **Slanted / Trapezoid**, or **Circular / 4-Corner**), choose **Session** bar placement (`Auto`, `Standard Top-Right`, `Compact Left-Tuck`) and map action orientation (`Auto`, `Vertical Right Rail`, `Horizontal Above Pod`), adjust the parked/passenger-gated **Heading-Up Car Position** slider (`50%–80%`, default `68%`, saved across Garage and Master Backups) with speed hysteresis and smooth cubic ease-in-out camera gliding between the centered stationary view and the forward-look moving position on Android Auto and phone maps (resetting smoothly when stationary, panning, in North-Up mode, in Route Overview, or on Arrival Debrief)—complete with a parked **`Preview Slide`** button inside Garage display trims to preview the slide down, pause, and float back to center—and dial in top/left/right/bottom HUD edge trims, dialog X/Y offsets, and copy/paste shareable trim presets with drivers of the same car model.

### Cockpit Themes & Custom `.zip` Theme Packs
Open **Garage → Cockpit Themes** to customize your look and audio cues:
- **Built-In Themes:** Includes **Default**, **Retro**, **Outrun**, **Clean EV**, and the Enthusiast **Pit Wall** motorsport theme (with 5 race classes, 27 team liveries, custom car numbers `0–99`, and race-engineer voice callouts—you can keep your regular Garage car avatar if you prefer).
- **Custom `.zip` Theme Packs:** Import up to **10 community `.zip` theme packs** with custom colors, typography, vehicle sprites, and short audio cues. Themes never modify your saved Garage profiles and can never override critical threat colors. See [`THEME_SPEC.md`](THEME_SPEC.md) for creating your own packs.

### Push-to-Talk Voice Commands & `< 8 s` Alert Recap
Tap the explicit push-to-talk mic button on the Phone Map / Cockpit, Android Auto Search, or Android Auto Quick Actions (never always-on hotword listening). Commands run locally first for instant response, Android Auto voice status banners auto-dismiss cleanly after 4 seconds, and a full **Voice Commands Cheat Sheet** card is built right into **More → About**:

| Goal | Example Phrases |
| :--- | :--- |
| **Mute / Unmute** | `"mute"`, `"mute radar"`, `"quiet"`, `"unmute"`, `"resume radar"` |
| **Lockout False Alert** | `"lockout"`, `"mark false"`, `"false alert"` *(K/X/MRCD only; Ka & Laser are safely refused)* |
| **5-Minute Alert Recap (`< 8 s`)** | `"what did I miss"`, `"alert recap"`, `"recent alerts"`, `"missed alerts"` *(summarizes up to 3 recent alerts from the past 5 minutes in under 8 seconds; immediately preempted if a live radar or laser alert arrives)* |
| **Vote on Road Alert** | `"still there"`, `"confirm police"`, `"not there"`, `"all clear"` |
| **Report Police** | `"report police"`, `"report speed trap"` *(requires WzSabre)* |
| **Drop User Mark** | `"user mark"`, `"drop mark"` *(Uniden R4/R8/R9)* |
| **Switch Cockpit Theme** | `"switch theme to <name>"`, `"change theme to <name>"`, `"use <name> theme"` *(switches among themes available in your active driver mode)* |
| **Navigation & AA Handoff** | 14 direct phrases (`"navigate to <place>"`, `"go to ..."`, `"take me to ..."`, `"directions to ..."`, `"route to ..."`, `"destination ..."`, `"set course for ..."`, `"beam me to ..."`, `"plot a course to ..."`, `"teleport me to ..."`, `"launch control to ..."`, `"engage warp drive to ..."`, `"let's cruise to ..."`, `"punch it to ..."`), `"nearest"` / `"closest"` place searches with any phrase, `"find nearest <place>"`, `"stop route"`, `"cancel navigation"`, plus native Android Auto `geo:` / `NAVIGATE` destination handoff *(zero automatic navigation voice prompts)* |
| **Summaries, Trips & Help** | `"what can I say"`, `"voice commands"`, `"voice help"`, `"threat summary"`, `"brief me"`, `"save trip"`, `"end trip"` |
| **AI Co-Pilot** | Any other natural question *(when a Gemini API key is configured)* |

### Settings Quick Reference (10 Accordions)
All settings live in 10 collapsible sections (stacked on phones, 5+5 columns on tablets/foldables):
1. **General & Setup** — Imperial/Metric units, 12h/24h clock, App Theme, and re-running the Setup Wizard.
2. **Radar & Quiet Ride** — Low-Speed Quiet Ride, Mute Under Speed Limit, Auto-Mute timers, Auto-Lockout pass count, BSM Manufacturer Filters, and K-Band Verifier.
3. **Lockouts & Garage Zones** — Manage active GPS lockouts and saved Garage Mute Zones (including which bands mute inside saved garages).
4. **Audio & Voice** — Spoken TTS alerts, audio ducking, synthesized alert tones, Volume Key Quick Mute, and voice command controls.
5. **Navigation & Map** — Map style (`Street / Satellite / Hybrid`), Orientation, Speed Auto-Zoom (`Tight / Wide`), Route Avoidances, Enthusiast Driver's Route, Live Traffic, Weather Radar, and ADS-B Aerial Patrol.
6. **HUD, Gauges & Timing** — **Compact Trip Pill (Thin Nav)** toggle, **`±2 / ±3 / ±5 min` Quick Reroute / ETA Deadband** chips, Android Auto top HUD text size, Altitude pill, Telemetry Gauge Slot (`None / G-Force / Altimeter / Both`), G-meter comet tail, IO Ka ghost tail, and Headlight / Cluster TBT options.
7. **Cameras & WzSabre** — Speed & Red-Light Camera alerts, regional camera sync (`25 / 50 / 100 mi`), and the **Waze Filters** sub-menu.
8. **Road Controls** — Upcoming Traffic Lights & Stop Signs (`10 / 15 / 25 mi` radius), Directional Stop-Sign Auto-Ignore, 7-day Wi-Fi refresh, and **Sync Now**.
9. **API Keys & Services** — Optional encrypted TomTom, Gemini, and custom API keys plus live service health badges.
10. **Trips & Storage** — One-file **Master App Backup & Restore (`.zip`)**, 7-day Breadcrumbs toggle, Offline Map Tile Cache size (**250–750 MB** slider & clear cache), and local storage tools.

### Backups, Local Privacy & Diagnostic `.zip` Export
RadarHUD has **zero developer servers, zero accounts, and zero ads**. Everything stays on your phone with automatic storage caps (25 MB telemetry log, 20 MB session exports, 5 MB Bluetooth log, 250–750 MB offline map tiles, and 30 saved trips):
- **Master App Backup & Restore (`.zip`):** Under **Settings → Trips & Storage** (and right on the **First-Install Welcome** screen when upgrading builds or switching phones), export or restore your entire RadarHUD setup in a single `.zip` file—including all Standard and Enthusiast settings, optional saved API keys (via the **Include & Restore Saved API Keys** toggle), Garage & Guest vehicles with Android Auto display trims, custom themes, downloaded speed & red-light cameras, traffic lights & stop signs, heatmap history & lockouts (keeping `Ka`, `Laser`, and `POP` permanently protected), favorites, saved trips, 7-day breadcrumbs, and performance runs.
- **Heatmap & Lockouts Backup:** In **Heatmap**, export or import `.json` backups in **Curated** mode (manual lockouts, garage mute zones, and your road-control edits) or **Full** mode (also includes auto-learned lockouts and cached cameras). API keys are never exported in JSON backups.
- **Garage Backup:** In **Garage**, export or import all your vehicle profiles as `.json`.
- **1-Button Diagnostic `.zip` Export & Persistent Activity Log:** Recent diagnostic activity logs persist cleanly across background service restarts. When sharing logs for troubleshooting or bug reports, use **Export Diagnostics (.zip)** to save a single portable archive using Android's standard file picker (no broad storage permissions required). It defaults to **Sanitized** mode—automatically redacting API keys and sensitive tokens—with an optional **Full / Raw** mode if you need unredacted logs for your own inspection.

### Troubleshooting & FAQ

**My radar detector won't connect over Bluetooth.**
1. Check that **Nearby Devices / Bluetooth** is granted and Battery Usage is set to **Unrestricted**.
2. Confirm Bluetooth is turned on in your detector's menu and close any other radar apps that may already be connected.
3. Open **Devices**, choose your detector brand (or **Auto-Detect**), and tap **Scan**—or tap the **Detector Status Pill** on Android Auto for an instant 8-second scan.

**RadarHUD isn't showing up on my Android Auto screen.**
- Android Auto requires sideloaded apps to be installed via an approved installer method (such as KingInstaller or ADB) and **Unknown sources** enabled in Android Auto Developer settings. See [`INSTALL_APK.md`](INSTALL_APK.md) for the full step-by-step checklist.

**Why is the `REPORT` button missing on Android Auto?**
- That's normal when **WzSabre** isn't installed. RadarHUD hides it automatically to keep the map uncluttered; once WzSabre (v2.3+) is installed, it appears on its own.

**Why are some Settings or Garage controls locked while driving?**
- Above **5 mph**, Motion Safety Lock prevents distracted editing. A passenger can tap **I'm a Passenger** to unlock controls for the current trip.

**Why don't I see the G-Force or Altimeter gauge on Android Auto?**
- Make sure you're in **Enthusiast Mode** and **Settings → HUD, Gauges & Timing → Telemetry Gauge Slot** is not set to `None`. Note that compact **800×480** head units automatically hide the gauge pod so speed and turn cards stay easy to read.

**Why did Satellite view or live traffic switch back to standard maps?**
- Satellite maps and live traffic require an optional **TomTom API Key** in **Settings → API Keys & Services**. If you already added one, you may have reached TomTom's daily free-tier limit—RadarHUD automatically falls back to free maps/routing until midnight UTC and switches back on its own.

**My car has a curved, angled, or right-wing Android Auto screen and an edge looks clipped.**
- Open **More → Garage** while parked, expand your active vehicle's **Advanced AA HUD & Dialog Trims** section, and adjust the screen-shape override, Session bar / action-button placement, or top/left/right/bottom HUD trims and dialog offsets (or paste a shared preset for your vehicle model).

**Does RadarHUD track my location when I'm not driving?**
- **No.** RadarHUD never asks for background location access. GPS runs only while the app is open on screen or while its visible driving notification is active.
