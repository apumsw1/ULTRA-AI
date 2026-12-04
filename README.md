# ULTRA AI — JARVIS-Style Android AI Agent

ULTRA AI is an integrated, tool-using Android AI agent built with Kotlin and Jetpack Compose, powered by multi-provider routing across Firebase AI Logic (`Firebase.ai`), OpenAI / Gemini / Cloudflare Workers AI via the `ultra-ai-voice` Cloudflare Worker gateway, and AES-256-GCM encrypted local Room memory.

- **GitHub Repository**: `https://github.com/apumsw1/ULTRA-AI` (`main`)
- **Production Cloudflare Worker**: `https://ultra-ai-voice.ultraloader.workers.dev/`

## Architecture Overview

- **AI Brain (`com.ultra.assistant.brain`, `awareness`, `research`, `security`)**:
  - `AIEngine` & `ModelRouter`: Multi-provider routing across **`AUTO`**, **`GEMINI`** (`gemini-3.8-flash`, `gemini-3.5-flash-lite`, `gemini-4-argon`, TTS `gemini-3.8-flash-tts`), **`OPENAI`** (`gpt-4o-mini`, Whisper, `tts-1` via Worker), and **`CLOUDFLARE_WORKER`** (Workers AI `@cf/meta/llama-3.1-8b-instruct`).
  - `IntentEngine`, `ReasoningEngine`, `AgentOrchestrator` (10 specialized roles), `ThinkingEngine`, `PersonalityEngine` (6 modes + full mix-language mirroring), `FeedbackLearningManager`, `AwarenessEngine`, `ResearchEngine`, `SecurityManager`, `ContextManager`, `TaskPlanner`, `ResultVerifier`, and `AgentManager`.
- **Android Control Engine (`com.ultra.assistant.control`)**:
  - `UltraAccessibilityService` & `ScreenController`: Reads accessible UI trees, clicks controls by text/viewId, enters text into non-password fields, scrolls, and performs global back navigation.
  - `AppController`: Enumerates launchable apps, checks availability, launches apps, and opens Android App Info.
  - `UltraNotificationListenerService` & `NotificationRepository`: Captures permitted notifications with OTP/credential redaction.
  - `SmsController`: Prepares contextual SMS drafts via `ACTION_SENDTO`; sends directly only when configured as the device's default SMS handler and explicitly confirmed.
  - `BrowserController`: Validates `http://` / `https://` URLs and launches Google or YouTube Music search.
  - `DeviceManagementController` + `UltraDeviceAdminReceiver`: Reads device diagnostics and executes `lockNow()` only when user-activated in Android Device Admin settings.
- **Typed Tool Execution (`com.ultra.assistant.tools`)**:
  - 24 synchronized tools (`open_app`, `search_youtube`, `control_media_volume`, `toggle_flashlight`, `open_device_settings`, `make_phone_call`, `navigate_system`, `get_accessible_screen`, `read_screen_aloud`, `click_ui_element`, `type_text`, `scroll_screen`, `press_back`, `get_notifications`, `prepare_sms`, `manage_email`, `open_browser`, `search_web`, `get_device_information`, `create_reminder`, `manage_approved_automation`, `configure_assistant_voice`, `manage_memory`, `deep_research`) with argument validation, risk levels (`LOW`/`MEDIUM`/`HIGH`), confirmation dialogs, and session audit logs.
- **Voice, Localization & Overlay (`com.ultra.assistant`)**:
  - `VoiceAssistantService` (foreground microphone service), `ContinuousAudioCaptureEngine` (including RIFF/WAVE header unwrapping via `VoiceAudioMath.unwrapWavIfPresent`), `VoiceAudioController` (PCM16 `AudioTrack` + fallback Android TTS), `WakeWordEngine`, `LanguageManager` + `AppStrings` (English UI by default with independent Voice/Chat full mix-language detection for English, বাংলা, हिन्दी, Banglish, Hinglish), spoken voice/personality switching, `FloatingDot`, and WorkManager `TaskReminderWorker`.
- **Dual-Tier Encrypted Memory & Privacy (`com.ultra.assistant.memory`)**:
  - Ephemeral RAM session store + Room v4 FTS4 & 64-dim cosine semantic search database (`MemorySemanticIndex`) with `MemoryCrypto` (Android Keystore AES-256-GCM), `PrivacyGuard` (blocks OTPs/passwords/tokens/private SMS & notifications), TTL expiration, and sanitized JSON backup export (`MemoryManager.exportMemoriesJson()`).

## Cloudflare Workers (`ultra-ai-voice`) Setup & API (`v3.2.0`)

- **Official Worker Base URL**: `https://ultra-ai-voice.ultraloader.workers.dev/`
- **GitHub Source Connection**: Connect Cloudflare Workers Builds strictly to **`apumsw1/ULTRA-AI`** (`main` branch), never the legacy `ULTRA-AI-Assistant` repo.
- **Public Health Endpoints**:
  - `GET /` & `GET /health` — Safe service status, version (`3.2.0`), active Gemini TTS model (`gemini-3.8-flash-tts`), tool count (`24`), `availableProviders`, and boolean readiness flags (`authConfigured`, `workersAiConfigured`, `geminiConfigured`, `openaiConfigured`, `d1Configured`, `kvConfigured`) with zero secret exposure.
- **Authenticated Endpoints** (`Authorization: Bearer <ULTRA_AUTH_TOKEN>`):
  - `GET /api/status` — Authenticated Gateway & model diagnostics (`authVerified`, `availableProviders`, `firebaseAuth` metadata).
  - `GET /api/tools`, `POST /api/tools/validate`, `POST /api/execute` — Tool catalog, argument validation, `HIGH`-risk confirmation gating, and D1 audit recording.
  - `POST /api/voice` — Strict provider routing (`auto`, `gemini`, `openai`, `cloudflare`) + trailing turn deduplication + structured error taxonomy (`auth`, `quota`, `model`, `timeout`, `server`).
  - `POST /api/tts` — Gemini `gemini-3.8-flash-tts` + OpenAI `tts-1` PCM speech synthesis (`24000 Hz`, RIFF/WAVE unwrapped).
  - `POST /api/transcribe` — Multilingual audio transcription (`gemini-3.5-flash-lite` / OpenAI Whisper / Cloudflare Whisper).
  - `POST /api/research` — Multi-source citations (Wikipedia, DuckDuckGo, GitHub).
  - `POST /api/awareness`, `GET/POST/DELETE /api/memory`, `GET/POST/DELETE /api/automation`, `GET/POST /api/tasks`, `GET /api/audit`.

```bash
# 1. Configure encrypted Worker secrets (do not commit values to git)
npx wrangler secret put ULTRA_AUTH_TOKEN
npx wrangler secret put GEMINI_API_KEY
npx wrangler secret put OPENAI_API_KEY
# Optional Modal DeepSeek Proxy Auth & Autonomous GitHub PR proxy secrets:
# npx wrangler secret put MODAL_KEY
# npx wrangler secret put MODAL_SECRET
# npx wrangler secret put GITHUB_TOKEN

# Existing Cloudflare D1 (ultra-loader-db) and ULTRA_KV are already bound in wrangler.toml.
# Never create a duplicate DB or wipe existing tables.

# 2. Verify & deploy Worker
npm run check && npm test
npx wrangler deploy
```

## CI/CD Workflows (`.github/workflows/`)

- **`deploy-worker.yml`**: Runs `npm run check` (`node --check src/index.js`) and `npm test` (`node --test tests/worker.test.mjs`), requires `CLOUDFLARE_API_TOKEN` + `CLOUDFLARE_ACCOUNT_ID` on pushes to `main` (fails rather than skipping), deploys `ultra-ai-voice`, and verifies live `/health` returns `ok: true`.
- **`build-apk.yml`**: Requires `ULTRA_AUTH_TOKEN` GitHub Secret and writes it securely to `.env` (`umask 077`, never echoed) for `BuildConfig.ULTRA_AUTH_TOKEN`, runs `lintDebug`, `testDebugUnitTest`, and `assembleDebug`, uploads `ULTRA-AI-debug-apk`, and conditionally builds `ULTRA-AI-release-apk` when release signing secrets are set.

## Permissions & Revocation Guide

- **Microphone & Notifications**: Requested at runtime for voice recognition and WorkManager reminders. Revoke anytime in Android App Settings.
- **Accessibility Service**: Opt-in in `Settings > Accessibility > ULTRA AI`. Password fields are never written to or harvested.
- **Notification Access**: Opt-in in `Settings > Notification access`. Sensitive OTP/pin strings are automatically redacted.
- **Display Over Other Apps**: Opt-in for the optional `FloatingDot` quick-launch orb.
- **Device Administrator**: Opt-in for voice/agent `lock_screen`. Deactivate in `Settings > Security > Device admin apps` before uninstalling.

## Building & Testing Locally

```bash
npm run check && npm test
gradle :app:testDebugUnitTest
gradle :app:assembleDebug
```
