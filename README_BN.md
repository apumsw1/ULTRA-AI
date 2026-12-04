# ULTRA AI — JARVIS-ধাঁচের অ্যান্ড্রয়েড এআই এজেন্ট

ULTRA AI হলো Kotlin ও Jetpack Compose-ভিত্তিক একটি সম্পূর্ণ টুল-ব্যবহারকারী অ্যান্ড্রয়েড এআই এজেন্ট, যা Firebase AI Logic (`Firebase.ai`), Cloudflare Worker গেটওয়ে (`ultra-ai-voice`), এবং AES-256-GCM এনক্রিপ্টেড লোকাল Room মেমরি ব্যবহার করে।

- **GitHub রিপোজিটরি**: `https://github.com/apumsw1/ULTRA-AI` (`main` ব্রাঞ্চ)
- **অফিশিয়াল Cloudflare Worker URL**: `https://ultra-ai-voice.ultraloader.workers.dev/`

## মূল আর্কিটেকচার

- **AI Brain (`com.ultra.assistant.brain`)**:
  - `AIEngine` ও `ModelRouter`: **`AUTO`**, **`GEMINI`** (`gemini-3.8-flash`, `gemini-3.5-flash-lite`, `gemini-4-argon`, TTS `gemini-3.8-flash-tts`), **`OPENAI`** (`gpt-4o-mini`, Whisper, `tts-1`), এবং **`CLOUDFLARE_WORKER`** (Workers AI) এর মধ্যে মাল্টি-প্রোভাইডার রাউটিং।
  - `IntentEngine`, `ReasoningEngine`, `AgentOrchestrator` (১০টি এজেন্ট), `ThinkingEngine`, `PersonalityEngine` (মিক্সড বাংলা/English/हिन्दी/Banglish/Hinglish), `ResearchEngine`, ও `AgentManager`।
- **Android Control Engine (`com.ultra.assistant.control`)**:
  - `UltraAccessibilityService` ও `ScreenController`: অ্যাক্সেসিবল স্ক্রিন রিডিং, বাটন ক্লিক, নন-পাসওয়ার্ড ফিল্ডে টাইপিং, স্ক্রলিং এবং ব্যাক ন্যাভিগেশন।
  - `AppController`, `UltraNotificationListenerService`, `SmsController`, `BrowserController`, ও `DeviceManagementController`।
- **ভয়েস এবং মেমরি**:
  - মিক্সড বাংলা, English ও हिन्दी ভয়েস সাপোর্ট (`LanguageManager`), `VoiceAudioMath.unwrapWavIfPresent` সহ প্রাকৃতিক `gemini-3.8-flash-tts` ও OpenAI অডিও প্লেব্যাক, ফ্লোটিং ডট এবং WorkManager রিমাইন্ডার।
  - `MemoryCrypto` (Android Keystore AES-256-GCM), `PrivacyGuard`, এবং JSON মেমরি এক্সপোর্ট (`exportMemoriesJson`)।

## Cloudflare Workers (`ultra-ai-voice` v3.2.0) ডিপ্লয়মেন্ট ও সেটআপ

1. Cloudflare ড্যাশবোর্ডে Worker-এর GitHub কানেকশন অবশ্যই **`apumsw1/ULTRA-AI`** (`main` ব্রাঞ্চ)-এ সেট করুন (পুরোনো `ULTRA-AI-Assistant` রিপোজিটরি ব্যবহার করবেন না)।
2. Worker Secrets কনফিগার করুন (`wrangler.toml`-এ বিদ্যমান `ultra-loader-db` এবং `ULTRA_KV` আগে থেকেই কনফিগার করা আছে):

```bash
npx wrangler secret put ULTRA_AUTH_TOKEN
npx wrangler secret put GEMINI_API_KEY
npx wrangler secret put OPENAI_API_KEY
# ঐচ্ছিক Modal DeepSeek ও GitHub Evolution সিক্রেট:
# npx wrangler secret put MODAL_KEY
# npx wrangler secret put MODAL_SECRET
# npx wrangler secret put GITHUB_TOKEN

npm run check && npm test
npx wrangler deploy
```

3. **Worker এন্ডপয়েন্টসমূহ**:
   - পাবলিক: `GET /`, `GET /health`
   - অথেনটিকেটেড (`Authorization: Bearer <ULTRA_AUTH_TOKEN>`): `GET /api/status`, `GET /api/tools`, `POST /api/tools/validate`, `POST /api/execute`, `POST /api/voice`, `POST /api/tts`, `POST /api/transcribe`, `POST /api/research`, `POST /api/awareness`, `GET/POST/DELETE /api/memory`, `GET/POST/DELETE /api/automation`, `GET/POST /api/tasks`, `GET /api/audit`।

## GitHub Actions (`.github/workflows/`)

- **`deploy-worker.yml`**: Node syntax ও Worker টেস্ট চালিয়ে `CLOUDFLARE_API_TOKEN` এবং `CLOUDFLARE_ACCOUNT_ID` সিক্রেট থাকলে স্বয়ংক্রিয়ভাবে Worker ডিপ্লয় করে।
- **`build-apk.yml`**: `lintDebug`, `testDebugUnitTest`, ও `assembleDebug` চালিয়ে Debug APK তৈরি করে, এবং রিলিজ সাইনিং সিক্রেট (`RELEASE_KEYSTORE_BASE64`, `STORE_PASSWORD`, `KEY_PASSWORD`) থাকলে স্বাক্ষরিত Release APK তৈরি করে।

## লোকাল বিল্ড ও টেস্ট

```bash
npm run check && npm test
gradle :app:testDebugUnitTest
gradle :app:assembleDebug
```
