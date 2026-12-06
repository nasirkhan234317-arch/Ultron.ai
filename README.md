# ULTRON AI v2.0 — Cyber Avatar, Voice Lock, Safe UPI & AI Tools Commander

**ULTRON AI v2.0** is an advanced native Kotlin Android AI Assistant that controls your entire smartphone by voice — featuring a **Cybernetic Animated AI Avatar**, **Biometric Voice Lock ("Only My Voice")**, **Custom Voice Commands**, **Safe UPI Payment Automation**, and **Master AI Tool Orchestration**.

---

## What's New in v2.0

1. **Cybernetic Animated AI Avatar (`UltronOrbView`)**
   - 60fps futuristic Ultron Hologram Head with blinking glowing visor eyes, live **lip-syncing voice mouth bars**, and a 24-bar circular audio spectrum equalizer
   - **AI Avatar Studio** in Settings: choose between *Ultron Cyber Avatar*, *Arc Reactor Core*, or *Tactical Visor HUD*, plus 4 neon hologram themes (*Crimson*, *Jarvis Cyan*, *Quantum Violet*, *Matrix Emerald*)
2. **Biometric Voice Lock — Only Your Voice Wakes Ultron (`VoicePrintManager` + `VoiceBiometricWakeListener`)**
   - Pure-Kotlin on-device DSP speaker verification using 16-band Log-Mel spectral filterbanks, fundamental vocal pitch (F0), and wake-phrase temporal contour
   - Record 3 samples of *"Hey Ultron"* inside Settings → Ultron verifies your voiceprint in <25ms and blocks unknown speakers!
   - Includes a live **Test Match** tool and adjustable strictness slider
3. **Custom Voice Commands & Macros (`CustomCommandManager`)**
   - Build unlimited custom voice triggers (e.g., `"gaming mode"`, `"good morning"`, `"pay rahul"`, `"ask chatgpt"`) directly in Settings **or by voice**!
   - Supports Multi-Step AI Prompts, Instant App Launch, External AI Tools, UPI Payment Shortcuts, Custom Webhooks, and Voice Replies
4. **Safe UPI & Payment Automation (`PaymentController`)**
   - Voice-controlled payments via **Google Pay**, **PhonePe**, **Paytm**, **BHIM**, and universal `upi://pay` deep links
   - **1-tap QR Scanner** launch (*"GPay QR scanner kholo"*)
   - **Mandatory Voice Confirmation Guard** (*"Confirm"* / *"Cancel"*) + **UPI PIN Protection** — Ultron prepares recipient & amount and ALWAYS stops cleanly before the UPI PIN keypad
5. **Master AI Tools Orchestrator (`AiToolsController`)**
   - Launches and operates **ChatGPT, Claude, Perplexity, Gemini, DeepSeek, Copilot, Grok, Canva, Notion, GitHub, CapCut** (types your prompt & submits via Accessibility!)
   - **Built-in AI Image Generator** — creates AI artwork and saves straight into `Pictures/UltronAI/` Gallery
   - **Live Screen Vision Analyzer** (*"Screen dekho aur explain karo"*)
   - **Live Web Research & Summarizer** + **Automation Webhooks** (n8n, Zapier, Make, Home Assistant)

---

## Example Hinglish & English Voice Commands

| Feature | Voice Command Examples |
|---|---|
| **UPI Payments** | *"Rahul ko GPay se 500 rupaye bhejo"* → *"Confirm"*, *"PhonePe QR scanner kholo"* |
| **AI Tools** | *"ChatGPT khol kar Python code likhwao"*, *"Perplexity par latest AI news search karo"* |
| **AI Image Gen** | *"Cyberpunk Iron Man ki AI image banao"* |
| **Screen Vision** | *"Screen dekho aur batao kya likha hai"*, *"Is math question ko solve karo"* |
| **Custom Commands** | *"Gaming mode"*, *"Good morning"*, *"Ek custom command banao..."* |
| **Full Phone Control** | *"Rahul ko WhatsApp karo 10 min mein aa raha hu"*, *"Torch on karo"*, *"Notifications padho"* |
