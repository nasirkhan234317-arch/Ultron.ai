# ULTRON AI — Voice-Controlled Android Phone Assistant

**ULTRON AI** is a native Kotlin Android assistant that controls your entire smartphone hands-free via Hinglish & English voice commands, powered by Android's Accessibility Engine, Notification Listener, Floating HUD Overlay, and Google Gemini's autonomous multi-step AI loop.

---

## Key Capabilities

1. **Full-Screen Autonomous Automation (`UltronAccessibilityService`)**
   - Reads the live screen UI tree across any app (WhatsApp, YouTube, Instagram, Swiggy, Chrome, etc.)
   - Taps elements, types text, scrolls, swipes, navigates (`Back`, `Home`, `Recents`, `Screenshot`, `Lock Screen`)
   - Captures compressed Vision screenshots on Android 11+ when UI text nodes are hidden
2. **Instant System Controls (`SystemController` + `FastCommandRouter`)**
   - Works **instantly (<50ms) even offline**: Torch/Flashlight, Volume, Brightness, Calls, SMS, Alarms, Timers, App Launcher, Wi-Fi/Bluetooth settings panels, Media controls, Battery & Time
3. **Floating Ultron HUD & "Hey Ultron" Wake Word (`UltronOverlayManager` + `UltronVoiceEngine`)**
   - Glowing crimson animated Arc-Reactor HUD orb draggable over any app
   - Continuous background listening for `"Hey Ultron"` / `"Ultron"` (including phonetic Indian-accent variants)
   - One-tap emergency **STOP** button on the HUD to abort any running automation instantly
4. **Notification Reader, Direct Voice Reply & Personal Memory**
   - Reads incoming notifications aloud (`UltronNotificationListenerService`)
   - Directly replies to WhatsApp/SMS/Telegram/Instagram notifications via Android `RemoteInput` without leaving your current screen
   - Persistent **Personal Memory Bank** (`PersonalMemoryManager`) — say *"Ultron yaad rakhna..."* or manage facts in Settings

---

## Sample Hinglish & English Voice Commands

| Category | Example Commands |
|---|---|
| **WhatsApp Automation** | *"Hey Ultron, Rahul ko WhatsApp par message bhejo ki main 10 minute mein aa raha hu"* |
| **YouTube & Media** | *"YouTube par Arijit Singh ka gaana chalao"*, *"Next song"*, *"Music pause karo"* |
| **Calls & SMS** | *"Maa ko call laga do"*, *"Rahul ko SMS bhejo ki ghar pahunch gaya"* |
| **Notifications** | *"Notifications padho"*, *"Rahul ke message par reply kar do haan aa raha hu"* |
| **System Controls** | *"Torch on karo"*, *"Brightness 80 percent karo"*, *"Volume full karo"*, *"Subah 7 baje ka alarm lagao"* |
| **Screen Navigation** | *"Niche scroll karo"*, *"Screenshot lo"*, *"Back jao"*, *"Phone lock karo"* |
| **Personal Memory** | *"Yaad rakhna mere Wi-Fi ka password hello123 hai"*, *"Mera Wi-Fi password kya tha?"* |

---

## How to Build the APK (2 Ways)

### Option 1: Build APK Directly on GitHub (No PC Needed!)
1. Create a free GitHub repository and push this `ultron-ai/` folder.
2. Open the **Actions** tab on GitHub — the included [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) workflow automatically runs **Build Ultron AI APK**.
3. Wait ~2 minutes, open the finished run, and download **`ultron-ai-debug-apk`** (`app-debug.apk`).
4. Install `app-debug.apk` on your Android phone!

### Option 2: Build in Android Studio / Local Machine
```bash
gradle assembleDebug
# Output APK: app/build/outputs/apk/debug/app-debug.apk
```

---

## First-Time Setup on Phone

1. Open **ULTRON AI** and tap the 4 status pills at the top to grant:
   - **Mic & Calls** (Microphone, Contacts, Call, SMS, Notifications)
   - **Screen Control** → Enable *ULTRON AI Phone Controller* in Android Accessibility Settings
   - **Floating HUD** → Allow *Display over other apps*
   - **Notif Reader** → Allow *ULTRON AI Notification Reader*
2. Tap the **Settings** gear icon (top right):
   - Paste your free **Google Gemini API Key** from [aistudio.google.com](https://aistudio.google.com/apikey)
   - Customize your name (e.g., *Boss*), wake words, voice pitch, and personal memories
3. Turn ON **Floating HUD** and **Hey Ultron** switches on the dashboard — you're live!
