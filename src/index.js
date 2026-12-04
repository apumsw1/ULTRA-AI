/**
 * ULTRA AI — Cloudflare Worker Gateway & Agent Control Plane
 * Free Plan compatible: supports Cloudflare Workers AI (`env.AI`), Gemini REST, OpenAI,
 * plus optional D1 SQLite & KV rate limiting.
 */

const WORKER_BASE_URL = "https://ultra-ai-voice.ultraloader.workers.dev/";
const WORKER_VERSION = "3.2.0";
const UPSTREAM_TIMEOUT_MS = 25000;
const DEFAULT_GEMINI_MODEL = "gemini-3.8-flash";
const FALLBACK_GEMINI_CHAT_MODEL = "gemini-3.5-flash-lite";
const DEFAULT_GEMINI_TRANSCRIBE_MODEL = "gemini-3.5-flash-lite";
const DEFAULT_GEMINI_TTS_MODEL = "gemini-3.8-flash-tts";
const FALLBACK_GEMINI_TTS_MODEL = "gemini-3.8-flash-lite-tts";
const DEFAULT_CF_AI_MODEL = "@cf/meta/llama-3.1-8b-instruct";
const DEFAULT_MODAL_MODEL = "deepseek-v4.1-flash";
const DEFAULT_DEEPSEEK_CHAT_URL = "https://api.deepseek.com/v1/chat/completions";
const DEFAULT_DEEPSEEK_MODEL = "deepseek-chat";
const PROVIDER_COOLDOWN_MS = {
  QUOTA_EXHAUSTED: 5 * 60 * 1000,
  RATE_LIMITED: 60 * 1000,
  AUTHENTICATION_FAILED: 2 * 60 * 1000,
  TRANSIENT: 30 * 1000
};
const ALLOWED_GEMINI_CHAT_MODELS = new Set([
  "gemini-3.8-flash",
  "gemini-3.5-flash-lite",
  "gemini-4-argon"
]);
const ALLOWED_GEMINI_TTS_MODELS = new Set([
  "gemini-3.8-flash-tts",
  "gemini-3.8-flash-lite-tts"
]);

const envHealthRegistry = new WeakMap();
const fallbackHealthRegistry = new Map();

function getHealthMap(env) {
  if (!env || typeof env !== "object") return fallbackHealthRegistry;
  let map = envHealthRegistry.get(env);
  if (!map) {
    map = new Map();
    envHealthRegistry.set(env, map);
  }
  return map;
}

function getOrCreateProviderHealth(env, providerKey) {
  const map = getHealthMap(env);
  let record = map.get(providerKey);
  if (!record) {
    record = {
      provider: providerKey,
      status: "uninitialized",
      lastSuccessAt: null,
      lastErrorAt: null,
      lastErrorCode: null,
      lastErrorMessage: null,
      cooldownUntil: 0,
      model: null
    };
    map.set(providerKey, record);
  }
  return record;
}

function recordProviderSuccess(env, providerKey, model = null) {
  const record = getOrCreateProviderHealth(env, providerKey);
  record.status = "available";
  record.lastSuccessAt = new Date().toISOString();
  record.lastErrorCode = null;
  record.lastErrorMessage = null;
  record.cooldownUntil = 0;
  if (model) record.model = model;
}

function recordProviderFailure(env, providerKey, err, model = null) {
  const record = getOrCreateProviderHealth(env, providerKey);
  const norm = err?.normalizedError || "NETWORK_ERROR";
  const now = Date.now();
  let cooldownMs = PROVIDER_COOLDOWN_MS.TRANSIENT;
  let status = "temporarily_unavailable";
  if (norm === "QUOTA_EXHAUSTED") {
    cooldownMs = PROVIDER_COOLDOWN_MS.QUOTA_EXHAUSTED;
    status = "quota_exhausted";
  } else if (norm === "RATE_LIMITED") {
    cooldownMs = PROVIDER_COOLDOWN_MS.RATE_LIMITED;
    status = "quota_exhausted";
  } else if (norm === "AUTHENTICATION_FAILED") {
    cooldownMs = PROVIDER_COOLDOWN_MS.AUTHENTICATION_FAILED;
    status = "authentication_failed";
  } else if (norm === "PROVIDER_DISABLED") {
    cooldownMs = 0;
    status = "disabled";
  }
  record.status = status;
  record.lastErrorAt = new Date(now).toISOString();
  record.lastErrorCode = norm;
  record.lastErrorMessage = String(redactLogValue(err?.message || "Provider failed")).slice(0, 220);
  record.cooldownUntil = cooldownMs > 0 ? now + cooldownMs : 0;
  if (model) record.model = model;
}

function isProviderInCooldown(env, providerKey) {
  const map = getHealthMap(env);
  const record = map.get(providerKey);
  if (!record || !record.cooldownUntil) return false;
  if (Date.now() >= record.cooldownUntil) {
    record.cooldownUntil = 0;
    if (record.status === "quota_exhausted" || record.status === "temporarily_unavailable") {
      record.status = "configured";
    }
    return false;
  }
  return true;
}

function resetProviderHealth(env, targetProvider = null) {
  const map = getHealthMap(env);
  if (targetProvider) {
    map.delete(targetProvider);
  } else {
    map.clear();
  }
}

function resolveModalConfig(env) {
  const rawUrl = typeof env?.MODAL_API_URL === "string" ? env.MODAL_API_URL.trim() : "";
  const modalApiKey = typeof env?.MODAL_API_KEY === "string" ? env.MODAL_API_KEY.trim() : "";
  const explicitModalKey = typeof env?.MODAL_KEY === "string" ? env.MODAL_KEY.trim() : "";
  const explicitModalSecret = typeof env?.MODAL_SECRET === "string" ? env.MODAL_SECRET.trim() : "";
  const deepseekKey = typeof env?.DEEPSEEK_API_KEY === "string" ? env.DEEPSEEK_API_KEY.trim() : "";
  const explicitModel = typeof env?.MODAL_MODEL === "string" ? env.MODAL_MODEL.trim() : "";

  let modalKey = explicitModalKey;
  let modalSecret = explicitModalSecret;
  let bearerKey = "";
  if (modalApiKey) {
    const colonIdx = modalApiKey.indexOf(":");
    if (!modalKey && !modalSecret && colonIdx > 0 && colonIdx < modalApiKey.length - 1) {
      modalKey = modalApiKey.slice(0, colonIdx).trim();
      modalSecret = modalApiKey.slice(colonIdx + 1).trim();
    } else {
      bearerKey = modalApiKey;
    }
  }

  if (rawUrl) {
    const cleanBase = rawUrl.replace(/\/+$/, "");
    let chatUrl;
    let modelsUrl;
    if (/\/chat\/completions$/i.test(cleanBase)) {
      chatUrl = cleanBase;
      modelsUrl = cleanBase.replace(/\/chat\/completions$/i, "/models");
    } else if (/\/v1$/i.test(cleanBase)) {
      chatUrl = `${cleanBase}/chat/completions`;
      modelsUrl = `${cleanBase}/models`;
    } else {
      chatUrl = `${cleanBase}/v1/chat/completions`;
      modelsUrl = `${cleanBase}/v1/models`;
    }
    return {
      configured: true,
      mode: "modal",
      baseUrl: cleanBase,
      chatUrl,
      modelsUrl,
      apiKey: bearerKey,
      modalKey,
      modalSecret,
      model: explicitModel || DEFAULT_MODAL_MODEL
    };
  }
  if (deepseekKey) {
    return {
      configured: true,
      mode: "deepseek",
      baseUrl: "https://api.deepseek.com/v1",
      chatUrl: DEFAULT_DEEPSEEK_CHAT_URL,
      modelsUrl: "https://api.deepseek.com/v1/models",
      apiKey: deepseekKey,
      modalKey: "",
      modalSecret: "",
      model: explicitModel || (typeof env?.DEEPSEEK_MODEL === "string" && env.DEEPSEEK_MODEL.trim()) || DEFAULT_DEEPSEEK_MODEL
    };
  }
  return {
    configured: false,
    mode: "none",
    baseUrl: "",
    chatUrl: "",
    modelsUrl: "",
    apiKey: "",
    modalKey: "",
    modalSecret: "",
    model: explicitModel || DEFAULT_MODAL_MODEL
  };
}

function buildModalAuthHeaders(cfg, extra = {}) {
  const headers = { ...extra };
  if (cfg?.modalKey && cfg?.modalSecret) {
    headers["Modal-Key"] = cfg.modalKey;
    headers["Modal-Secret"] = cfg.modalSecret;
  } else if (cfg?.modalKey && !cfg?.apiKey) {
    headers["Modal-Key"] = cfg.modalKey;
  }
  if (cfg?.apiKey) {
    headers.Authorization = `Bearer ${cfg.apiKey}`;
  }
  return headers;
}

function buildProviderHealthSnapshot(env) {
  const workersConfigured = Boolean(env?.AI);
  const geminiConfigured = Boolean(typeof env?.GEMINI_API_KEY === "string" && env.GEMINI_API_KEY.trim());
  const openaiConfigured = Boolean(typeof env?.OPENAI_API_KEY === "string" && env.OPENAI_API_KEY.trim());
  const modalCfg = resolveModalConfig(env);
  const defs = [
    ["workers_ai", workersConfigured, env?.CF_AI_MODEL || DEFAULT_CF_AI_MODEL],
    ["modal", modalCfg.configured, modalCfg.model],
    ["gemini", geminiConfigured, isValidGeminiChatModelId(env?.GEMINI_MODEL) ? env.GEMINI_MODEL.trim() : DEFAULT_GEMINI_MODEL],
    ["openai", openaiConfigured, env?.OPENAI_MODEL || "gpt-4o-mini"]
  ];
  const now = Date.now();
  const out = {};
  for (const [key, configured, defaultModel] of defs) {
    isProviderInCooldown(env, key);
    const rec = getOrCreateProviderHealth(env, key);
    const derivedStatus = !configured
      ? "disabled"
      : (rec.status === "uninitialized" ? "configured" : rec.status);
    out[key] = {
      provider: key,
      configured,
      status: derivedStatus,
      model: rec.model || defaultModel,
      lastSuccessAt: rec.lastSuccessAt,
      lastErrorAt: rec.lastErrorAt,
      lastErrorCode: rec.lastErrorCode,
      lastErrorMessage: rec.lastErrorMessage,
      cooldownUntil: rec.cooldownUntil && rec.cooldownUntil > now ? new Date(rec.cooldownUntil).toISOString() : null,
      cooldownRemainingMs: rec.cooldownUntil && rec.cooldownUntil > now ? rec.cooldownUntil - now : 0
    };
  }
  return out;
}

function isValidGeminiChatModelId(model) {
  if (typeof model !== "string") return false;
  const trimmed = model.trim();
  return /^gemini-[a-z0-9._-]+$/i.test(trimmed) && !/-tts$/i.test(trimmed);
}

function isValidGeminiTtsModelId(model) {
  if (typeof model !== "string") return false;
  const trimmed = model.trim();
  return /^gemini-[a-z0-9._-]+-tts(?:-preview)?$/i.test(trimmed);
}

function resolveCorsHeaders(request, env) {
  const allowedRaw = typeof env?.ALLOWED_ORIGINS === "string" ? env.ALLOWED_ORIGINS.trim() : "";
  const requestOrigin = request?.headers?.get("Origin") || "";
  let allowOrigin = "*";
  if (allowedRaw && allowedRaw !== "*") {
    const allowedList = allowedRaw.split(",").map((s) => s.trim()).filter(Boolean);
    if (requestOrigin && allowedList.includes(requestOrigin)) {
      allowOrigin = requestOrigin;
    } else if (allowedList.length > 0) {
      allowOrigin = allowedList[0];
    }
  }
  return {
    "Access-Control-Allow-Origin": allowOrigin,
    "Access-Control-Allow-Methods": "GET, POST, PATCH, DELETE, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization, X-Ultra-Client, X-Firebase-AppCheck, X-Firebase-Auth, X-GitHub-Token",
    "Cache-Control": "no-store",
    "Vary": "Origin",
    "Content-Type": "application/json; charset=utf-8"
  };
}

function normalizePathname(rawPath) {
  const collapsed = String(rawPath || "/").replace(/\/{2,}/g, "/");
  if (collapsed.length > 1 && collapsed.endsWith("/")) {
    return collapsed.slice(0, -1);
  }
  return collapsed || "/";
}

/**
 * Canonical 24-tool schema registry mirrored with Android ToolRegistry.kt.
 */
const TOOL_SCHEMAS = {
  open_app: {
    riskLevel: "LOW",
    required: ["appName"],
    optional: [],
    description: "Launch an installed Android application by name or package ID."
  },
  search_youtube: {
    riskLevel: "LOW",
    required: ["query"],
    optional: [],
    description: "Search YouTube videos or channels."
  },
  control_media_volume: {
    riskLevel: "LOW",
    required: [],
    anyOf: ["volumeAction", "mediaAction"],
    optional: ["volumeAction", "levelPercent", "mediaAction"],
    description: "Control media volume (up/down/mute/unmute/set) or playback (play/pause/play_pause/next/previous/stop)."
  },
  toggle_flashlight: {
    riskLevel: "LOW",
    required: [],
    optional: ["state"],
    enumValues: { state: ["on", "off", "toggle"] },
    description: "Turn device flashlight on, off, or toggle."
  },
  open_device_settings: {
    riskLevel: "LOW",
    required: ["target"],
    optional: [],
    description: "Open Android settings/panels: wifi, bluetooth, network, sound, brightness, notifications, battery, main."
  },
  make_phone_call: {
    riskLevel: "HIGH",
    required: ["target"],
    optional: ["directCall"],
    description: "Look up a contact or number and dial/call after confirmation."
  },
  navigate_system: {
    riskLevel: "LOW",
    required: ["action"],
    optional: [],
    enumValues: { action: ["home", "recents", "notifications", "back", "quick_settings", "lock_screen"] },
    description: "Global Android system navigation via Accessibility."
  },
  get_accessible_screen: {
    riskLevel: "MEDIUM",
    required: [],
    optional: [],
    description: "Inspect active Android screen UI controls via AccessibilityService."
  },
  read_screen_aloud: {
    riskLevel: "MEDIUM",
    required: [],
    optional: [],
    description: "Read visible text or email summary from the active screen aloud."
  },
  click_ui_element: {
    riskLevel: "MEDIUM",
    required: [],
    anyOf: ["targetText", "viewId"],
    optional: ["targetText", "viewId"],
    description: "Click a visible UI control by text label or view ID."
  },
  type_text: {
    riskLevel: "MEDIUM",
    required: ["text"],
    optional: ["targetField", "submit"],
    description: "Enter text into an editable non-password field and optionally submit."
  },
  scroll_screen: {
    riskLevel: "LOW",
    required: [],
    optional: ["direction"],
    enumValues: { direction: ["up", "down", "left", "right"] },
    description: "Scroll or swipe the active accessible window up, down, left, or right."
  },
  press_back: {
    riskLevel: "LOW",
    required: [],
    optional: [],
    description: "Perform global Android Back navigation."
  },
  get_notifications: {
    riskLevel: "MEDIUM",
    required: [],
    optional: ["limit"],
    description: "Read recent privacy-filtered notifications."
  },
  prepare_sms: {
    riskLevel: "HIGH",
    required: ["message"],
    optional: ["recipient", "directSend"],
    description: "Prepare a contextual SMS draft or request confirmation if authorized."
  },
  manage_email: {
    riskLevel: "HIGH",
    required: ["action"],
    optional: [],
    enumValues: { action: ["open_email", "read_email", "next_email", "go_back", "delete_email"] },
    description: "Open, read, advance, or delete (requires user confirmation) an active email screen."
  },
  open_browser: {
    riskLevel: "LOW",
    required: ["url"],
    optional: [],
    description: "Open a validated http/https URL in browser."
  },
  search_web: {
    riskLevel: "LOW",
    required: ["query"],
    optional: ["platform"],
    enumValues: { platform: ["google", "youtube", "youtube_music", "music"] },
    description: "Search Google, YouTube, or YouTube Music."
  },
  get_device_information: {
    riskLevel: "LOW",
    required: [],
    optional: ["action"],
    enumValues: { action: ["info", "lock_screen"] },
    description: "Get device telemetry or request authorized screen lock."
  },
  create_reminder: {
    riskLevel: "LOW",
    required: ["title", "delayMinutes"],
    optional: [],
    description: "Schedule a delayed WorkManager notification reminder."
  },
  manage_approved_automation: {
    riskLevel: "MEDIUM",
    required: [],
    optional: ["operation", "name", "description", "actionTool"],
    enumValues: { operation: ["add", "list"] },
    description: "Create or list user-approved automation workflows."
  },
  configure_assistant_voice: {
    riskLevel: "LOW",
    required: [],
    anyOf: ["voiceGender", "voiceSpeed", "voicePitch", "personalityMode", "assistantName"],
    optional: ["voiceGender", "voiceSpeed", "voicePitch", "personalityMode", "assistantName"],
    enumValues: {
      voiceGender: ["female", "male"],
      personalityMode: ["jarvis", "professional", "friendly", "technical", "research", "simple"]
    },
    description: "Change assistant TTS voice gender (female/male), speed, pitch, personality mode, or assistant name."
  },
  manage_memory: {
    riskLevel: "LOW",
    required: ["operation"],
    optional: ["category", "title", "content", "query"],
    enumValues: { operation: ["save", "search", "forget", "list"] },
    description: "Save, search, list, or forget user-permitted non-sensitive memories."
  },
  deep_research: {
    riskLevel: "LOW",
    required: ["query"],
    optional: ["mode"],
    enumValues: { mode: ["quick", "deep", "technical", "comparative", "repository", "continuous"] },
    description: "Conduct multi-source online research with real verified citations and structured findings."
  }
};

function reply(data, status = 200, request = null, env = null, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      ...resolveCorsHeaders(request, env),
      ...extraHeaders
    }
  });
}

function redactLogValue(val) {
  if (val === null || val === undefined) return val;
  if (typeof val === "string") {
    return val
      .replace(/Bearer\s+[A-Za-z0-9._~+/=-]+/gi, "Bearer [REDACTED]")
      .replace(/\bAIza[0-9A-Za-z_-]{12,}/g, "[REDACTED_KEY]")
      .replace(/\bsk-[A-Za-z0-9_-]{10,}/g, "[REDACTED_KEY]")
      .replace(/\b(?:ak|as)-[A-Za-z0-9_-]{10,}/g, "[REDACTED_KEY]")
      .replace(/\bghp_[0-9A-Za-z]{12,}/g, "[REDACTED_KEY]");
  }
  if (Array.isArray(val)) return val.map(redactLogValue);
  if (typeof val === "object") {
    const out = {};
    for (const [k, v] of Object.entries(val)) {
      if (/^(authorization|token|auth_token|ultra_auth_token|api_?key|secret|password)$/i.test(k)) {
        out[k] = "[REDACTED]";
      } else {
        out[k] = redactLogValue(v);
      }
    }
    return out;
  }
  return val;
}

function logStructured(level, event, details = {}) {
  const safeDetails = redactLogValue(details);
  const entry = JSON.stringify({
    ts: new Date().toISOString(),
    level,
    event,
    ...(safeDetails && typeof safeDetails === "object" ? safeDetails : {})
  });
  if (level === "error") console.error(entry);
  else if (level === "warn") console.warn(entry);
  else console.log(entry);
}

function validateToolCall(toolId, argsObj = {}) {
  const schema = TOOL_SCHEMAS[toolId];
  if (!schema) {
    return { valid: false, errors: [`Unknown toolId '${toolId}'`], riskLevel: "HIGH" };
  }
  const errors = [];
  const args = argsObj && typeof argsObj === "object" ? argsObj : {};

  for (const key of schema.required || []) {
    const val = args[key];
    if (val === undefined || val === null || String(val).trim() === "") {
      errors.push(`Missing required parameter '${key}'`);
    }
  }
  if (Array.isArray(schema.anyOf) && schema.anyOf.length > 0) {
    const hasOne = schema.anyOf.some((k) => args[k] !== undefined && String(args[k]).trim() !== "");
    if (!hasOne) {
      errors.push(`Provide at least one of: ${schema.anyOf.join(", ")}`);
    }
  }
  if (schema.enumValues) {
    for (const [k, allowed] of Object.entries(schema.enumValues)) {
      if (args[k] !== undefined && String(args[k]).trim() !== "") {
        if (!allowed.includes(String(args[k]).toLowerCase())) {
          errors.push(`Invalid value for '${k}': allowed=${allowed.join("|")}`);
        }
      }
    }
  }
  if (toolId === "open_browser" && args.url) {
    const u = String(args.url).trim().toLowerCase();
    if (!u.startsWith("https://") && !u.startsWith("http://")) {
      errors.push("URL must use http:// or https://");
    }
  }
  return { valid: errors.length === 0, errors, riskLevel: schema.riskLevel };
}

function normalizeAndFilterToolCalls(rawToolCalls) {
  if (!Array.isArray(rawToolCalls)) return [];
  const validCalls = [];
  for (const call of rawToolCalls.slice(0, 6)) {
    if (!call || typeof call.toolId !== "string") continue;
    let parsedArgs = {};
    try {
      parsedArgs = typeof call.argsJson === "string"
        ? JSON.parse(call.argsJson || "{}")
        : (call.args && typeof call.args === "object" ? call.args : {});
    } catch {
      parsedArgs = {};
    }
    const validation = validateToolCall(call.toolId.trim(), parsedArgs);
    if (validation.valid) {
      validCalls.push({
        toolId: call.toolId.trim(),
        rationale: String(call.rationale || "Planned by ULTRA gateway").slice(0, 240),
        argsJson: JSON.stringify(parsedArgs)
      });
    } else {
      logStructured("warn", "dropped_invalid_tool_call", {
        toolId: call.toolId,
        errors: validation.errors
      });
    }
  }
  return validCalls;
}

async function checkRateLimit(request, env) {
  if (!env.ULTRA_KV) return { allowed: true, remaining: null };
  const limit = Math.max(5, Number(env.RATE_LIMIT_PER_MIN || 45));
  const ip = request.headers.get("CF-Connecting-IP") || "anonymous";
  const minuteBucket = Math.floor(Date.now() / 60000);
  const key = `rl:${ip}:${minuteBucket}`;
  try {
    const currentRaw = await env.ULTRA_KV.get(key);
    const current = currentRaw ? parseInt(currentRaw, 10) || 0 : 0;
    if (current >= limit) {
      return { allowed: false, remaining: 0, limit };
    }
    await env.ULTRA_KV.put(key, String(current + 1), { expirationTtl: 120 });
    return { allowed: true, remaining: limit - current - 1, limit };
  } catch (err) {
    logStructured("warn", "kv_rate_limit_error", { message: err?.message || "kv error" });
    return { allowed: true, remaining: null };
  }
}

function timingSafeEqualString(a, b) {
  const enc = new TextEncoder();
  const bytesA = enc.encode(String(a || ""));
  const bytesB = enc.encode(String(b || ""));
  const len = Math.max(bytesA.length, bytesB.length);
  let diff = bytesA.length ^ bytesB.length;
  for (let i = 0; i < len; i++) {
    const ba = i < bytesA.length ? bytesA[i] : 0;
    const bb = i < bytesB.length ? bytesB[i] : 0;
    diff |= ba ^ bb;
  }
  return diff === 0;
}

function isLocalDevHostname(url) {
  const host = String(url?.hostname || "").toLowerCase();
  return host === "localhost" || host === "127.0.0.1" || host === "::1" || host.endsWith(".local");
}

function decodeBase64UrlToUint8Array(b64u) {
  const norm = String(b64u || "").replace(/-/g, "+").replace(/_/g, "/");
  const pad = norm.length % 4 === 0 ? norm : norm + "=".repeat(4 - (norm.length % 4));
  const bin = atob(pad);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return bytes;
}

async function verifyJwtWithJwks(token, jwksUrl, expectedIss, expectedAud, options = {}) {
  const { requireExactIss = true, requireSub = false } = options;
  const parts = String(token || "").split(".");
  if (parts.length !== 3) return { valid: false, reason: "malformed_jwt" };
  let header;
  let payload;
  try {
    header = JSON.parse(new TextDecoder().decode(decodeBase64UrlToUint8Array(parts[0])));
    payload = JSON.parse(new TextDecoder().decode(decodeBase64UrlToUint8Array(parts[1])));
  } catch {
    return { valid: false, reason: "invalid_jwt_encoding" };
  }
  const nowSec = Math.floor(Date.now() / 1000);
  if (typeof payload.exp !== "number" || payload.exp <= nowSec) {
    return { valid: false, reason: "jwt_expired" };
  }
  if (payload.nbf !== undefined && (typeof payload.nbf !== "number" || payload.nbf > nowSec + 60)) {
    return { valid: false, reason: "jwt_not_before" };
  }
  if (payload.iat !== undefined && (typeof payload.iat !== "number" || payload.iat > nowSec + 300)) {
    return { valid: false, reason: "jwt_issued_in_future" };
  }
  if (expectedAud && payload.aud !== expectedAud && !(Array.isArray(payload.aud) && payload.aud.includes(expectedAud))) {
    return { valid: false, reason: "jwt_audience_mismatch" };
  }
  if (expectedIss) {
    const iss = typeof payload.iss === "string" ? payload.iss : "";
    const issMatches = requireExactIss ? iss === expectedIss : iss.startsWith(expectedIss);
    if (!issMatches) {
      return { valid: false, reason: "jwt_issuer_mismatch" };
    }
  }
  const sub = typeof payload.sub === "string" ? payload.sub.trim() : "";
  if (requireSub && (!sub || sub.length > 128)) {
    return { valid: false, reason: "jwt_missing_sub" };
  }
  if (header.alg !== "RS256" || !header.kid) {
    return { valid: false, reason: "unsupported_jwt_alg" };
  }
  const jwksRes = await fetch(jwksUrl, { signal: AbortSignal.timeout(5000) });
  if (!jwksRes.ok) return { valid: false, reason: "jwks_fetch_failed" };
  const jwks = await jwksRes.json().catch(() => ({}));
  const keys = Array.isArray(jwks.keys) ? jwks.keys : Object.entries(jwks).map(([kid, pemOrJwk]) => ({ kid, pemOrJwk }));
  const matched = keys.find((k) => k?.kid === header.kid && k?.kty === "RSA");
  if (!matched) return { valid: false, reason: "jwk_not_found" };

  const cryptoKey = await crypto.subtle.importKey(
    "jwk",
    matched,
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["verify"]
  );
  const signedData = new TextEncoder().encode(`${parts[0]}.${parts[1]}`);
  const signature = decodeBase64UrlToUint8Array(parts[2]);
  const ok = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", cryptoKey, signature, signedData);
  return ok ? { valid: true, sub: sub || null } : { valid: false, reason: "jwt_signature_invalid" };
}

async function evaluateFirebaseHeaders(request, env) {
  const firebaseAuthHeader = (request.headers.get("X-Firebase-Auth") || "").trim();
  const appCheckHeader = (request.headers.get("X-Firebase-AppCheck") || "").trim();
  const projectId = typeof env?.FIREBASE_PROJECT_ID === "string" ? env.FIREBASE_PROJECT_ID.trim() : "";
  const requireFirebaseAuth = String(env?.REQUIRE_FIREBASE_AUTH || "false").trim().toLowerCase() === "true";
  const requireAppCheck = String(env?.REQUIRE_FIREBASE_APP_CHECK || "false").trim().toLowerCase() === "true";

  const status = {
    firebaseProjectConfigured: Boolean(projectId),
    firebaseAuthPresent: Boolean(firebaseAuthHeader),
    firebaseAppCheckPresent: Boolean(appCheckHeader),
    firebaseAuthVerified: false,
    firebaseAppCheckVerified: false,
    uid: null
  };
  let firebaseAuthError = "";
  let firebaseAuthStatus = 401;

  if ((requireFirebaseAuth || firebaseAuthHeader) && projectId) {
    if (!firebaseAuthHeader) {
      firebaseAuthError = "Missing X-Firebase-Auth ID token.";
      if (requireFirebaseAuth) return { ok: false, status: 401, error: firebaseAuthError, meta: status };
    } else {
      try {
        const res = await verifyJwtWithJwks(
          firebaseAuthHeader,
          "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com",
          `https://securetoken.google.com/${projectId}`,
          projectId,
          { requireExactIss: true, requireSub: true }
        );
        status.firebaseAuthVerified = res.valid;
        if (res.valid) {
          status.uid = res.sub;
        } else {
          firebaseAuthError = `Invalid Firebase Auth token (${res.reason}).`;
          if (requireFirebaseAuth) {
            return { ok: false, status: 401, error: firebaseAuthError, meta: status };
          }
        }
      } catch {
        firebaseAuthError = "Unable to verify Firebase Auth token.";
        firebaseAuthStatus = 503;
        if (requireFirebaseAuth) {
          return { ok: false, status: 503, error: firebaseAuthError, meta: status };
        }
      }
    }
  } else if (requireFirebaseAuth) {
    firebaseAuthError = "REQUIRE_FIREBASE_AUTH enabled without FIREBASE_PROJECT_ID.";
    firebaseAuthStatus = 503;
    return { ok: false, status: 503, error: firebaseAuthError, meta: status };
  }

  if (requireAppCheck) {
    if (!appCheckHeader || !projectId) {
      return { ok: false, status: 401, error: "Missing Firebase App Check token.", meta: status };
    }
    try {
      const res = await verifyJwtWithJwks(
        appCheckHeader,
        "https://firebaseappcheck.googleapis.com/v1/jwks",
        "https://firebaseappcheck.googleapis.com/",
        null,
        { requireExactIss: false, requireSub: false }
      );
      status.firebaseAppCheckVerified = res.valid;
      if (!res.valid) {
        return { ok: false, status: 401, error: `Invalid Firebase App Check token (${res.reason}).`, meta: status };
      }
    } catch {
      return { ok: false, status: 503, error: "Unable to verify Firebase App Check token.", meta: status };
    }
  }

  return { ok: true, meta: status, firebaseAuthError, firebaseAuthStatus };
}

function authorizeRequest(request, env, url) {
  const forbiddenQueryKeys = ["token", "auth", "auth_token", "api_key", "key", "access_token", "bearer"];
  for (const param of forbiddenQueryKeys) {
    if (url.searchParams.has(param)) {
      return {
        authorized: false,
        status: 400,
        error: "Authentication tokens must be sent via Authorization Bearer header, not URL query parameters."
      };
    }
  }

  const configuredToken = typeof env?.ULTRA_AUTH_TOKEN === "string" ? env.ULTRA_AUTH_TOKEN.trim() : "";
  const devAllowFlag = String(env?.DEV_ALLOW_UNAUTHENTICATED || "false").trim().toLowerCase() === "true";
  const allowLocalDevBypass = devAllowFlag && isLocalDevHostname(url);

  if (!configuredToken) {
    if (allowLocalDevBypass) {
      return { authorized: true, mode: "dev_unauthenticated" };
    }
    logStructured("error", "missing_ultra_auth_token", { host: url.hostname });
    return {
      authorized: false,
      status: 503,
      error: "Worker authentication is not configured (missing ULTRA_AUTH_TOKEN secret)."
    };
  }

  const authHeader = request.headers.get("Authorization") || "";
  const match = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
  const providedToken = match ? match[1].trim() : "";
  if (!providedToken) {
    return {
      authorized: false,
      status: 401,
      error: "Missing Bearer token in Authorization header."
    };
  }
  if (!timingSafeEqualString(providedToken, configuredToken)) {
    logStructured("warn", "invalid_bearer_token", { path: url.pathname });
    return {
      authorized: false,
      status: 401,
      error: "Invalid Bearer authentication token."
    };
  }
  return { authorized: true, mode: "bearer" };
}

function buildSystemPrompt(language, toolsJson, screenContext, extraContext = {}) {
  const screenNote = screenContext ? `\nLive Android Screen UI:\n${String(screenContext).slice(0, 1800)}` : "";
  const toolsNote = toolsJson && toolsJson !== "[]" ? `\nAvailable Android Tools:\n${String(toolsJson).slice(0, 4200)}` : "";
  const personalityNote = extraContext.personality
    ? `\nPersonality & Tone Directive:\n${String(extraContext.personality).slice(0, 600)}`
    : "";
  const memoryNote = extraContext.memoryContext
    ? `\nRelevant User Memory:\n${String(extraContext.memoryContext).slice(0, 1200)}`
    : "";
  const awarenessNote = extraContext.awarenessContext
    ? `\nLive Device & Context Awareness:\n${String(extraContext.awarenessContext).slice(0, 500)}`
    : "";
  return (
    "You are ULTRA AI — a hybrid JARVIS Android Device Agent + ChatGPT conversational companion. " +
    `Configured Voice/Chat Mode: ${language || "Auto"}. Fluently understand Bengali (বাংলা), Hindi (हिन्दी), Banglish, Hinglish, and English code-switching. ` +
    "CRITICAL MIXED-LANGUAGE RULE: Unless the user explicitly asks to translate into another language, reply in the EXACT language or mixed code-switching style the user used in their latest message (just like ChatGPT). " +
    "Reason carefully internally, but never reveal private chain-of-thought. " +
    "Provide only a concise user-facing summary of the answer and the next action when needed. " +
    "Respond naturally and warmly like a human conversation, without unnecessary Markdown symbols so voice playback sounds natural. " +
    "Never claim you completed a device action, voice change, memory update, or research report unless you include a valid toolCall from the registered tools. " +
    "Set 'nextActionNeeded': true ONLY when the app must first open or transition so ULTRA can inspect the live screen next. " +
    "Return valid JSON only with shape: " +
    '{"thoughtSummary":"...","reply":"...","nextActionNeeded":false,"toolCalls":[{"toolId":"...","rationale":"...","argsJson":"{...}"}]}' +
    personalityNote +
    memoryNote +
    awarenessNote +
    screenNote +
    toolsNote
  );
}

class ProviderError extends Error {
  constructor(provider, message, httpStatus = 502, errorType = "server", retryable = true, normalizedError = "NETWORK_ERROR") {
    super(message);
    this.name = "ProviderError";
    this.provider = provider;
    this.httpStatus = httpStatus;
    this.errorType = errorType;
    this.retryable = retryable;
    this.normalizedError = normalizedError;
  }
}

function classifyUpstreamFailure(provider, status, message, err = null) {
  const rawMsg = String(message || err?.message || `${provider} upstream error`).trim();
  const lower = rawMsg.toLowerCase();
  if (err?.name === "TimeoutError" || err?.name === "AbortError" || status === 504 || lower.includes("timeout") || lower.includes("timed out")) {
    return new ProviderError(provider, `${provider} request timed out`, 504, "timeout", true, "TIMEOUT");
  }
  if (status === 401 || status === 403 || lower.includes("api key") || lower.includes("unauthorized") || lower.includes("invalid_api_key") || lower.includes("authentication")) {
    return new ProviderError(provider, rawMsg, status === 403 ? 403 : 401, "auth", false, "AUTHENTICATION_FAILED");
  }
  if (lower.includes("insufficient_quota") || lower.includes("quota") || lower.includes("billing") || lower.includes("credit balance") || lower.includes("resource_exhausted")) {
    return new ProviderError(provider, rawMsg, 429, "quota", false, "QUOTA_EXHAUSTED");
  }
  if (status === 429 || lower.includes("rate limit") || lower.includes("too many requests")) {
    return new ProviderError(provider, rawMsg, 429, "quota", true, "RATE_LIMITED");
  }
  if (status === 404 || (lower.includes("model") && (lower.includes("not found") || lower.includes("deprecated") || lower.includes("does not exist")))) {
    return new ProviderError(provider, rawMsg, 422, "model", false, "MODEL_UNAVAILABLE");
  }
  if (lower.includes("empty output") || lower.includes("empty response") || lower.includes("invalid json")) {
    return new ProviderError(provider, rawMsg, 502, "server", true, "INVALID_RESPONSE");
  }
  return new ProviderError(provider, rawMsg, status >= 400 ? status : 502, "server", true, "NETWORK_ERROR");
}

function deduplicateTrailingUserMessage(history, latestMessage) {
  if (!Array.isArray(history) || history.length === 0) return [];
  const trimmedMsg = String(latestMessage || "").trim();
  const copy = [...history];
  while (copy.length > 0) {
    const last = copy[copy.length - 1];
    if (last?.role === "user" && String(last.content || "").trim() === trimmedMsg) {
      copy.pop();
    } else {
      break;
    }
  }
  return copy;
}

function containsSensitiveMemoryData(rawText) {
  const text = String(rawText || "");
  if (!text.trim()) return false;
  const patterns = [
    /\b(?:otp|pin|passcode|verification code|cvv|secret key|private key)\b.{0,24}\b\d{4,8}\b/i,
    /\bsk-[A-Za-z0-9_-]{12,}/,
    /\bAIza[0-9A-Za-z_-]{20,}/,
    /\bghp_[0-9A-Za-z]{20,}/,
    /\bBearer\s+[A-Za-z0-9._-]{16,}/i,
    /\b(?:password|passwd)\s*[:=]\s*\S{4,}/i
  ];
  return patterns.some((re) => re.test(text));
}

function base64ToUint8Array(base64Str) {
  const binaryStr = atob(base64Str);
  const bytes = new Uint8Array(binaryStr.length);
  for (let i = 0; i < binaryStr.length; i++) {
    bytes[i] = binaryStr.charCodeAt(i);
  }
  return bytes;
}

function uint8ArrayToBase64(bytes) {
  let bin = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(bin);
}

function stripWavHeaderAndInspect(base64Str, reportedMime = "") {
  const cleanB64 = String(base64Str || "").replace(/^data:[^;]+;base64,/i, "").trim();
  const mimeMatch = /rate=(\d+)/i.exec(String(reportedMime || ""));
  let sampleRate = mimeMatch ? Number(mimeMatch[1]) || 24000 : 24000;
  let bytes;
  try {
    bytes = base64ToUint8Array(cleanB64);
  } catch {
    return null;
  }
  let pcmBytes = bytes;
  // Unwrap RIFF/WAVE container if Gemini returns audio/wav instead of raw PCM
  if (
    bytes.length > 44 &&
    bytes[0] === 0x52 && bytes[1] === 0x49 && bytes[2] === 0x46 && bytes[3] === 0x46 &&
    bytes[8] === 0x57 && bytes[9] === 0x41 && bytes[10] === 0x56 && bytes[11] === 0x45
  ) {
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
    const wavSampleRate = view.getUint32(24, true);
    if (wavSampleRate >= 8000 && wavSampleRate <= 48000) {
      sampleRate = wavSampleRate;
    }
    let offset = 12;
    while (offset + 8 <= bytes.length) {
      const chunkId = String.fromCharCode(bytes[offset], bytes[offset + 1], bytes[offset + 2], bytes[offset + 3]);
      const chunkSize = view.getUint32(offset + 4, true);
      if (chunkId === "data") {
        const start = offset + 8;
        const end = Math.min(bytes.length, start + chunkSize);
        pcmBytes = bytes.subarray(start, end);
        break;
      }
      offset += 8 + chunkSize + (chunkSize % 2);
    }
  }
  // Ensure 16-bit sample alignment
  if (pcmBytes.length % 2 !== 0 && pcmBytes.length > 1) {
    pcmBytes = pcmBytes.subarray(0, pcmBytes.length - 1);
  }
  if (pcmBytes.length < 4) return null;
  return {
    audioBase64: pcmBytes === bytes ? cleanB64 : uint8ArrayToBase64(pcmBytes),
    sampleRate,
    mimeType: "audio/pcm",
    encoding: "pcm_s16le",
    channels: 1
  };
}

async function runWorkersAI(env, messages, options = {}) {
  if (!env?.AI) {
    throw new ProviderError(
      "cloudflare-ai",
      "Workers AI binding AI is not configured.",
      503,
      "configuration",
      false,
      "PROVIDER_DISABLED"
    );
  }
  const model = options.model || env.CF_AI_MODEL || DEFAULT_CF_AI_MODEL;
  const maxTokens = options.maxTokens ?? 750;
  const temperature = options.temperature ?? 0.45;
  try {
    const res = await env.AI.run(model, {
      messages,
      max_tokens: maxTokens,
      temperature
    });
    const text = typeof res?.response === "string"
      ? res.response
      : (typeof res === "string" ? res : JSON.stringify(res || {}));
    if (!text.trim() || text.trim() === "{}") {
      throw new ProviderError(
        "cloudflare-ai",
        "Workers AI returned an empty response",
        502,
        "server",
        true,
        "INVALID_RESPONSE"
      );
    }
    return { model, rawText: text.trim() };
  } catch (err) {
    if (err instanceof ProviderError) throw err;
    throw classifyUpstreamFailure("cloudflare-ai", 502, err?.message, err);
  }
}

async function callWorkersAI(env, message, history, language, toolsJson, screenContext, extraContext = {}) {
  const dedupedHistory = deduplicateTrailingUserMessage(history, message);
  const messages = [
    { role: "system", content: buildSystemPrompt(language, toolsJson, screenContext, extraContext) },
    ...dedupedHistory.map((h) => ({
      role: h.role === "model" ? "assistant" : h.role,
      content: h.content
    })),
    { role: "user", content: message }
  ];
  const { model, rawText } = await runWorkersAI(env, messages, { maxTokens: 750, temperature: 0.45 });
  return { provider: `cloudflare-ai:${model}`, model, rawText };
}

async function resolveModalServedModel(env, cfg) {
  if (!cfg.configured || !cfg.modelsUrl) return cfg.model;
  if (typeof env?.MODAL_MODEL === "string" && env.MODAL_MODEL.trim()) {
    return env.MODAL_MODEL.trim();
  }
  try {
    const headers = buildModalAuthHeaders(cfg);
    const res = await fetch(cfg.modelsUrl, {
      method: "GET",
      signal: AbortSignal.timeout(4000),
      headers
    });
    if (res.ok) {
      const data = await res.json().catch(() => ({}));
      const firstId = Array.isArray(data?.data) ? String(data.data[0]?.id || "").trim() : "";
      if (firstId) return firstId;
    }
  } catch {
    // Fall back silently to configured/default model ID
  }
  return cfg.model;
}

async function callModalOpenAICompatible(env, message, history, language, toolsJson, screenContext, requestedModel = "", extraContext = {}) {
  const cfg = resolveModalConfig(env);
  if (!cfg.configured) {
    throw new ProviderError(
      "modal",
      "Modal/DeepSeek endpoint is not configured.",
      503,
      "configuration",
      false,
      "PROVIDER_DISABLED"
    );
  }
  const model = (typeof requestedModel === "string" && requestedModel.trim())
    ? requestedModel.trim()
    : await resolveModalServedModel(env, cfg);
  const dedupedHistory = deduplicateTrailingUserMessage(history, message);
  const messages = [
    { role: "system", content: buildSystemPrompt(language, toolsJson, screenContext, extraContext) },
    ...dedupedHistory.map((h) => ({
      role: h.role === "model" ? "assistant" : h.role,
      content: h.content
    })),
    { role: "user", content: message }
  ];
  const headers = buildModalAuthHeaders(cfg, { "Content-Type": "application/json" });
  let response;
  try {
    response = await fetch(cfg.chatUrl, {
      method: "POST",
      signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS),
      headers,
      body: JSON.stringify({
        model,
        messages,
        max_tokens: 750,
        temperature: 0.45
      })
    });
  } catch (err) {
    throw classifyUpstreamFailure(cfg.mode, 504, err?.message, err);
  }
  const raw = await response.text();
  let parsed = {};
  try {
    parsed = JSON.parse(raw);
  } catch {
    parsed = {};
  }
  if (!response.ok) {
    throw classifyUpstreamFailure(cfg.mode, response.status, parsed?.error?.message || `${cfg.mode} HTTP ${response.status}`);
  }
  const choiceText = parsed?.choices?.[0]?.message?.content
    || parsed?.choices?.[0]?.text
    || parsed?.output_text
    || "";
  const cleanText = String(choiceText).trim();
  if (!cleanText) {
    throw new ProviderError(cfg.mode, `${cfg.mode} returned an empty output`, 502, "server", true, "INVALID_RESPONSE");
  }
  return { provider: `${cfg.mode}:${model}`, model, rawText: cleanText };
}

async function callOpenAI(env, message, history, language, toolsJson, screenContext, extraContext = {}) {
  const model = env.OPENAI_MODEL || "gpt-4o-mini";
  const dedupedHistory = deduplicateTrailingUserMessage(history, message);
  let response;
  try {
    response = await fetch("https://api.openai.com/v1/responses", {
      method: "POST",
      signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS),
      headers: {
        Authorization: `Bearer ${env.OPENAI_API_KEY}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify({
        model,
        instructions: buildSystemPrompt(language, toolsJson, screenContext, extraContext),
        input: [...dedupedHistory, { role: "user", content: message }],
        max_output_tokens: 700,
        store: false
      })
    });
  } catch (err) {
    throw classifyUpstreamFailure("openai", 504, err?.message, err);
  }
  const raw = await response.text();
  let parsed = {};
  try {
    parsed = JSON.parse(raw);
  } catch {
    parsed = {};
  }
  if (!response.ok) {
    throw classifyUpstreamFailure("openai", response.status, parsed?.error?.message || `OpenAI HTTP ${response.status}`);
  }
  let text = parsed.output_text || "";
  if (!text && Array.isArray(parsed.output)) {
    for (const item of parsed.output) {
      for (const part of item.content || []) {
        if (part.type === "output_text") text += part.text || "";
      }
    }
  }
  if (!text.trim()) {
    throw new ProviderError("openai", "OpenAI returned an empty output", 502, "server", true);
  }
  return { provider: `openai:${model}`, rawText: text.trim() };
}

async function callGeminiRest(env, message, history, language, toolsJson, screenContext, requestedModel = "", extraContext = {}) {
  const candidateModel = typeof requestedModel === "string" ? requestedModel.trim() : "";
  const envDefaultChat = isValidGeminiChatModelId(env.GEMINI_MODEL)
    ? env.GEMINI_MODEL.trim()
    : DEFAULT_GEMINI_MODEL;
  const primaryModel = isValidGeminiChatModelId(candidateModel)
    ? candidateModel
    : envDefaultChat;
  const fallbackModel = isValidGeminiChatModelId(env.GEMINI_FALLBACK_MODEL)
    ? env.GEMINI_FALLBACK_MODEL.trim()
    : FALLBACK_GEMINI_CHAT_MODEL;
  const candidateModels = primaryModel === fallbackModel
    ? [primaryModel]
    : [primaryModel, fallbackModel];

  const dedupedHistory = deduplicateTrailingUserMessage(history, message);
  const contents = [
    ...dedupedHistory.map((h) => ({
      role: h.role === "assistant" ? "model" : "user",
      parts: [{ text: h.content }]
    })),
    { role: "user", parts: [{ text: message }] }
  ];

  let lastErr = null;
  for (let i = 0; i < candidateModels.length; i++) {
    const model = candidateModels[i];
    const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(env.GEMINI_API_KEY)}`;
    let response;
    try {
      response = await fetch(url, {
        method: "POST",
        signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS),
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          systemInstruction: { parts: [{ text: buildSystemPrompt(language, toolsJson, screenContext, extraContext) }] },
          contents,
          generationConfig: {
            responseMimeType: "application/json",
            maxOutputTokens: 750
          }
        })
      });
    } catch (err) {
      throw classifyUpstreamFailure("gemini", 504, err?.message, err);
    }
    const data = await response.json().catch(() => ({}));
    if (response.ok) {
      const text = data?.candidates?.[0]?.content?.parts?.[0]?.text || "";
      if (!text.trim()) {
        throw new ProviderError("gemini", "Gemini returned an empty output", 502, "server", true);
      }
      return { provider: `gemini:${model}`, rawText: text.trim() };
    }
    lastErr = classifyUpstreamFailure("gemini", response.status, data?.error?.message || `Gemini HTTP ${response.status}`);
    const canRetryModelNotFound = response.status === 404 && i < candidateModels.length - 1;
    if (!canRetryModelNotFound) {
      throw lastErr;
    }
  }
  throw lastErr || new ProviderError("gemini", "Gemini model unavailable", 422, "model", true);
}

function extractJsonObjectText(rawText) {
  const stripped = String(rawText || "")
    .replace(/^```json\s*/i, "")
    .replace(/^```\s*/i, "")
    .replace(/```$/i, "")
    .trim();
  const firstBrace = stripped.indexOf("{");
  const lastBrace = stripped.lastIndexOf("}");
  if (firstBrace >= 0 && lastBrace > firstBrace) {
    return stripped.slice(firstBrace, lastBrace + 1);
  }
  return stripped;
}

function parseModelOutput(rawText) {
  if (!rawText) {
    return { thoughtSummary: "Empty output", reply: "Please try again.", nextActionNeeded: false, toolCalls: [] };
  }
  const candidate = extractJsonObjectText(rawText);
  try {
    const obj = JSON.parse(candidate);
    if (obj && typeof obj === "object" && !Array.isArray(obj)) {
      return {
        thoughtSummary: String(obj.thoughtSummary || "Gateway reasoning complete").slice(0, 400),
        reply: String(obj.reply || obj.response || obj.message || "Ready.").trim(),
        nextActionNeeded: Boolean(obj.nextActionNeeded),
        toolCalls: normalizeAndFilterToolCalls(obj.toolCalls)
      };
    }
  } catch {
    // Fallback to plain conversational reply below
  }
  return {
    thoughtSummary: "Direct conversational response",
    reply: String(rawText).slice(0, 1800),
    nextActionNeeded: false,
    toolCalls: []
  };
}

const initializedUltraD1 = new WeakSet();

async function ensureUltraTables(db) {
  if (!db || initializedUltraD1.has(db)) return;
  const statements = [
    "CREATE TABLE IF NOT EXISTS tasks (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, title TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'PENDING', tool_id TEXT DEFAULT '', payload_json TEXT DEFAULT '{}', created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)",
    "CREATE INDEX IF NOT EXISTS idx_tasks_user_updated ON tasks(user_id, updated_at DESC)",
    "CREATE TABLE IF NOT EXISTS audit_logs (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, tool_id TEXT NOT NULL, risk_level TEXT NOT NULL DEFAULT 'LOW', status TEXT NOT NULL DEFAULT 'OK', summary TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL)",
    "CREATE INDEX IF NOT EXISTS idx_audit_user_created ON audit_logs(user_id, created_at DESC)",
    "CREATE TABLE IF NOT EXISTS memory_snapshots (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, category TEXT NOT NULL, title TEXT NOT NULL, content_redacted TEXT NOT NULL, expires_at INTEGER, updated_at INTEGER NOT NULL)",
    "CREATE INDEX IF NOT EXISTS idx_memory_user_updated ON memory_snapshots(user_id, updated_at DESC)",
    "CREATE TABLE IF NOT EXISTS research_logs (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, mode TEXT NOT NULL, query_topic TEXT NOT NULL, source_count INTEGER NOT NULL DEFAULT 0, provider TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL)",
    "CREATE INDEX IF NOT EXISTS idx_research_user_created ON research_logs(user_id, created_at DESC)",
    "CREATE TABLE IF NOT EXISTS automation_rules (id TEXT PRIMARY KEY, user_id TEXT NOT NULL, name TEXT NOT NULL, description TEXT NOT NULL DEFAULT '', trigger_type TEXT NOT NULL DEFAULT 'MANUAL_WORKFLOW', action_tool TEXT NOT NULL DEFAULT 'open_app', action_args_json TEXT NOT NULL DEFAULT '{}', enabled INTEGER NOT NULL DEFAULT 1, updated_at INTEGER NOT NULL)",
    "CREATE INDEX IF NOT EXISTS idx_automation_user_updated ON automation_rules(user_id, updated_at DESC)"
  ];
  for (const stmt of statements) {
    try {
      await db.prepare(stmt).run();
    } catch (err) {
      logStructured("warn", "d1_ensure_table_warning", { message: err?.message || "ddl warning" });
    }
  }
  initializedUltraD1.add(db);
}

async function recordAuditSafe(env, entry) {
  if (!env.DB) return;
  try {
    await ensureUltraTables(env.DB);
    await env.DB.prepare(
      "INSERT INTO audit_logs (id, user_id, tool_id, risk_level, status, summary, created_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)"
    )
      .bind(
        crypto.randomUUID(),
        String(entry.userId || "device"),
        String(entry.toolId || "voice_gateway"),
        String(entry.riskLevel || "LOW"),
        String(entry.status || "OK"),
        String(entry.summary || "").slice(0, 500),
        Date.now()
      )
      .run();
  } catch (err) {
    logStructured("warn", "d1_audit_write_failed", { message: err?.message || "d1 error" });
  }
}

const ALLOWED_RESEARCH_HOSTS = new Set([
  "en.wikipedia.org",
  "api.duckduckgo.com",
  "api.github.com"
]);

function isAllowedResearchUrl(rawUrl) {
  try {
    const parsed = new URL(rawUrl);
    return parsed.protocol === "https:" && ALLOWED_RESEARCH_HOSTS.has(parsed.hostname);
  } catch {
    return false;
  }
}

async function fetchSafeJson(url, extraHeaders = {}) {
  if (!isAllowedResearchUrl(url)) return null;
  try {
    const res = await fetch(url, {
      method: "GET",
      signal: AbortSignal.timeout(9000),
      headers: {
        "User-Agent": "ULTRA-AI-Research-Agent/3.0",
        Accept: "application/json",
        ...extraHeaders
      }
    });
    if (!res.ok) return null;
    return await res.json();
  } catch {
    return null;
  }
}

async function gatherVerifiedResearchSources(query, mode) {
  const citations = [];
  const encoded = encodeURIComponent(query);
  const wikiSearchUrl = `https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${encoded}&srlimit=3&format=json&utf8=1`;
  const ddgUrl = `https://api.duckduckgo.com/?q=${encoded}&format=json&no_html=1&skip_disambig=1`;

  const tasks = [
    fetchSafeJson(wikiSearchUrl),
    fetchSafeJson(ddgUrl)
  ];
  if (mode === "REPOSITORY" || mode === "TECHNICAL") {
    const ghUrl = `https://api.github.com/search/repositories?q=${encoded}&sort=stars&per_page=3`;
    tasks.push(fetchSafeJson(ghUrl));
  }

  const [wikiData, ddgData, ghData] = await Promise.all(tasks);

  const wikiHits = wikiData?.query?.search || [];
  for (const hit of wikiHits.slice(0, 3)) {
    const title = String(hit?.title || "").trim();
    const snippet = String(hit?.snippet || "").replace(/<[^>]+>/g, " ").replace(/\s+/g, " ").trim();
    if (title) {
      citations.push({
        title: `${title} — Wikipedia`,
        url: `https://en.wikipedia.org/wiki/${encodeURIComponent(title.replace(/\s+/g, "_"))}`,
        snippet: snippet.slice(0, 300),
        sourceType: "wikipedia"
      });
    }
  }

  if (ddgData?.AbstractText && ddgData?.AbstractURL && String(ddgData.AbstractURL).startsWith("https://")) {
    citations.push({
      title: String(ddgData.Heading || query).trim(),
      url: String(ddgData.AbstractURL).trim(),
      snippet: String(ddgData.AbstractText).trim().slice(0, 320),
      sourceType: "duckduckgo"
    });
  } else if (Array.isArray(ddgData?.RelatedTopics)) {
    for (const topic of ddgData.RelatedTopics.slice(0, 2)) {
      if (topic?.FirstURL && topic?.Text && String(topic.FirstURL).startsWith("https://")) {
        citations.push({
          title: String(topic.Text).split(" - ")[0].slice(0, 80),
          url: String(topic.FirstURL).trim(),
          snippet: String(topic.Text).trim().slice(0, 260),
          sourceType: "duckduckgo"
        });
      }
    }
  }

  if (Array.isArray(ghData?.items)) {
    for (const repo of ghData.items.slice(0, 3)) {
      if (repo?.html_url && String(repo.html_url).startsWith("https://")) {
        citations.push({
          title: `${repo.full_name} (★ ${repo.stargazers_count || 0})`,
          url: String(repo.html_url),
          snippet: String(repo.description || repo.language || "GitHub repository").slice(0, 260),
          sourceType: "github"
        });
      }
    }
  }

  // Deduplicate normalized URLs cleanly across sources while preserving source order
  const seenUrls = new Set();
  const deduped = [];
  for (const item of citations) {
    const normUrl = String(item.url || "").trim().replace(/\/+$/, "").toLowerCase();
    if (!normUrl || seenUrls.has(normUrl)) continue;
    seenUrls.add(normUrl);
    deduped.push(item);
  }
  return deduped;
}

function computeResearchVerification(citations) {
  const safeCitations = Array.isArray(citations) ? citations : [];
  const sourceTypes = Array.from(new Set(safeCitations.map((c) => String(c.sourceType || "web").toLowerCase())));
  const domains = Array.from(new Set(safeCitations.map((c) => {
    try {
      return new URL(c.url).hostname.toLowerCase();
    } catch {
      return "";
    }
  }).filter(Boolean)));
  const count = safeCitations.length;
  const multiSourceCorroborated = sourceTypes.length >= 2 && count >= 2;
  const confidenceScore = count === 0
    ? 15
    : Math.min(95, 35 + Math.min(4, count) * 10 + (sourceTypes.length - 1) * 15);
  const confidenceLevel = confidenceScore >= 75 ? "high" : (confidenceScore >= 50 ? "medium" : "low");
  return {
    citationCount: count,
    distinctDomains: domains.length,
    sourceTypes,
    multiSourceCorroborated,
    confidenceScore,
    confidenceLevel
  };
}

async function synthesizeResearchReport(env, query, mode, language, citations) {
  const sourceContext = citations.length > 0
    ? citations.map((c, idx) => `[${idx + 1}] ${c.title} (${c.url})\nSnippet: ${c.snippet}`).join("\n\n")
    : "No live web source snippets returned from external endpoints for this exact query.";

  const systemPrompt =
    "You are ULTRA AI's Deep Research Engine. Synthesize clear, accurate, multi-step research reports. " +
    `Respond in the language or mixed style matching the user's query (preference: ${language || "Auto"}). ` +
    "CRITICAL HONESTY: Never invent or fabricate URLs, statistics, or citations. Only reference the verified source snippets provided below, and clearly explain any gaps in 'limitations'. " +
    "Return valid JSON ONLY with keys: executiveSummary, detailedFindings, contradictions, limitations, recommendations.";

  const userPrompt = `Research Mode: ${mode}\nTopic: ${query}\n\nVerified Retrieved Sources:\n${sourceContext}`;

  if (env.GEMINI_API_KEY) {
    try {
      const model = env.GEMINI_MODEL || "gemini-3.8-flash";
      const gUrl = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(env.GEMINI_API_KEY)}`;
      const res = await fetch(gUrl, {
        method: "POST",
        signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS),
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          systemInstruction: { parts: [{ text: systemPrompt }] },
          contents: [{ role: "user", parts: [{ text: userPrompt }] }],
          generationConfig: { responseMimeType: "application/json", maxOutputTokens: 900 }
        })
      });
      const data = await res.json().catch(() => ({}));
      if (res.ok) {
        const rawText = data?.candidates?.[0]?.content?.parts?.[0]?.text || "{}";
        const parsed = JSON.parse(extractJsonObjectText(rawText));
        return { provider: `gemini:${model}`, ...parsed };
      }
    } catch (err) {
      logStructured("warn", "gemini_research_failed", { message: err?.message || "unknown" });
    }
  }

  if (env.OPENAI_API_KEY) {
    try {
      const model = env.OPENAI_MODEL || "gpt-4o-mini";
      const res = await fetch("https://api.openai.com/v1/responses", {
        method: "POST",
        signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS),
        headers: {
          Authorization: `Bearer ${env.OPENAI_API_KEY}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          model,
          instructions: systemPrompt,
          input: [{ role: "user", content: userPrompt }],
          max_output_tokens: 900,
          store: false
        })
      });
      const data = await res.json().catch(() => ({}));
      if (res.ok) {
        let rawText = data?.output_text || "";
        if (!rawText && Array.isArray(data?.output)) {
          for (const item of data.output) {
            for (const part of item.content || []) {
              if (part.type === "output_text") rawText += part.text || "";
            }
          }
        }
        const parsed = JSON.parse(extractJsonObjectText(rawText || "{}"));
        return { provider: `openai:${model}`, ...parsed };
      }
      logStructured("warn", "openai_research_http_error", {
        status: res.status,
        message: String(data?.error?.message || `OpenAI HTTP ${res.status}`).slice(0, 180)
      });
    } catch (err) {
      logStructured("warn", "openai_research_failed", { message: err?.message || "unknown" });
    }
  }

  const modalCfg = resolveModalConfig(env);
  if (modalCfg.configured) {
    try {
      const modalRes = await callModalOpenAICompatible(
        env,
        userPrompt,
        [],
        language,
        "[]",
        "",
        modalCfg.model,
        { personality: systemPrompt }
      );
      const parsed = JSON.parse(extractJsonObjectText(modalRes.rawText || "{}"));
      return { provider: modalRes.provider, ...parsed };
    } catch (err) {
      logStructured("warn", "modal_research_failed", { message: err?.message || "unknown" });
    }
  }

  if (env.AI) {
    try {
      const { model, rawText } = await runWorkersAI(
        env,
        [
          { role: "system", content: systemPrompt },
          { role: "user", content: userPrompt }
        ],
        { maxTokens: 850, temperature: 0.35 }
      );
      let parsed = {};
      try {
        parsed = JSON.parse(extractJsonObjectText(rawText));
      } catch {
        parsed = { executiveSummary: rawText.slice(0, 600), detailedFindings: rawText };
      }
      return { provider: `cloudflare-ai:${model}`, ...parsed };
    } catch (err) {
      logStructured("warn", "workersai_research_failed", { message: err?.message || "unknown" });
    }
  }

  return {
    provider: "verified-sources-only",
    executiveSummary: citations.length > 0
      ? `Retrieved ${citations.length} verified reference(s) for "${query}".`
      : `No external synthesis AI key is configured on the Worker for "${query}".`,
    detailedFindings: citations.map((c) => `• ${c.title}: ${c.snippet}`).join("\n"),
    contradictions: "",
    limitations: "Configure GEMINI_API_KEY, OPENAI_API_KEY, MODAL_API_URL, or [ai] binding on the Worker for full narrative synthesis.",
    recommendations: "Review the cited primary sources below."
  };
}

async function runLiveConnectivityProbe(env) {
  const probeTimeoutMs = 8000;
  const geminiModel = isValidGeminiChatModelId(env?.GEMINI_MODEL)
    ? env.GEMINI_MODEL.trim()
    : DEFAULT_GEMINI_MODEL;
  const openaiModel = env?.OPENAI_MODEL || "gpt-4o-mini";
  const workersModel = env?.CF_AI_MODEL || "@cf/meta/llama-3.1-8b-instruct";

  const probeD1 = async () => {
    const started = Date.now();
    if (!env?.DB) {
      return { configured: false, ok: false, latencyMs: 0, error: "D1 binding DB is not configured" };
    }
    try {
      await ensureUltraTables(env.DB);
      const ping = await env.DB.prepare("SELECT 1 AS ok").first();
      const tablesRes = await env.DB.prepare(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('tasks', 'audit_logs', 'memory_snapshots', 'research_logs', 'automation_rules')"
      ).all();
      const tables = Array.isArray(tablesRes?.results) ? tablesRes.results.map((r) => r.name) : [];
      const selectOk = ping === null || Number(ping?.ok ?? 1) === 1;
      return {
        configured: true,
        ok: selectOk,
        tablesReady: tables.length,
        tables,
        latencyMs: Date.now() - started,
        error: selectOk ? null : "D1 SELECT 1 returned unexpected result"
      };
    } catch (err) {
      return {
        configured: true,
        ok: false,
        latencyMs: Date.now() - started,
        error: String(redactLogValue(err?.message || "D1 query failed")).slice(0, 200)
      };
    }
  };

  const probeKv = async () => {
    const started = Date.now();
    if (!env?.ULTRA_KV) {
      return { configured: false, ok: false, readWriteVerified: false, latencyMs: 0, error: "KV binding ULTRA_KV is not configured" };
    }
    const probeKey = `diag:${crypto.randomUUID()}`;
    try {
      await env.ULTRA_KV.put(probeKey, "ok", { expirationTtl: 60 });
      const readBack = await env.ULTRA_KV.get(probeKey);
      if (typeof env.ULTRA_KV.delete === "function") {
        await env.ULTRA_KV.delete(probeKey).catch(() => {});
      }
      const verified = readBack === "ok";
      return {
        configured: true,
        ok: verified,
        readWriteVerified: verified,
        latencyMs: Date.now() - started,
        error: verified ? null : "KV read-back mismatch"
      };
    } catch (err) {
      return {
        configured: true,
        ok: false,
        readWriteVerified: false,
        latencyMs: Date.now() - started,
        error: String(redactLogValue(err?.message || "KV operation failed")).slice(0, 200)
      };
    }
  };

  const probeGemini = async () => {
    const started = Date.now();
    const apiKey = typeof env?.GEMINI_API_KEY === "string" ? env.GEMINI_API_KEY.trim() : "";
    if (!apiKey) {
      return { configured: false, ok: false, verified: false, model: geminiModel, latencyMs: 0, errorType: "configuration", error: "GEMINI_API_KEY secret is not configured" };
    }
    const candidates = geminiModel === FALLBACK_GEMINI_CHAT_MODEL
      ? [geminiModel]
      : [geminiModel, FALLBACK_GEMINI_CHAT_MODEL];
    let lastStatus = 502;
    let lastErr = "Gemini probe failed";
    for (let i = 0; i < candidates.length; i++) {
      const candidate = candidates[i];
      try {
        const gUrl = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(candidate)}:generateContent?key=${encodeURIComponent(apiKey)}`;
        const res = await fetch(gUrl, {
          method: "POST",
          signal: AbortSignal.timeout(probeTimeoutMs),
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            contents: [{ role: "user", parts: [{ text: "Reply with OK" }] }],
            generationConfig: { maxOutputTokens: 16 }
          })
        });
        const data = await res.json().catch(() => ({}));
        lastStatus = res.status;
        if (res.ok) {
          const text = data?.candidates?.[0]?.content?.parts?.[0]?.text || "";
          const ok = Boolean(String(text).trim());
          return {
            configured: true,
            ok,
            verified: ok,
            status: res.status,
            model: candidate,
            latencyMs: Date.now() - started,
            errorType: ok ? null : "empty_response",
            error: ok ? null : "Gemini returned empty response"
          };
        }
        lastErr = data?.error?.message || `Gemini HTTP ${res.status}`;
        if (res.status !== 404 || i === candidates.length - 1) {
          const classified = classifyUpstreamFailure("gemini", res.status, lastErr);
          return {
            configured: true,
            ok: false,
            verified: false,
            status: res.status,
            model: candidate,
            latencyMs: Date.now() - started,
            errorType: classified.errorType,
            error: String(redactLogValue(classified.message)).slice(0, 220)
          };
        }
      } catch (err) {
        const classified = classifyUpstreamFailure("gemini", 504, err?.message, err);
        return {
          configured: true,
          ok: false,
          verified: false,
          status: classified.httpStatus,
          model: candidate,
          latencyMs: Date.now() - started,
          errorType: classified.errorType,
          error: String(redactLogValue(classified.message)).slice(0, 220)
        };
      }
    }
    return {
      configured: true,
      ok: false,
      verified: false,
      status: lastStatus,
      model: geminiModel,
      latencyMs: Date.now() - started,
      errorType: "model",
      error: String(redactLogValue(lastErr)).slice(0, 220)
    };
  };

  const probeOpenAI = async () => {
    const started = Date.now();
    const apiKey = typeof env?.OPENAI_API_KEY === "string" ? env.OPENAI_API_KEY.trim() : "";
    if (!apiKey) {
      return { configured: false, ok: false, verified: false, model: openaiModel, latencyMs: 0, errorType: "configuration", error: "OPENAI_API_KEY secret is not configured" };
    }
    try {
      const res = await fetch("https://api.openai.com/v1/responses", {
        method: "POST",
        signal: AbortSignal.timeout(probeTimeoutMs),
        headers: {
          Authorization: `Bearer ${apiKey}`,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          model: openaiModel,
          input: [{ role: "user", content: "Reply with OK" }],
          max_output_tokens: 16,
          store: false
        })
      });
      const raw = await res.text();
      let parsed = {};
      try {
        parsed = JSON.parse(raw);
      } catch {
        parsed = {};
      }
      if (!res.ok) {
        const classified = classifyUpstreamFailure("openai", res.status, parsed?.error?.message || `OpenAI HTTP ${res.status}`);
        return {
          configured: true,
          ok: false,
          verified: false,
          status: res.status,
          model: openaiModel,
          latencyMs: Date.now() - started,
          errorType: classified.errorType,
          error: String(redactLogValue(classified.message)).slice(0, 220)
        };
      }
      let text = parsed?.output_text || "";
      if (!text && Array.isArray(parsed?.output)) {
        for (const item of parsed.output) {
          for (const part of item.content || []) {
            if (part.type === "output_text") text += part.text || "";
          }
        }
      }
      const ok = Boolean(String(text).trim());
      return {
        configured: true,
        ok,
        verified: ok,
        status: res.status,
        model: openaiModel,
        latencyMs: Date.now() - started,
        errorType: ok ? null : "empty_response",
        error: ok ? null : "OpenAI returned empty output"
      };
    } catch (err) {
      const classified = classifyUpstreamFailure("openai", 504, err?.message, err);
      return {
        configured: true,
        ok: false,
        verified: false,
        status: classified.httpStatus,
        model: openaiModel,
        latencyMs: Date.now() - started,
        errorType: classified.errorType,
        error: String(redactLogValue(classified.message)).slice(0, 220)
      };
    }
  };

  const probeWorkersAi = async () => {
    const started = Date.now();
    if (!env?.AI) {
      return { configured: false, ok: false, verified: false, model: workersModel, latencyMs: 0, errorType: "configuration", normalizedError: "PROVIDER_DISABLED", error: "Workers AI binding AI is not configured" };
    }
    try {
      const { model } = await runWorkersAI(
        env,
        [{ role: "user", content: "Reply with OK" }],
        { model: workersModel, maxTokens: 12, temperature: 0.1 }
      );
      recordProviderSuccess(env, "workers_ai", model);
      return {
        configured: true,
        ok: true,
        verified: true,
        model,
        latencyMs: Date.now() - started,
        errorType: null,
        normalizedError: null,
        error: null
      };
    } catch (err) {
      const classified = err instanceof ProviderError
        ? err
        : classifyUpstreamFailure("cloudflare-ai", 502, err?.message, err);
      recordProviderFailure(env, "workers_ai", classified, workersModel);
      return {
        configured: true,
        ok: false,
        verified: false,
        model: workersModel,
        latencyMs: Date.now() - started,
        errorType: classified.errorType,
        normalizedError: classified.normalizedError,
        error: String(redactLogValue(classified.message)).slice(0, 220)
      };
    }
  };

  const probeModal = async () => {
    const started = Date.now();
    const cfg = resolveModalConfig(env);
    if (!cfg.configured) {
      return { configured: false, ok: false, verified: false, model: cfg.model, latencyMs: 0, errorType: "configuration", normalizedError: "PROVIDER_DISABLED", error: "MODAL_API_URL is not configured" };
    }
    try {
      const headers = buildModalAuthHeaders(cfg, { "Content-Type": "application/json" });
      const model = await resolveModalServedModel(env, cfg);
      const res = await fetch(cfg.chatUrl, {
        method: "POST",
        signal: AbortSignal.timeout(probeTimeoutMs),
        headers,
        body: JSON.stringify({
          model,
          messages: [{ role: "user", content: "Reply with OK" }],
          max_tokens: 12,
          temperature: 0.1
        })
      });
      const raw = await res.text();
      let parsed = {};
      try {
        parsed = JSON.parse(raw);
      } catch {
        parsed = {};
      }
      if (!res.ok) {
        const classified = classifyUpstreamFailure(cfg.mode, res.status, parsed?.error?.message || `${cfg.mode} HTTP ${res.status}`);
        recordProviderFailure(env, "modal", classified, model);
        return {
          configured: true,
          ok: false,
          verified: false,
          status: res.status,
          model,
          latencyMs: Date.now() - started,
          errorType: classified.errorType,
          normalizedError: classified.normalizedError,
          error: String(redactLogValue(classified.message)).slice(0, 220)
        };
      }
      const text = String(parsed?.choices?.[0]?.message?.content || parsed?.choices?.[0]?.text || "").trim();
      const ok = Boolean(text);
      if (ok) {
        recordProviderSuccess(env, "modal", model);
      } else {
        recordProviderFailure(env, "modal", new ProviderError(cfg.mode, "Modal returned empty response", 502, "server", true, "INVALID_RESPONSE"), model);
      }
      return {
        configured: true,
        ok,
        verified: ok,
        status: res.status,
        model,
        latencyMs: Date.now() - started,
        errorType: ok ? null : "empty_response",
        normalizedError: ok ? null : "INVALID_RESPONSE",
        error: ok ? null : `${cfg.mode} returned empty output`
      };
    } catch (err) {
      const classified = classifyUpstreamFailure(cfg.mode, 504, err?.message, err);
      recordProviderFailure(env, "modal", classified, cfg.model);
      return {
        configured: true,
        ok: false,
        verified: false,
        status: classified.httpStatus,
        model: cfg.model,
        latencyMs: Date.now() - started,
        errorType: classified.errorType,
        normalizedError: classified.normalizedError,
        error: String(redactLogValue(classified.message)).slice(0, 220)
      };
    }
  };

  const [d1, kv, gemini, openai, workers_ai, modal] = await Promise.all([
    probeD1(),
    probeKv(),
    probeGemini().then((r) => {
      if (r.ok) recordProviderSuccess(env, "gemini", r.model);
      else if (r.configured) recordProviderFailure(env, "gemini", new ProviderError("gemini", r.error, r.status || 502, r.errorType || "server", false, r.errorType === "auth" ? "AUTHENTICATION_FAILED" : r.errorType === "quota" ? "QUOTA_EXHAUSTED" : r.errorType === "timeout" ? "TIMEOUT" : "NETWORK_ERROR"), r.model);
      return r;
    }),
    probeOpenAI().then((r) => {
      if (r.ok) recordProviderSuccess(env, "openai", r.model);
      else if (r.configured) recordProviderFailure(env, "openai", new ProviderError("openai", r.error, r.status || 502, r.errorType || "server", false, r.errorType === "auth" ? "AUTHENTICATION_FAILED" : r.errorType === "quota" ? "QUOTA_EXHAUSTED" : r.errorType === "timeout" ? "TIMEOUT" : "NETWORK_ERROR"), r.model);
      return r;
    }),
    probeWorkersAi(),
    probeModal()
  ]);

  return {
    checkedAt: new Date().toISOString(),
    overallOk: Boolean(gemini.ok || openai.ok || workers_ai.ok || modal.ok),
    d1,
    kv,
    providers: {
      gemini,
      openai,
      workers_ai,
      ...(modal.configured ? { modal } : {})
    },
    providerHealth: buildProviderHealthSnapshot(env)
  };
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const pathname = normalizePathname(url.pathname);
    const respond = (data, status = 200, extraHeaders = {}) => reply(data, status, request, env, extraHeaders);

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: resolveCorsHeaders(request, env) });
    }

    if ((pathname === "/health" || pathname === "/") && request.method === "GET") {
      const authConfigured = Boolean(typeof env?.ULTRA_AUTH_TOKEN === "string" && env.ULTRA_AUTH_TOKEN.trim());
      const devMode = String(env?.DEV_ALLOW_UNAUTHENTICATED || "false").trim().toLowerCase() === "true" && isLocalDevHostname(url);
      const workersAiConfigured = Boolean(env?.AI);
      const geminiConfigured = Boolean(typeof env?.GEMINI_API_KEY === "string" && env.GEMINI_API_KEY.trim());
      const openaiConfigured = Boolean(typeof env?.OPENAI_API_KEY === "string" && env.OPENAI_API_KEY.trim());
      const modalCfg = resolveModalConfig(env);
      const availableProviders = [
        ...(geminiConfigured ? ["gemini"] : []),
        ...(openaiConfigured ? ["openai"] : []),
        ...(workersAiConfigured ? ["workers_ai"] : []),
        ...(modalCfg.configured ? ["modal"] : [])
      ];
      const ttsModel = env?.GEMINI_TTS_MODEL || DEFAULT_GEMINI_TTS_MODEL;
      return respond({
        ok: true,
        status: "online",
        service: "ultra-ai-voice",
        displayName: "ULTRA AI Voice",
        version: WORKER_VERSION,
        workerUrl: WORKER_BASE_URL,
        authConfigured,
        devMode: !authConfigured && devMode,
        aiConfigured: workersAiConfigured || geminiConfigured || openaiConfigured || modalCfg.configured,
        workersAiConfigured,
        geminiConfigured,
        openaiConfigured,
        modalConfigured: modalCfg.configured,
        availableProviders,
        d1Configured: Boolean(env?.DB),
        kvConfigured: Boolean(env?.ULTRA_KV),
        firebaseAuthOptional: Boolean(typeof env?.FIREBASE_PROJECT_ID === "string" && env.FIREBASE_PROJECT_ID.trim()),
        firebaseProjectConfigured: Boolean(typeof env?.FIREBASE_PROJECT_ID === "string" && env.FIREBASE_PROJECT_ID.trim()),
        cloudMemoryReady: Boolean(env?.DB && typeof env?.FIREBASE_PROJECT_ID === "string" && env.FIREBASE_PROJECT_ID.trim()),
        ttsModel,
        toolCount: Object.keys(TOOL_SCHEMAS).length,
        providers: {
          workersAi: workersAiConfigured,
          openai: openaiConfigured,
          gemini: geminiConfigured,
          modal: modalCfg.configured,
          whisper: workersAiConfigured || geminiConfigured,
          neuralTts: geminiConfigured || openaiConfigured
        }
      });
    }

    const auth = authorizeRequest(request, env, url);
    if (!auth.authorized) {
      return respond({ ok: false, errorType: "auth", normalizedError: "AUTHENTICATION_FAILED", error: auth.error }, auth.status || 401);
    }

    const firebaseCheck = await evaluateFirebaseHeaders(request, env);
    if (!firebaseCheck.ok) {
      return respond({ ok: false, errorType: "auth", normalizedError: "AUTHENTICATION_FAILED", error: firebaseCheck.error }, firebaseCheck.status || 401);
    }

    if ((pathname === "/api/status" || pathname === "/api/diagnostics") && (request.method === "GET" || request.method === "POST")) {
      if (url.searchParams.get("reset") === "true") {
        resetProviderHealth(env);
      }
      const workersAiConfigured = Boolean(env?.AI);
      const geminiConfigured = Boolean(typeof env?.GEMINI_API_KEY === "string" && env.GEMINI_API_KEY.trim());
      const openaiConfigured = Boolean(typeof env?.OPENAI_API_KEY === "string" && env.OPENAI_API_KEY.trim());
      const modalCfg = resolveModalConfig(env);
      const availableProviders = [
        ...(geminiConfigured ? ["gemini"] : []),
        ...(openaiConfigured ? ["openai"] : []),
        ...(workersAiConfigured ? ["workers_ai"] : []),
        ...(modalCfg.configured ? ["modal"] : [])
      ];
      const firebaseProjectConfigured = Boolean(typeof env?.FIREBASE_PROJECT_ID === "string" && env.FIREBASE_PROJECT_ID.trim());
      const shouldProbe = pathname === "/api/diagnostics" || url.searchParams.get("probe") === "true";
      const probe = shouldProbe ? await runLiveConnectivityProbe(env) : undefined;
      const providerHealth = probe?.providerHealth || buildProviderHealthSnapshot(env);
      return respond({
        ok: true,
        status: "online",
        service: "ultra-ai-voice",
        displayName: "ULTRA AI Voice",
        version: WORKER_VERSION,
        authVerified: true,
        authMode: auth.mode,
        firebaseAuth: firebaseCheck.meta,
        defaultProvider: env?.DEFAULT_PROVIDER || "auto",
        availableProviders,
        providerHealth,
        models: {
          geminiDefault: env?.GEMINI_MODEL || DEFAULT_GEMINI_MODEL,
          geminiAllowed: Array.from(ALLOWED_GEMINI_CHAT_MODELS),
          geminiTranscribe: env?.GEMINI_TRANSCRIBE_MODEL || DEFAULT_GEMINI_TRANSCRIBE_MODEL,
          geminiTts: env?.GEMINI_TTS_MODEL || DEFAULT_GEMINI_TTS_MODEL,
          openaiDefault: env?.OPENAI_MODEL || "gpt-4o-mini",
          openaiTts: env?.OPENAI_TTS_MODEL || "tts-1",
          cloudflareDefault: env?.CF_AI_MODEL || DEFAULT_CF_AI_MODEL,
          modalDefault: modalCfg.model
        },
        bindings: {
          workersAi: workersAiConfigured,
          d1Database: Boolean(env?.DB),
          kvRateLimit: Boolean(env?.ULTRA_KV),
          firebaseProjectConfigured,
          cloudMemoryReady: Boolean(env?.DB && firebaseProjectConfigured),
          geminiConfigured,
          openaiConfigured,
          modalConfigured: modalCfg.configured
        },
        ...(probe ? { probe } : {}),
        toolCount: Object.keys(TOOL_SCHEMAS).length,
        endpoints: [
          "/",
          "/health",
          "/api/status",
          "/api/diagnostics",
          "/api/voice",
          "/api/tts",
          "/api/transcribe",
          "/api/research",
          "/api/memory",
          "/api/awareness",
          "/api/automation",
          "/api/execute",
          "/api/tools",
          "/api/tools/validate",
          "/api/tasks",
          "/api/audit",
          "/api/github/status",
          "/api/github/read",
          "/api/github/propose-pr"
        ]
      });
    }

    // ============================================================
    // ULTRA AI MAIN CHAT ENDPOINT
    // Android ModelRouter.kt calls POST /api/voice
    // ============================================================
    if ((pathname === "/api/voice" || pathname === "/") && request.method === "POST") {
      const rate = await checkRateLimit(request, env);
      const rateHeaders = rate.remaining !== null ? { "X-RateLimit-Remaining": String(rate.remaining) } : {};

      if (!rate.allowed) {
        return respond({
          ok: false,
          errorType: "rate_limit",
          error: "Too many requests. Please wait and try again.",
          limit: rate.limit
        }, 429, rateHeaders);
      }

      let body;

      try {
        const rawBody = await request.text();

        if (rawBody.length > 256 * 1024) {
          return respond({
            ok: false,
            errorType: "validation",
            error: "Request body is too large."
          }, 413, rateHeaders);
        }

        body = JSON.parse(rawBody);
      } catch {
        return respond({
          ok: false,
          errorType: "validation",
          error: "Invalid JSON request body."
        }, 400, rateHeaders);
      }

      const message = String(body.message || body.prompt || "").trim();

      if (!message) {
        return respond({
          ok: false,
          errorType: "validation",
          error: "Message is required."
        }, 400, rateHeaders);
      }

      if (message.length > 12000) {
        return respond({
          ok: false,
          errorType: "validation",
          error: "Message is too long."
        }, 413, rateHeaders);
      }

      const language = String(body.language || "Auto").slice(0, 40);

      const requestedProvider = String(
        body.provider || env.DEFAULT_PROVIDER || "auto"
      ).trim().toLowerCase();

      const requestedModel = String(body.model || "").trim();
      const allowFallback = Boolean(body.allowFallback);

      const allowedProviders = [
        "auto",
        "gemini",
        "workers_ai",
        "cloudflare",
        "openai",
        "modal",
        "deepseek",
        "openai_compatible"
      ];

      if (!allowedProviders.includes(requestedProvider)) {
        return respond({
          ok: false,
          errorType: "validation",
          normalizedError: "PROVIDER_DISABLED",
          error: "Unsupported AI provider.",
          requestedProvider
        }, 400, rateHeaders);
      }

      const history = Array.isArray(body.history)
        ? body.history.slice(-20).map((item) => {
            const rawRole = String(item?.role || "user");
            const normalizedRole = rawRole === "model"
              ? "assistant"
              : (["user", "assistant"].includes(rawRole) ? rawRole : "user");
            return {
              role: normalizedRole,
              content: String(item?.content || "").slice(0, 6000)
            };
          }).filter((item) => item.content.trim())
        : [];

      const toolsJson = typeof body.tools === "string"
        ? body.tools.slice(0, 8000)
        : JSON.stringify(Array.isArray(body.tools) ? body.tools.slice(0, 30) : []);

      const screenContext = String(body.screenContext || "").slice(0, 1800);

      const extraContext = {
        personality: String(body.personality || "").slice(0, 600),
        memoryContext: String(body.memoryContext || "").slice(0, 1200),
        awarenessContext: String(body.awarenessContext || "").slice(0, 500)
      };

      const startedAt = Date.now();
      const attemptedProviders = [];
      const providerHealthKey = (p) => (p === "cloudflare" ? "workers_ai" : ((p === "deepseek" || p === "openai_compatible") ? "modal" : p));

      async function runSelectedProvider(provider) {
        const normalizedAttempt = (provider === "workers_ai" || provider === "cloudflare")
          ? "workersai"
          : ((provider === "deepseek" || provider === "openai_compatible") ? "modal" : provider);
        if (!attemptedProviders.includes(normalizedAttempt)) {
          attemptedProviders.push(normalizedAttempt);
        }

        if (provider === "gemini") {
          if (!env.GEMINI_API_KEY) {
            throw new ProviderError(
              "gemini",
              "GEMINI_API_KEY is not configured.",
              503,
              "configuration",
              false,
              "PROVIDER_DISABLED"
            );
          }

          const res = await callGeminiRest(
            env,
            message,
            history,
            language,
            toolsJson,
            screenContext,
            requestedModel,
            extraContext
          );
          recordProviderSuccess(env, "gemini", res.provider);
          return { ...res, usedProvider: "gemini" };
        }

        if (provider === "workers_ai" || provider === "cloudflare") {
          if (!env.AI) {
            throw new ProviderError(
              "cloudflare-ai",
              "Workers AI binding AI is not configured.",
              503,
              "configuration",
              false,
              "PROVIDER_DISABLED"
            );
          }

          const res = await callWorkersAI(
            env,
            message,
            history,
            language,
            toolsJson,
            screenContext,
            extraContext
          );
          recordProviderSuccess(env, "workers_ai", res.model);
          return { ...res, usedProvider: "workersai" };
        }

        if (provider === "modal" || provider === "deepseek" || provider === "openai_compatible") {
          const modalCfg = resolveModalConfig(env);
          if (!modalCfg.configured) {
            throw new ProviderError(
              "modal",
              "Modal/DeepSeek endpoint is not configured.",
              503,
              "configuration",
              false,
              "PROVIDER_DISABLED"
            );
          }
          const res = await callModalOpenAICompatible(
            env,
            message,
            history,
            language,
            toolsJson,
            screenContext,
            requestedModel,
            extraContext
          );
          recordProviderSuccess(env, "modal", res.model);
          return { ...res, usedProvider: "modal" };
        }

        if (provider === "openai") {
          if (!env.OPENAI_API_KEY) {
            throw new ProviderError(
              "openai",
              "OPENAI_API_KEY is not configured.",
              503,
              "configuration",
              false,
              "PROVIDER_DISABLED"
            );
          }

          const res = await callOpenAI(
            env,
            message,
            history,
            language,
            toolsJson,
            screenContext,
            extraContext
          );
          recordProviderSuccess(env, "openai", res.provider);
          return { ...res, usedProvider: "openai" };
        }

        throw new ProviderError(
          provider,
          "Unsupported provider.",
          400,
          "configuration",
          false,
          "PROVIDER_DISABLED"
        );
      }

      let result = null;
      let lastError = null;

      const modalCfg = resolveModalConfig(env);
      const freeFirst = Boolean(body.freeFirst);
      const defaultPool = freeFirst
        ? [
            ...(env.AI ? ["workers_ai"] : []),
            ...(modalCfg.configured ? ["modal"] : []),
            ...(env.GEMINI_API_KEY ? ["gemini"] : []),
            ...(env.OPENAI_API_KEY ? ["openai"] : [])
          ]
        : [
            ...(env.GEMINI_API_KEY ? ["gemini"] : []),
            ...(env.AI ? ["workers_ai"] : []),
            ...(modalCfg.configured ? ["modal"] : []),
            ...(env.OPENAI_API_KEY ? ["openai"] : [])
          ];
      const requestedPriority = Array.isArray(body.priority)
        ? body.priority
            .map((p) => String(p || "").trim().toLowerCase())
            .filter((p) => ["gemini", "workers_ai", "cloudflare", "openai", "modal", "deepseek"].includes(p))
        : [];
      const fallbackPool = requestedPriority.length > 0
        ? [
            ...requestedPriority.filter((p) => defaultPool.includes(providerHealthKey(p))),
            ...defaultPool.filter((p) => !requestedPriority.some((rp) => providerHealthKey(rp) === p))
          ]
        : defaultPool;

      const rawOrder = requestedProvider === "auto"
        ? fallbackPool
        : (allowFallback
            ? [requestedProvider, ...fallbackPool.filter((p) => providerHealthKey(p) !== providerHealthKey(requestedProvider))]
            : [requestedProvider]);

      // In auto mode, skip providers inside an active cooldown unless all providers are in cooldown.
      const providerOrder = requestedProvider === "auto"
        ? (() => {
            const healthy = rawOrder.filter((p) => !isProviderInCooldown(env, providerHealthKey(p)));
            return healthy.length > 0 ? healthy : rawOrder;
          })()
        : rawOrder;

      if (providerOrder.length === 0) {
        return respond({
          ok: false,
          errorType: "configuration",
          normalizedError: "PROVIDER_DISABLED",
          requestedProvider,
          attemptedProviders,
          error: "No AI provider is configured. Configure Workers AI, Modal, Gemini, or OpenAI."
        }, 503, rateHeaders);
      }

      for (const provider of providerOrder) {
        const healthKey = providerHealthKey(provider);
        const maxAttempts = 2; // 1 retry max for transient network errors only
        for (let attempt = 1; attempt <= maxAttempts; attempt++) {
          try {
            result = await runSelectedProvider(provider);
            if (result && result.rawText) {
              break;
            }
          } catch (err) {
            lastError = err;
            const norm = err?.normalizedError || "NETWORK_ERROR";
            recordProviderFailure(env, healthKey, err);
            logStructured("warn", "voice_provider_failed", {
              provider,
              attempt,
              errorType: err?.errorType || "provider",
              normalizedError: norm,
              message: String(err?.message || "Provider failed").slice(0, 250)
            });
            const shouldRetrySameProvider =
              attempt < maxAttempts &&
              norm === "NETWORK_ERROR" &&
              (err?.httpStatus || 502) >= 500;
            if (!shouldRetrySameProvider) {
              break;
            }
          }
        }
        if (result && result.rawText) {
          break;
        }
        // Explicit provider selection must not silently switch providers unless allowFallback is true.
        if (requestedProvider !== "auto" && !allowFallback) {
          break;
        }
      }

      if (!result || !result.rawText) {
        const error = lastError instanceof ProviderError
          ? lastError
          : classifyUpstreamFailure("gateway", 502, lastError?.message, lastError);

        return respond({
          ok: false,
          errorType: error.errorType || "provider",
          normalizedError: error.normalizedError || "NETWORK_ERROR",
          provider: error.provider || "gateway",
          requestedProvider,
          attemptedProviders,
          error: String(error.message || "AI provider unavailable").slice(0, 500),
          timestamp: new Date().toISOString()
        }, error.httpStatus || 502, rateHeaders);
      }

      const parsed = parseModelOutput(result.rawText);

      const safeReply = String(parsed.reply || "").trim();

      if (!safeReply) {
        return respond({
          ok: false,
          errorType: "empty_response",
          normalizedError: "INVALID_RESPONSE",
          provider: result.provider,
          usedProvider: result.usedProvider,
          error: "AI provider returned an empty reply."
        }, 502, rateHeaders);
      }

      return respond({
        ok: true,
        service: "ultra-ai-voice",
        provider: result.provider,
        usedProvider: result.usedProvider,
        requestedProvider,
        attemptedProviders,
        latencyMs: Date.now() - startedAt,
        thoughtSummary: String(parsed.thoughtSummary || "Request processed").slice(0, 400),
        reply: safeReply,
        response: safeReply,
        answer: safeReply,
        nextActionNeeded: Boolean(parsed.nextActionNeeded),
        toolCalls: Array.isArray(parsed.toolCalls) ? parsed.toolCalls : [],
        rateRemaining: rate.remaining,
        timestamp: new Date().toISOString()
      }, 200, rateHeaders);
    }

    if (pathname === "/api/tools" && request.method === "GET") {
      return respond({ ok: true, toolCount: Object.keys(TOOL_SCHEMAS).length, tools: TOOL_SCHEMAS });
    }

    if (pathname === "/api/execute" && request.method === "POST") {
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, errorType: "validation", error: "Invalid JSON body" }, 400);
      }
      const toolId = String(body.toolId || "").trim();
      if (!toolId) {
        return respond({ ok: false, errorType: "validation", error: "toolId is required" }, 400);
      }
      let args = {};
      if (typeof body.argsJson === "string") {
        try {
          args = JSON.parse(body.argsJson || "{}");
        } catch {
          return respond({ ok: false, errorType: "validation", error: "Invalid argsJson" }, 400);
        }
      } else if (body.args && typeof body.args === "object") {
        args = body.args;
      }
      const validation = validateToolCall(toolId, args);
      if (!validation.valid) {
        return respond({
          ok: false,
          errorType: "validation",
          toolId,
          riskLevel: validation.riskLevel,
          errors: validation.errors,
          error: validation.errors.join("; ")
        }, 422);
      }
      const confirmed = Boolean(body.confirmed);
      if (validation.riskLevel === "HIGH" && !confirmed) {
        await recordAuditSafe(env, {
          userId: firebaseCheck.meta.uid || String(body.userId || "device"),
          toolId,
          riskLevel: validation.riskLevel,
          status: "CONFIRMATION_REQUIRED",
          summary: `Confirmation required before executing ${toolId}`
        });
        return respond({
          ok: false,
          requiresConfirmation: true,
          toolId,
          riskLevel: validation.riskLevel,
          error: `Explicit confirmation required for high-risk tool '${toolId}'.`
        }, 403);
      }
      await recordAuditSafe(env, {
        userId: firebaseCheck.meta.uid || String(body.userId || "device"),
        toolId,
        riskLevel: validation.riskLevel,
        status: "VALIDATED",
        summary: `Tool ${toolId} validated for device execution`
      });
      return respond({
        ok: true,
        validated: true,
        executionTarget: "android_device",
        toolId,
        riskLevel: validation.riskLevel,
        args,
        message: `Validated '${toolId}' (${validation.riskLevel}); ready for on-device Android TaskExecutor.`
      });
    }

    if (pathname === "/api/awareness" && request.method === "POST") {
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400);
      }
      const batteryPercent = Number.isFinite(Number(body.batteryPercent)) ? Number(body.batteryPercent) : -1;
      const isCharging = Boolean(body.charging);
      const isOnline = body.online !== undefined ? Boolean(body.online) : true;
      const networkType = String(body.networkType || "unknown").slice(0, 32);
      const activePackage = String(body.activePackage || "").slice(0, 120);
      const language = String(body.language || "Auto").slice(0, 40);
      const recommendations = [];
      if (!isOnline) {
        recommendations.push("Use OfflineAssistantEngine for local commands, math, and app launches.");
      }
      if (batteryPercent >= 0 && batteryPercent <= 20 && !isCharging) {
        recommendations.push("Battery is low (<21%); enable battery-conscious listening and prefer turbo replies.");
      }
      if (activePackage) {
        recommendations.push(`Context active app: ${activePackage}.`);
      }
      return respond({
        ok: true,
        serverTime: new Date().toISOString(),
        awareness: {
          networkType,
          online: isOnline,
          batteryPercent,
          charging: isCharging,
          activePackage,
          language
        },
        recommendations
      });
    }

    if (pathname === "/api/memory" && request.method === "POST") {
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400);
      }

      const projectId = typeof env?.FIREBASE_PROJECT_ID === "string" ? env.FIREBASE_PROJECT_ID.trim() : "";
      if (!projectId) {
        return respond({
          ok: false,
          errorType: "configuration",
          error: "FIREBASE_PROJECT_ID is not configured on this Worker for per-user cloud memory isolation."
        }, 503);
      }
      if (!firebaseCheck.meta.firebaseAuthPresent) {
        return respond({
          ok: false,
          errorType: "auth",
          error: "Missing X-Firebase-Auth token for cloud memory."
        }, 401);
      }
      if (!firebaseCheck.meta.firebaseAuthVerified || !firebaseCheck.meta.uid) {
        return respond({
          ok: false,
          errorType: "auth",
          error: firebaseCheck.firebaseAuthError || "Invalid or expired Firebase Auth token."
        }, firebaseCheck.firebaseAuthStatus || 401);
      }

      const operation = String(body.operation || "list").toLowerCase().trim();
      const userId = firebaseCheck.meta.uid;

      if (!env.DB) {
        return respond({
          ok: false,
          dbConfigured: false,
          error: "D1 database (DB) is not bound on this Worker. Local Android encrypted Room vault remains active."
        }, 503);
      }

      try {
        await ensureUltraTables(env.DB);
        if (operation === "save") {
          const title = String(body.title || "").trim().slice(0, 80);
          const content = String(body.content || "").trim().slice(0, 1400);
          const category = String(body.category || "KNOWLEDGE").toUpperCase().slice(0, 32);
          if (!title || !content) {
            return respond({ ok: false, error: "Both title and content are required" }, 400);
          }
          if (containsSensitiveMemoryData(title) || containsSensitiveMemoryData(content)) {
            return respond({
              ok: false,
              blockedByPrivacyGuard: true,
              error: "Blocked by PrivacyGuard: passwords, OTP codes, and API tokens cannot be stored."
            }, 422);
          }
          const rawId = String(body.id || "").trim().replace(/[^a-zA-Z0-9_-]/g, "").slice(0, 64);
          const id = rawId || `mem_${crypto.randomUUID().slice(0, 12)}`;
          const existingOwnerRow = await env.DB.prepare(
            "SELECT user_id FROM memory_snapshots WHERE id = ?1 LIMIT 1"
          )
            .bind(id)
            .first();
          if (existingOwnerRow && existingOwnerRow.user_id !== userId) {
            return respond({
              ok: false,
              errorType: "auth",
              error: "Cannot overwrite memory owned by another user."
            }, 403);
          }
          const now = Date.now();
          const ttlDays = Math.max(0, Math.min(365, Number(body.ttlDays ?? 30)));
          const expiresAt = ttlDays === 0 ? 0 : now + ttlDays * 86_400_000;
          await env.DB.prepare(
            "INSERT INTO memory_snapshots (id, user_id, category, title, content_redacted, expires_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7) " +
              "ON CONFLICT(id) DO UPDATE SET category = excluded.category, title = excluded.title, content_redacted = excluded.content_redacted, expires_at = excluded.expires_at, updated_at = excluded.updated_at WHERE memory_snapshots.user_id = excluded.user_id"
          )
            .bind(id, userId, category, title, content, expiresAt, now)
            .run();
          return respond({
            ok: true,
            operation: "save",
            id,
            category,
            title,
            encrypted: content.startsWith("ENCv1:") || Boolean(body.encrypted),
            expiresAt,
            updatedAt: now
          }, 201);
        }

        if (operation === "delete") {
          const id = String(body.id || "").trim();
          const query = String(body.query || "").trim();
          if (id) {
            const res = await env.DB.prepare("DELETE FROM memory_snapshots WHERE id = ?1 AND user_id = ?2").bind(id, userId).run();
            return respond({ ok: true, operation: "delete", deleted: res.meta?.changes || 0 });
          }
          if (query) {
            const like = `%${query}%`;
            const res = await env.DB.prepare(
              "DELETE FROM memory_snapshots WHERE user_id = ?1 AND (title LIKE ?2 OR content_redacted LIKE ?2)"
            ).bind(userId, like).run();
            return respond({ ok: true, operation: "delete", deleted: res.meta?.changes || 0 });
          }
          return respond({ ok: false, error: "Provide id or query to delete memory" }, 400);
        }

        if (operation === "clear") {
          const res = await env.DB.prepare("DELETE FROM memory_snapshots WHERE user_id = ?1").bind(userId).run();
          return respond({ ok: true, operation: "clear", deleted: res.meta?.changes || 0 });
        }

        if (operation === "search") {
          const query = String(body.query || "").trim();
          const like = `%${query}%`;
          const rows = await env.DB.prepare(
            "SELECT id, category, title, content_redacted, expires_at, updated_at FROM memory_snapshots " +
              "WHERE user_id = ?1 AND (expires_at IS NULL OR expires_at = 0 OR expires_at > ?2) " +
              "AND (title LIKE ?3 OR content_redacted LIKE ?3 OR category LIKE ?3) " +
              "ORDER BY updated_at DESC LIMIT 30"
          )
            .bind(userId, Date.now(), like)
            .all();
          const memories = (rows.results || []).map((r) => ({
            ...r,
            encrypted: String(r.content_redacted || "").startsWith("ENCv1:")
          }));
          return respond({ ok: true, operation: "search", memories });
        }

        // Default: list or export
        const rows = await env.DB.prepare(
          "SELECT id, category, title, content_redacted, expires_at, updated_at FROM memory_snapshots " +
            "WHERE user_id = ?1 AND (expires_at IS NULL OR expires_at = 0 OR expires_at > ?2) " +
            "ORDER BY updated_at DESC LIMIT 50"
        )
          .bind(userId, Date.now())
          .all();
        const memories = (rows.results || []).map((r) => ({
          ...r,
          encrypted: String(r.content_redacted || "").startsWith("ENCv1:")
        }));
        return respond({ ok: true, operation, exportedAt: new Date().toISOString(), memories });
      } catch (err) {
        logStructured("error", "d1_memory_failed", { message: err?.message || "d1 error" });
        return respond({ ok: false, error: "Memory database operation failed" }, 500);
      }
    }

    if (pathname === "/api/automation" && request.method === "POST") {
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400);
      }
      const operation = String(body.operation || "list").toLowerCase().trim();
      const userId = firebaseCheck.meta.uid || String(body.userId || "device").slice(0, 64);

      if (!env.DB) {
        return respond({
          ok: false,
          dbConfigured: false,
          error: "D1 database (DB) is not bound on this Worker. Local Room automation rules remain active."
        }, 503);
      }

      try {
        await ensureUltraTables(env.DB);
        if (operation === "add") {
          const name = String(body.name || "").trim().slice(0, 100);
          const actionTool = String(body.actionTool || "open_app").trim();
          if (!name) return respond({ ok: false, error: "Automation rule name is required" }, 400);
          if (!TOOL_SCHEMAS[actionTool]) {
            return respond({ ok: false, error: `Unknown actionTool '${actionTool}'` }, 422);
          }
          const id = `rule_${crypto.randomUUID().slice(0, 12)}`;
          const now = Date.now();
          await env.DB.prepare(
            "INSERT INTO automation_rules (id, user_id, name, description, trigger_type, action_tool, action_args_json, enabled, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)"
          )
            .bind(
              id,
              userId,
              name,
              String(body.description || "User-approved workflow").slice(0, 400),
              String(body.triggerType || "MANUAL_WORKFLOW").slice(0, 40),
              actionTool,
              JSON.stringify(body.actionArgs || {}).slice(0, 1000),
              body.enabled === false ? 0 : 1,
              now
            )
            .run();
          return respond({ ok: true, operation: "add", id, name, actionTool, updatedAt: now }, 201);
        }

        if (operation === "toggle") {
          const id = String(body.id || "").trim();
          if (!id) return respond({ ok: false, error: "Rule id is required" }, 400);
          const nextEnabled = body.enabled ? 1 : 0;
          const res = await env.DB.prepare(
            "UPDATE automation_rules SET enabled = ?1, updated_at = ?2 WHERE id = ?3 AND user_id = ?4"
          ).bind(nextEnabled, Date.now(), id, userId).run();
          if ((res.meta?.changes || 0) === 0) {
            return respond({ ok: false, error: "Automation rule not found" }, 404);
          }
          return respond({ ok: true, operation: "toggle", id, enabled: Boolean(nextEnabled) });
        }

        if (operation === "delete") {
          const id = String(body.id || "").trim();
          if (!id) return respond({ ok: false, error: "Rule id is required" }, 400);
          const res = await env.DB.prepare("DELETE FROM automation_rules WHERE id = ?1 AND user_id = ?2").bind(id, userId).run();
          return respond({ ok: true, operation: "delete", deleted: res.meta?.changes || 0 });
        }

        const rows = await env.DB.prepare(
          "SELECT id, name, description, trigger_type, action_tool, action_args_json, enabled, updated_at FROM automation_rules WHERE user_id = ?1 ORDER BY updated_at DESC LIMIT 50"
        ).bind(userId).all();
        return respond({ ok: true, operation: "list", rules: rows.results || [] });
      } catch (err) {
        logStructured("error", "d1_automation_failed", { message: err?.message || "d1 error" });
        return respond({ ok: false, error: "Automation database operation failed" }, 500);
      }
    }

    if (pathname === "/api/tools/validate" && request.method === "POST") {
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400);
      }
      const res = validateToolCall(String(body.toolId || "").trim(), body.args || {});
      return respond({ ok: true, ...res }, res.valid ? 200 : 422);
    }

    if (pathname === "/api/tasks" && request.method === "GET") {
      if (!env.DB) return respond({ ok: false, error: "D1 database (DB) is not bound" }, 503);
      try {
        await ensureUltraTables(env.DB);
        const userId = firebaseCheck.meta.uid || url.searchParams.get("userId") || "default";
        const rows = await env.DB.prepare(
          "SELECT id, user_id, title, status, tool_id, created_at, updated_at FROM tasks WHERE user_id = ?1 ORDER BY updated_at DESC LIMIT 50"
        )
          .bind(userId)
          .all();
        return respond({ ok: true, tasks: rows.results || [] });
      } catch (err) {
        logStructured("error", "d1_tasks_read_failed", { message: err?.message || "d1 error" });
        return respond({ ok: false, error: "Database query failed" }, 500);
      }
    }

    if (pathname === "/api/tasks" && request.method === "POST") {
      if (!env.DB) return respond({ ok: false, error: "D1 database (DB) is not bound" }, 503);
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400);
      }
      const title = String(body.title || "").trim();
      if (!title) return respond({ ok: false, error: "Task title is required" }, 400);
      try {
        await ensureUltraTables(env.DB);
        const now = Date.now();
        const id = crypto.randomUUID();
        await env.DB.prepare(
          "INSERT INTO tasks (id, user_id, title, status, tool_id, payload_json, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)"
        )
          .bind(
            id,
            firebaseCheck.meta.uid || String(body.userId || "default"),
            title.slice(0, 200),
            String(body.status || "PENDING"),
            String(body.toolId || ""),
            JSON.stringify(body.payload || {}).slice(0, 2000),
            now,
            now
          )
          .run();
        return respond({ ok: true, id, status: "PENDING" }, 201);
      } catch (err) {
        logStructured("error", "d1_tasks_insert_failed", { message: err?.message || "d1 error" });
        return respond({ ok: false, error: "Failed to persist task" }, 500);
      }
    }

    if (pathname.startsWith("/api/tasks/") && request.method === "PATCH") {
      if (!env.DB) return respond({ ok: false, error: "D1 database (DB) is not bound" }, 503);
      const taskId = pathname.slice("/api/tasks/".length).trim();
      if (!taskId) return respond({ ok: false, error: "Task id is required" }, 400);
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400);
      }
      const nextStatus = String(body.status || "COMPLETED").toUpperCase();
      if (!["PENDING", "RUNNING", "COMPLETED", "FAILED", "CANCELLED"].includes(nextStatus)) {
        return respond({ ok: false, error: "Invalid task status" }, 422);
      }
      try {
        await ensureUltraTables(env.DB);
        const res = firebaseCheck.meta.uid
          ? await env.DB.prepare(
              "UPDATE tasks SET status = ?1, updated_at = ?2 WHERE id = ?3 AND user_id = ?4"
            ).bind(nextStatus, Date.now(), taskId, firebaseCheck.meta.uid).run()
          : await env.DB.prepare(
              "UPDATE tasks SET status = ?1, updated_at = ?2 WHERE id = ?3"
            ).bind(nextStatus, Date.now(), taskId).run();
        if ((res.meta?.changes || 0) === 0) {
          return respond({ ok: false, error: "Task not found" }, 404);
        }
        return respond({ ok: true, id: taskId, status: nextStatus });
      } catch (err) {
        logStructured("error", "d1_tasks_update_failed", { message: err?.message || "d1 error" });
        return respond({ ok: false, error: "Failed to update task" }, 500);
      }
    }

    if (pathname === "/api/audit" && request.method === "GET") {
      if (!env.DB) return respond({ ok: false, error: "D1 database (DB) is not bound" }, 503);
      try {
        await ensureUltraTables(env.DB);
        const userId = firebaseCheck.meta.uid || url.searchParams.get("userId") || "device";
        const rows = await env.DB.prepare(
          "SELECT id, user_id, tool_id, risk_level, status, summary, created_at FROM audit_logs WHERE user_id = ?1 ORDER BY created_at DESC LIMIT 50"
        )
          .bind(userId)
          .all();
        return respond({ ok: true, logs: rows.results || [] });
      } catch (err) {
        logStructured("error", "d1_audit_read_failed", { message: err?.message || "d1 error" });
        return respond({ ok: false, error: "Failed to query audit logs" }, 500);
      }
    }

    if (pathname === "/api/audit" && request.method === "POST") {
      if (!env.DB) return respond({ ok: false, error: "D1 database (DB) is not bound" }, 503);
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400);
      }
      await recordAuditSafe(env, {
        userId: firebaseCheck.meta.uid || "anonymous",
        toolId: String(body.toolId || "tool").slice(0, 64),
        riskLevel: String(body.riskLevel || "LOW").slice(0, 16),
        status: String(body.status || "OK").slice(0, 24),
        summary: "metadata_only"
      });
      return respond({ ok: true }, 201);
    }

    if (pathname === "/api/transcribe" && request.method === "POST") {
      const rate = await checkRateLimit(request, env);
      const rateHeaders = rate.remaining !== null ? { "X-RateLimit-Remaining": String(rate.remaining) } : {};
      if (!rate.allowed) {
        return respond({ ok: false, error: "Rate limit exceeded. Retry in a minute.", limit: rate.limit }, 429, rateHeaders);
      }
      if (!env.AI && !env.GEMINI_API_KEY) {
        return respond({
          ok: false,
          error: "Configure Cloudflare Workers AI [ai] binding or GEMINI_API_KEY for /api/transcribe."
        }, 503, rateHeaders);
      }
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400, rateHeaders);
      }
      const rawB64 = String(body.audioBase64 || "").replace(/^data:[^;]+;base64,/i, "").trim();
      const mimeType = String(body.mimeType || "audio/wav").trim();
      const languageHint = String(body.language || "Auto").slice(0, 40);
      if (!rawB64 || rawB64.length > 6_000_000) {
        return respond({ ok: false, error: "Invalid or oversized audio payload" }, 400, rateHeaders);
      }

      if (env.GEMINI_API_KEY) {
        try {
          const model = env.GEMINI_TRANSCRIBE_MODEL || "gemini-3.5-flash-lite";
          const gUrl = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(env.GEMINI_API_KEY)}`;
          const res = await fetch(gUrl, {
            method: "POST",
            signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS),
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
              contents: [{
                role: "user",
                parts: [
                  { inlineData: { mimeType, data: rawB64 } },
                  {
                    text: `Transcribe verbatim in spoken script (English, Bengali, Hindi, or mixed). Language hint: ${languageHint}. Return JSON only: {"transcript":"...","detectedLanguage":"bn|hi|en|mixed"}`
                  }
                ]
              }],
              generationConfig: { responseMimeType: "application/json", maxOutputTokens: 300 }
            })
          });
          const data = await res.json().catch(() => ({}));
          if (res.ok) {
            const rawText = data?.candidates?.[0]?.content?.parts?.[0]?.text || "{}";
            const parsed = JSON.parse(extractJsonObjectText(rawText));
            return respond({
              ok: true,
              provider: `gemini:${model}`,
              transcript: String(parsed.transcript || "").trim(),
              detectedLanguage: String(parsed.detectedLanguage || "en").trim()
            }, 200, rateHeaders);
          }
          logStructured("warn", "gemini_transcribe_http_error", { status: res.status });
        } catch (err) {
          logStructured("warn", "gemini_transcribe_failed", { message: err?.message || "unknown" });
        }
      }

      if (env.AI) {
        let bytes;
        try {
          const binaryStr = atob(rawB64);
          bytes = new Array(binaryStr.length);
          for (let i = 0; i < binaryStr.length; i++) {
            bytes[i] = binaryStr.charCodeAt(i);
          }
        } catch {
          return respond({ ok: false, error: "Invalid base64 audio payload" }, 400, rateHeaders);
        }
        try {
          const whisperRes = await env.AI.run("@cf/openai/whisper", { audio: bytes });
          const text = String(whisperRes?.text || "").trim();
          const detectedLanguage = /[\u0980-\u09FF]/.test(text) ? "bn" : (/[\u0900-\u097F]/.test(text) ? "hi" : "en");
          return respond({
            ok: true,
            provider: "cloudflare-ai:@cf/openai/whisper",
            transcript: text,
            detectedLanguage
          }, 200, rateHeaders);
        } catch (err) {
          logStructured("warn", "whisper_transcribe_failed", { message: err?.message || "unknown" });
          return respond({
            ok: false,
            error: "Audio transcription failed",
            detail: String(err?.message || "").slice(0, 200)
          }, 502, rateHeaders);
        }
      }

      return respond({ ok: false, error: "Audio transcription unavailable" }, 502, rateHeaders);
    }

    if (pathname === "/api/tts" && request.method === "POST") {
      const rate = await checkRateLimit(request, env);
      const rateHeaders = rate.remaining !== null ? { "X-RateLimit-Remaining": String(rate.remaining) } : {};
      if (!rate.allowed) {
        return respond({ ok: false, errorType: "quota", error: "Rate limit exceeded. Retry in a minute.", limit: rate.limit }, 429, rateHeaders);
      }
      if (!env.GEMINI_API_KEY && !env.OPENAI_API_KEY) {
        return respond({
          ok: false,
          fallback: true,
          errorType: "config",
          error: "Neural TTS requires GEMINI_API_KEY or OPENAI_API_KEY on Worker."
        }, 503, rateHeaders);
      }
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400, rateHeaders);
      }
      const text = String(body.text || "").trim().slice(0, 900);
      if (!text) return respond({ ok: false, error: "Empty TTS text" }, 400, rateHeaders);
      const gender = String(body.gender || "FEMALE").toUpperCase();
      const languageHint = String(body.language || "Auto").slice(0, 40);
      const preferredTtsProvider = String(body.provider || "auto").toLowerCase();

      const tryGeminiTts = preferredTtsProvider !== "openai" && Boolean(env.GEMINI_API_KEY);
      const tryOpenAiTts = preferredTtsProvider !== "gemini" && Boolean(env.OPENAI_API_KEY);
      let lastTtsError = null;

      if (tryGeminiTts) {
        try {
          const candidateTts = typeof env.GEMINI_TTS_MODEL === "string" ? env.GEMINI_TTS_MODEL.trim() : "";
          const primaryTtsModel = isValidGeminiTtsModelId(candidateTts) ? candidateTts : DEFAULT_GEMINI_TTS_MODEL;
          const ttsCandidates = primaryTtsModel === FALLBACK_GEMINI_TTS_MODEL
            ? [primaryTtsModel]
            : [primaryTtsModel, FALLBACK_GEMINI_TTS_MODEL];
          const voiceName = gender === "MALE" ? "Puck" : "Sulafat";

          for (let i = 0; i < ttsCandidates.length; i++) {
            const ttsModel = ttsCandidates[i];
            const gUrl = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(ttsModel)}:generateContent?key=${encodeURIComponent(env.GEMINI_API_KEY)}`;
            const res = await fetch(gUrl, {
              method: "POST",
              signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS),
              headers: { "Content-Type": "application/json" },
              body: JSON.stringify({
                contents: [{
                  role: "user",
                  parts: [{
                    text: `Read aloud in a warm, natural, human conversational voice matching the script/language (${languageHint}): ${text}`
                  }]
                }],
                generationConfig: {
                  responseModalities: ["AUDIO"],
                  speechConfig: {
                    voiceConfig: {
                      prebuiltVoiceConfig: { voiceName }
                    }
                  }
                }
              })
            });
            const data = await res.json().catch(() => ({}));
            if (res.ok) {
              const parts = data?.candidates?.[0]?.content?.parts || [];
              const audioPart = parts.find((p) => p?.inlineData?.data);
              if (audioPart?.inlineData?.data) {
                const inspected = stripWavHeaderAndInspect(
                  audioPart.inlineData.data,
                  audioPart.inlineData.mimeType || "audio/pcm;rate=24000"
                );
                if (inspected) {
                  return respond({
                    ok: true,
                    provider: `gemini:${ttsModel}`,
                    mimeType: inspected.mimeType,
                    encoding: inspected.encoding,
                    channels: inspected.channels,
                    sampleRate: inspected.sampleRate,
                    audioBase64: inspected.audioBase64
                  }, 200, rateHeaders);
                }
              }
              lastTtsError = new ProviderError("gemini-tts", "Gemini TTS returned invalid or empty audio", 502, "server", true);
              break;
            }
            lastTtsError = classifyUpstreamFailure("gemini-tts", res.status, data?.error?.message || `Gemini TTS HTTP ${res.status}`);
            logStructured("warn", "gemini_tts_http_error", { status: res.status, model: ttsModel, errorType: lastTtsError.errorType });
            if (res.status !== 404 || i === ttsCandidates.length - 1) {
              break;
            }
          }
        } catch (err) {
          lastTtsError = classifyUpstreamFailure("gemini-tts", 504, err?.message, err);
          logStructured("warn", "gemini_tts_failed", { message: err?.message || "unknown" });
        }
      }

      if (tryOpenAiTts || (preferredTtsProvider === "gemini" && body.allowFallback === true && env.OPENAI_API_KEY)) {
        try {
          const oaiVoice = gender === "MALE" ? "onyx" : "nova";
          const oaiModel = env.OPENAI_TTS_MODEL || "tts-1";
          const res = await fetch("https://api.openai.com/v1/audio/speech", {
            method: "POST",
            signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS),
            headers: {
              Authorization: `Bearer ${env.OPENAI_API_KEY}`,
              "Content-Type": "application/json"
            },
            body: JSON.stringify({
              model: oaiModel,
              voice: oaiVoice,
              input: text,
              response_format: "pcm"
            })
          });
          if (res.ok) {
            let buf = new Uint8Array(await res.arrayBuffer());
            if (buf.length % 2 !== 0 && buf.length > 1) {
              buf = buf.subarray(0, buf.length - 1);
            }
            if (buf.length >= 4) {
              return respond({
                ok: true,
                provider: `openai:${oaiModel}`,
                mimeType: "audio/pcm",
                encoding: "pcm_s16le",
                channels: 1,
                sampleRate: 24000,
                audioBase64: uint8ArrayToBase64(buf)
              }, 200, rateHeaders);
            }
            lastTtsError = new ProviderError("openai-tts", "OpenAI TTS returned empty PCM audio", 502, "server", true);
          } else {
            const errText = await res.text().catch(() => "");
            lastTtsError = classifyUpstreamFailure("openai-tts", res.status, errText || `OpenAI TTS HTTP ${res.status}`);
            logStructured("warn", "openai_tts_http_error", { status: res.status, errorType: lastTtsError.errorType });
          }
        } catch (err) {
          lastTtsError = classifyUpstreamFailure("openai-tts", 504, err?.message, err);
          logStructured("warn", "openai_tts_failed", { message: err?.message || "unknown" });
        }
      }

      return respond({
        ok: false,
        fallback: true,
        errorType: lastTtsError?.errorType || "server",
        error: lastTtsError?.message || "Neural TTS unavailable"
      }, lastTtsError?.httpStatus || 502, rateHeaders);
    }

    if (pathname === "/api/research" && request.method === "POST") {
      const rate = await checkRateLimit(request, env);
      const rateHeaders = rate.remaining !== null ? { "X-RateLimit-Remaining": String(rate.remaining) } : {};
      if (!rate.allowed) {
        return respond({ ok: false, error: "Rate limit exceeded. Retry in a minute.", limit: rate.limit }, 429, rateHeaders);
      }
      let body;
      try {
        body = await request.json();
      } catch {
        return respond({ ok: false, error: "Invalid JSON body" }, 400, rateHeaders);
      }
      const query = String(body.query || "").trim();
      if (!query) return respond({ ok: false, error: "Research query is empty" }, 400, rateHeaders);
      if (query.length > 600) return respond({ ok: false, error: "Research query too long" }, 413, rateHeaders);

      const mode = String(body.mode || "DEEP").toUpperCase();
      const language = String(body.language || "Auto").slice(0, 40);

      const citations = await gatherVerifiedResearchSources(query, mode);
      const verification = computeResearchVerification(citations);
      const synthesis = await synthesizeResearchReport(env, query, mode, language, citations);
      let researchLogSaved = false;

      if (env.DB) {
        try {
          await ensureUltraTables(env.DB);
          await env.DB.prepare(
            "INSERT INTO research_logs (id, user_id, mode, query_topic, source_count, provider, created_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)"
          )
            .bind(
              crypto.randomUUID(),
              firebaseCheck.meta.uid || "anonymous",
              mode.slice(0, 32),
              query.slice(0, 120),
              citations.length,
              String(synthesis.provider || "gateway").slice(0, 64),
              Date.now()
            )
            .run();
          researchLogSaved = true;
        } catch (err) {
          logStructured("warn", "d1_research_log_failed", { message: err?.message || "d1 error" });
        }
      }

      return respond({
        ok: true,
        provider: synthesis.provider || "ultra-research-gateway",
        mode,
        researchLogSaved,
        executiveSummary: String(synthesis.executiveSummary || "Research completed.").trim(),
        detailedFindings: String(synthesis.detailedFindings || "").trim(),
        contradictions: String(synthesis.contradictions || "").trim(),
        limitations: String(synthesis.limitations || "").trim(),
        recommendations: String(synthesis.recommendations || "").trim(),
        verification,
        citations
      }, 200, rateHeaders);
    }

    // ============================================================
    // AUTONOMOUS EVOLUTION GITHUB PROXY (/api/github/*)
    // All GitHub tokens stay on Worker Secrets (`GITHUB_TOKEN`) or caller runtime header (`X-GitHub-Token`).
    // Never modifies or auto-merges into `main`; proposes isolated `ultra-evo/*` PRs only.
    // ============================================================
    if (pathname.startsWith("/api/github/")) {
      const ghAccess = resolveGitHubRepoAccess(request, env, url);
      if (!ghAccess.allowed) {
        return respond({ ok: false, errorType: "validation", error: ghAccess.error }, 403);
      }
      const { owner, repo, token } = ghAccess;

      if (pathname === "/api/github/status" && request.method === "GET") {
        const ghHeaders = buildGitHubHeaders(token);
        try {
          const [repoRes, branchRes, runsRes] = await Promise.all([
            fetch(`https://api.github.com/repos/${owner}/${repo}`, { headers: ghHeaders, signal: AbortSignal.timeout(9000) }),
            fetch(`https://api.github.com/repos/${owner}/${repo}/commits/main`, { headers: ghHeaders, signal: AbortSignal.timeout(9000) }),
            fetch(`https://api.github.com/repos/${owner}/${repo}/actions/runs?per_page=5`, { headers: ghHeaders, signal: AbortSignal.timeout(9000) })
          ]);
          const repoJson = repoRes.ok ? await repoRes.json().catch(() => ({})) : {};
          const commitJson = branchRes.ok ? await branchRes.json().catch(() => ({})) : {};
          const runsJson = runsRes.ok ? await runsRes.json().catch(() => ({})) : {};
          const recentRuns = Array.isArray(runsJson?.workflow_runs)
            ? runsJson.workflow_runs.slice(0, 5).map((r) => ({
                id: r.id,
                name: r.name,
                status: r.status,
                conclusion: r.conclusion,
                branch: r.head_branch,
                createdAt: r.created_at
              }))
            : [];
          return respond({
            ok: repoRes.ok,
            repository: `${owner}/${repo}`,
            defaultBranch: repoJson?.default_branch || "main",
            writeConfigured: Boolean(token),
            latestCommitSha: commitJson?.sha ? String(commitJson.sha).slice(0, 12) : "",
            latestCommitMessage: commitJson?.commit?.message ? String(commitJson.commit.message).slice(0, 160) : "",
            recentWorkflowRuns: recentRuns,
            httpStatus: repoRes.status
          }, repoRes.ok ? 200 : repoRes.status);
        } catch (err) {
          return respond({
            ok: false,
            repository: `${owner}/${repo}`,
            writeConfigured: Boolean(token),
            error: String(err?.message || "GitHub status check failed").slice(0, 220)
          }, 502);
        }
      }

      if (pathname === "/api/github/read" && request.method === "POST") {
        let body;
        try {
          body = await request.json();
        } catch {
          return respond({ ok: false, error: "Invalid JSON body" }, 400);
        }
        const rawPath = String(body.path || "").trim().replace(/^\/+/, "");
        const ref = String(body.ref || "main").trim().slice(0, 80);
        if (!isSafeRepoPath(rawPath, true)) {
          return respond({ ok: false, errorType: "validation", error: "Unsafe or restricted repository path." }, 422);
        }
        const targetUrl = rawPath
          ? `https://api.github.com/repos/${owner}/${repo}/contents/${rawPath.split("/").map(encodeURIComponent).join("/")}?ref=${encodeURIComponent(ref)}`
          : `https://api.github.com/repos/${owner}/${repo}/contents?ref=${encodeURIComponent(ref)}`;
        try {
          const res = await fetch(targetUrl, { headers: buildGitHubHeaders(token), signal: AbortSignal.timeout(9000) });
          const data = await res.json().catch(() => ({}));
          if (!res.ok) {
            return respond({ ok: false, error: data?.message || `GitHub HTTP ${res.status}` }, res.status);
          }
          if (Array.isArray(data)) {
            return respond({
              ok: true,
              type: "dir",
              path: rawPath,
              entries: data.slice(0, 100).map((e) => ({ name: e.name, path: e.path, type: e.type, size: e.size || 0 }))
            });
          }
          const decoded = data?.encoding === "base64" && data?.content
            ? atob(String(data.content).replace(/\s+/g, "")).slice(0, 64000)
            : "";
          return respond({
            ok: true,
            type: "file",
            path: data?.path || rawPath,
            sha: data?.sha || "",
            size: data?.size || 0,
            content: decoded
          });
        } catch (err) {
          return respond({ ok: false, error: String(err?.message || "GitHub read failed").slice(0, 220) }, 502);
        }
      }

      if (pathname === "/api/github/propose-pr" && request.method === "POST") {
        if (!token) {
          return respond({
            ok: false,
            errorType: "configuration",
            error: "GITHUB_TOKEN secret is not configured on Worker (and no X-GitHub-Token provided). Autonomous PR creation requires a repository token."
          }, 503);
        }
        let body;
        try {
          body = await request.json();
        } catch {
          return respond({ ok: false, error: "Invalid JSON body" }, 400);
        }
        const title = String(body.title || "").trim().slice(0, 140);
        const description = String(body.description || "").trim().slice(0, 3000);
        const branchSlug = String(body.branchSlug || "evolution")
          .toLowerCase()
          .replace(/[^a-z0-9-_]+/g, "-")
          .replace(/^-+|-+$/g, "")
          .slice(0, 40) || "evolution";
        const branchName = `ultra-evo/${branchSlug}-${Date.now().toString(36)}`;
        const changes = Array.isArray(body.changes) ? body.changes.slice(0, 10) : [];
        if (!title || changes.length === 0) {
          return respond({ ok: false, error: "PR title and at least one validated file change are required." }, 400);
        }
        for (const ch of changes) {
          const p = String(ch?.path || "").trim().replace(/^\/+/, "");
          if (!isSafeRepoPath(p, false) || typeof ch?.content !== "string") {
            return respond({ ok: false, errorType: "validation", error: `Invalid or protected change path '${p}'.` }, 422);
          }
        }

        const ghHeaders = buildGitHubHeaders(token, { "Content-Type": "application/json" });
        try {
          const mainRefRes = await fetch(`https://api.github.com/repos/${owner}/${repo}/git/ref/heads/main`, {
            headers: ghHeaders,
            signal: AbortSignal.timeout(9000)
          });
          if (!mainRefRes.ok) {
            return respond({ ok: false, error: `Failed to resolve main ref (HTTP ${mainRefRes.status})` }, mainRefRes.status);
          }
          const mainRefJson = await mainRefRes.json();
          const baseSha = mainRefJson?.object?.sha;
          if (!baseSha) {
            return respond({ ok: false, error: "Unable to read main branch HEAD SHA." }, 502);
          }

          const createRefRes = await fetch(`https://api.github.com/repos/${owner}/${repo}/git/refs`, {
            method: "POST",
            headers: ghHeaders,
            signal: AbortSignal.timeout(9000),
            body: JSON.stringify({ ref: `refs/heads/${branchName}`, sha: baseSha })
          });
          if (!createRefRes.ok) {
            const errJson = await createRefRes.json().catch(() => ({}));
            return respond({ ok: false, error: errJson?.message || `Failed to create branch ${branchName}` }, createRefRes.status);
          }

          for (const ch of changes) {
            const p = String(ch.path).trim().replace(/^\/+/, "");
            const existingRes = await fetch(
              `https://api.github.com/repos/${owner}/${repo}/contents/${p.split("/").map(encodeURIComponent).join("/")}?ref=${encodeURIComponent(branchName)}`,
              { headers: ghHeaders, signal: AbortSignal.timeout(9000) }
            );
            const existingJson = existingRes.ok ? await existingRes.json().catch(() => ({})) : {};
            const putPayload = {
              message: String(ch.message || `chore(ultra-evo): ${title}`).slice(0, 140),
              content: utf8ToBase64(ch.content),
              branch: branchName,
              ...(existingJson?.sha ? { sha: existingJson.sha } : {})
            };
            const putRes = await fetch(
              `https://api.github.com/repos/${owner}/${repo}/contents/${p.split("/").map(encodeURIComponent).join("/")}`,
              {
                method: "PUT",
                headers: ghHeaders,
                signal: AbortSignal.timeout(12000),
                body: JSON.stringify(putPayload)
              }
            );
            if (!putRes.ok) {
              const errPut = await putRes.json().catch(() => ({}));
              return respond({ ok: false, error: errPut?.message || `Failed to commit '${p}' on branch ${branchName}` }, putRes.status);
            }
          }

          const prRes = await fetch(`https://api.github.com/repos/${owner}/${repo}/pulls`, {
            method: "POST",
            headers: ghHeaders,
            signal: AbortSignal.timeout(12000),
            body: JSON.stringify({
              title: `[ULTRA Evolution] ${title}`,
              head: branchName,
              base: "main",
              draft: true,
              body: `${description || "Autonomous improvement proposal generated by ULTRA Evolution Brain."}\n\n---\n*Safety Policy: Opened as Draft PR against \`main\`. Never auto-merged without CI verification and human approval.*`
            })
          });
          const prJson = await prRes.json().catch(() => ({}));
          if (!prRes.ok) {
            return respond({ ok: false, branch: branchName, error: prJson?.message || `Failed to open PR (HTTP ${prRes.status})` }, prRes.status);
          }

          return respond({
            ok: true,
            repository: `${owner}/${repo}`,
            branch: branchName,
            prNumber: prJson.number,
            prUrl: prJson.html_url,
            draft: Boolean(prJson.draft),
            autoMerged: false
          }, 201);
        } catch (err) {
          return respond({ ok: false, error: String(err?.message || "GitHub PR proposal failed").slice(0, 220) }, 502);
        }
      }

      return respond({ ok: false, error: "Unsupported /api/github route" }, 404);
    }

    return respond({ ok: false, error: "Not found" }, 404);
  }
};

function resolveGitHubRepoAccess(request, env, url) {
  const allowedList = String(env?.GITHUB_ALLOWED_REPOS || "apumsw1/ULTRA-AI")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  const requestedRepo = String(url.searchParams.get("repo") || allowedList[0] || "apumsw1/ULTRA-AI").trim();
  if (!allowedList.includes(requestedRepo) || !/^[a-zA-Z0-9_.-]+\/[a-zA-Z0-9_.-]+$/.test(requestedRepo)) {
    return { allowed: false, error: `Repository '${requestedRepo}' is not in GITHUB_ALLOWED_REPOS allowlist.` };
  }
  const [owner, repo] = requestedRepo.split("/");
  const headerToken = String(request.headers.get("X-GitHub-Token") || "").trim();
  const envToken = typeof env?.GITHUB_TOKEN === "string" ? env.GITHUB_TOKEN.trim() : "";
  return { allowed: true, owner, repo, token: headerToken || envToken };
}

function buildGitHubHeaders(token, extra = {}) {
  const headers = {
    Accept: "application/vnd.github+json",
    "User-Agent": "ULTRA-AI-Evolution-Agent/3.2",
    "X-GitHub-Api-Version": "2022-11-28",
    ...extra
  };
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  return headers;
}

function isSafeRepoPath(path, allowEmpty) {
  if (!path) return Boolean(allowEmpty);
  if (path.length > 240 || path.includes("..") || path.startsWith("/") || path.includes("\\")) return false;
  const lower = path.toLowerCase();
  const forbiddenFragments = [".env", "keystore", ".jks", "google-services.json", ".git/", "secrets", "private_key"];
  return !forbiddenFragments.some((frag) => lower.includes(frag));
}

function utf8ToBase64(text) {
  const bytes = new TextEncoder().encode(String(text || ""));
  return uint8ArrayToBase64(bytes);
}

function base64ToUtf8(b64) {
  try {
    const bin = atob(String(b64 || ""));
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) {
      bytes[i] = bin.charCodeAt(i);
    }
    return new TextDecoder("utf-8", { fatal: false }).decode(bytes);
  } catch {
    return "";
  }
}

