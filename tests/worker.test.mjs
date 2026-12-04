import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { DatabaseSync } from "node:sqlite";
import worker from "../src/index.js";

const TEST_FIREBASE_PROJECT_ID = "gen-lang-client-0969619410";
const FIREBASE_JWKS_URL = "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";

function toBase64Url(input) {
  const bytes = typeof input === "string"
    ? new TextEncoder().encode(input)
    : (input instanceof Uint8Array ? input : new Uint8Array(input));
  let bin = "";
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

async function createTestRsaJwksFixture(kid = "test-kid-1") {
  const keyPair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-256"
    },
    true,
    ["sign", "verify"]
  );
  const publicJwk = await crypto.subtle.exportKey("jwk", keyPair.publicKey);
  const jwkWithKid = { ...publicJwk, kid, alg: "RS256", use: "sig" };

  async function signFirebaseJwt(sub, overrides = {}) {
    const nowSec = Math.floor(Date.now() / 1000);
    const header = { alg: "RS256", typ: "JWT", kid };
    const payload = {
      iss: `https://securetoken.google.com/${TEST_FIREBASE_PROJECT_ID}`,
      aud: TEST_FIREBASE_PROJECT_ID,
      auth_time: nowSec - 60,
      user_id: sub,
      sub,
      iat: nowSec - 60,
      exp: nowSec + 3600,
      ...overrides
    };
    const encodedHeader = toBase64Url(JSON.stringify(header));
    const encodedPayload = toBase64Url(JSON.stringify(payload));
    const signingInput = new TextEncoder().encode(`${encodedHeader}.${encodedPayload}`);
    const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", keyPair.privateKey, signingInput);
    return `${encodedHeader}.${encodedPayload}.${toBase64Url(sig)}`;
  }

  return {
    jwksResponse: () => new Response(JSON.stringify({ keys: [jwkWithKid] }), {
      status: 200,
      headers: { "Content-Type": "application/json" }
    }),
    signFirebaseJwt
  };
}

function makeBaseEnv(overrides = {}) {
  return {
    ULTRA_AUTH_TOKEN: "test-secret-token-123",
    DEV_ALLOW_UNAUTHENTICATED: "false",
    DEFAULT_PROVIDER: "auto",
    FIREBASE_PROJECT_ID: TEST_FIREBASE_PROJECT_ID,
    GEMINI_MODEL: "gemini-3.8-flash",
    GEMINI_TTS_MODEL: "gemini-3.8-flash-tts",
    OPENAI_MODEL: "gpt-4o-mini",
    OPENAI_TTS_MODEL: "tts-1",
    CF_AI_MODEL: "@cf/meta/llama-3.1-8b-instruct",
    ...overrides
  };
}

function makeFakeD1() {
  const memoryRows = [];
  const automationRows = [];
  const auditRows = [];
  const researchRows = [];
  const taskRows = [];
  return {
    memoryRows,
    automationRows,
    auditRows,
    researchRows,
    taskRows,
    prepare(sql) {
      let bindings = [];
      return {
        bind(...args) {
          bindings = args;
          return this;
        },
        async first() {
          if (sql.includes("SELECT user_id FROM memory_snapshots WHERE id = ?1")) {
            const row = memoryRows.find((r) => r.id === bindings[0]);
            return row ? { user_id: row.user_id } : null;
          }
          return null;
        },
        async run() {
          if (sql.includes("INSERT INTO audit_logs")) {
            auditRows.push({
              id: bindings[0],
              user_id: bindings[1],
              tool_id: bindings[2],
              risk_level: bindings[3],
              status: bindings[4],
              summary: bindings[5],
              created_at: bindings[6]
            });
            return { meta: { changes: 1 } };
          }
          if (sql.includes("INSERT INTO research_logs")) {
            researchRows.push({
              id: bindings[0],
              user_id: bindings[1],
              mode: bindings[2],
              query_topic: bindings[3],
              source_count: bindings[4],
              provider: bindings[5],
              created_at: bindings[6]
            });
            return { meta: { changes: 1 } };
          }
          if (sql.includes("INSERT INTO tasks")) {
            taskRows.push({
              id: bindings[0],
              user_id: bindings[1],
              title: bindings[2],
              status: bindings[3],
              tool_id: bindings[4],
              payload_json: bindings[5],
              created_at: bindings[6],
              updated_at: bindings[7]
            });
            return { meta: { changes: 1 } };
          }
          if (sql.includes("INSERT INTO memory_snapshots")) {
            const idx = memoryRows.findIndex((r) => r.id === bindings[0]);
            if (idx >= 0 && memoryRows[idx].user_id !== bindings[1]) {
              return { meta: { changes: 0 } };
            }
            const row = {
              id: bindings[0],
              user_id: bindings[1],
              category: bindings[2],
              title: bindings[3],
              content_redacted: bindings[4],
              expires_at: bindings[5],
              updated_at: bindings[6]
            };
            if (idx >= 0) memoryRows[idx] = row;
            else memoryRows.unshift(row);
            return { meta: { changes: 1 } };
          }
          if (sql.includes("DELETE FROM memory_snapshots")) {
            const before = memoryRows.length;
            if (sql.includes("WHERE id = ?1")) {
              const idx = memoryRows.findIndex((r) => r.id === bindings[0] && r.user_id === bindings[1]);
              if (idx >= 0) memoryRows.splice(idx, 1);
            } else if (sql.includes("title LIKE ?2")) {
              const likeRaw = String(bindings[1] || "").replace(/%/g, "").toLowerCase();
              for (let i = memoryRows.length - 1; i >= 0; i--) {
                const r = memoryRows[i];
                if (
                  r.user_id === bindings[0] &&
                  (r.title.toLowerCase().includes(likeRaw) || r.content_redacted.toLowerCase().includes(likeRaw))
                ) {
                  memoryRows.splice(i, 1);
                }
              }
            } else {
              for (let i = memoryRows.length - 1; i >= 0; i--) {
                if (memoryRows[i].user_id === bindings[0]) memoryRows.splice(i, 1);
              }
            }
            return { meta: { changes: before - memoryRows.length } };
          }
          if (sql.includes("INSERT INTO automation_rules")) {
            automationRows.unshift({
              id: bindings[0],
              user_id: bindings[1],
              name: bindings[2],
              description: bindings[3],
              trigger_type: bindings[4],
              action_tool: bindings[5],
              action_args_json: bindings[6],
              enabled: bindings[7],
              updated_at: bindings[8]
            });
            return { meta: { changes: 1 } };
          }
          if (sql.includes("UPDATE automation_rules")) {
            const row = automationRows.find((r) => r.id === bindings[2] && r.user_id === bindings[3]);
            if (!row) return { meta: { changes: 0 } };
            row.enabled = bindings[0];
            row.updated_at = bindings[1];
            return { meta: { changes: 1 } };
          }
          if (sql.includes("DELETE FROM automation_rules")) {
            const idx = automationRows.findIndex((r) => r.id === bindings[0] && r.user_id === bindings[1]);
            if (idx >= 0) {
              automationRows.splice(idx, 1);
              return { meta: { changes: 1 } };
            }
            return { meta: { changes: 0 } };
          }
          return { meta: { changes: 0 } };
        },
        async all() {
          if (sql.includes("FROM memory_snapshots")) {
            const userId = bindings[0];
            const nowMs = Number(bindings[1] || Date.now());
            const hasLike = bindings.length >= 3;
            const likeRaw = hasLike ? String(bindings[2] || "%%").replace(/%/g, "").toLowerCase() : "";
            const results = memoryRows.filter((r) => {
              if (r.user_id !== userId) return false;
              if (r.expires_at && r.expires_at !== 0 && r.expires_at <= nowMs) return false;
              if (!likeRaw) return true;
              return (
                r.title.toLowerCase().includes(likeRaw) ||
                r.content_redacted.toLowerCase().includes(likeRaw) ||
                r.category.toLowerCase().includes(likeRaw)
              );
            });
            return { results };
          }
          if (sql.includes("FROM automation_rules")) {
            return { results: automationRows.filter((r) => r.user_id === bindings[0]) };
          }
          return { results: [] };
        }
      };
    }
  };
}

function buildSampleWavBytes(pcmPayloadBytes = 32, sampleRate = 24000) {
  const buf = new ArrayBuffer(44 + pcmPayloadBytes);
  const view = new DataView(buf);
  const bytes = new Uint8Array(buf);
  bytes.set([0x52, 0x49, 0x46, 0x46], 0); // RIFF
  view.setUint32(4, 36 + pcmPayloadBytes, true);
  bytes.set([0x57, 0x41, 0x56, 0x45], 8); // WAVE
  bytes.set([0x66, 0x6d, 0x74, 0x20], 12); // fmt
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  bytes.set([0x64, 0x61, 0x74, 0x61], 36); // data
  view.setUint32(40, pcmPayloadBytes, true);
  for (let i = 0; i < pcmPayloadBytes; i++) {
    bytes[44 + i] = (i % 120) + 1;
  }
  return btoa(String.fromCharCode(...bytes));
}

test("GET / and GET /health report version 3.2.0, availableProviders, zero secrets, and cloudMemoryReady status", async () => {
  const env = makeBaseEnv({
    AI: { run: async () => ({ response: "{}" }) },
    DB: makeFakeD1(),
    GEMINI_API_KEY: "gem-test-secret",
    OPENAI_API_KEY: "oai-test-secret"
  });

  const rootRes = await worker.fetch(new Request("https://ultra-ai-voice.ultraloader.workers.dev/"), env);
  assert.equal(rootRes.status, 200);
  const rootJson = await rootRes.json();
  assert.equal(rootJson.ok, true);
  assert.equal(rootJson.service, "ultra-ai-voice");
  assert.equal(rootJson.version, "3.2.0");
  assert.equal(rootJson.ttsModel, "gemini-3.8-flash-tts");
  assert.equal(rootJson.toolCount, 24);
  assert.equal(rootJson.workersAiConfigured, true);
  assert.equal(rootJson.geminiConfigured, true);
  assert.equal(rootJson.openaiConfigured, true);
  assert.equal(rootJson.d1Configured, true);
  assert.equal(rootJson.firebaseProjectConfigured, true);
  assert.equal(rootJson.cloudMemoryReady, true);
  assert.deepEqual(rootJson.availableProviders, ["gemini", "openai", "workers_ai"]);

  const healthRes = await worker.fetch(new Request("https://ultra-ai-voice.ultraloader.workers.dev/health"), env);
  assert.equal(healthRes.status, 200);
  const healthRaw = await healthRes.text();
  const healthJson = JSON.parse(healthRaw);
  assert.equal(healthJson.status, "online");
  assert.equal(healthJson.authConfigured, true);
  assert.equal(healthJson.cloudMemoryReady, true);
  assert.ok(!healthRaw.includes("test-secret-token-123"));
  assert.ok(!healthRaw.includes("gem-test-secret"));
  assert.ok(!healthRaw.includes("oai-test-secret"));
});

test("OPTIONS CORS preflight succeeds and rejects query-param auth tokens", async () => {
  const env = makeBaseEnv();
  const optRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", { method: "OPTIONS" }),
    env
  );
  assert.equal(optRes.status, 204);
  assert.ok(optRes.headers.get("Access-Control-Allow-Origin"));

  const qRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/status?token=secret"),
    env
  );
  assert.equal(qRes.status, 400);

  const unauthRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/status"),
    env
  );
  assert.equal(unauthRes.status, 401);
});

test("GET /api/status returns authenticated capability matrix", async () => {
  const env = makeBaseEnv({ DB: makeFakeD1(), GEMINI_API_KEY: "gem-test" });
  const res = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/status", {
      headers: { Authorization: "Bearer test-secret-token-123" }
    }),
    env
  );
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.authVerified, true);
  assert.equal(json.authMode, "bearer");
  assert.deepEqual(json.availableProviders, ["gemini"]);
  assert.equal(json.models.geminiTts, "gemini-3.8-flash-tts");
  assert.equal(json.bindings.d1Database, true);
  assert.equal(json.bindings.firebaseProjectConfigured, true);
  assert.equal(json.bindings.cloudMemoryReady, true);
  assert.ok(json.endpoints.includes("/api/memory"));
  assert.ok(json.endpoints.includes("/api/awareness"));
  assert.ok(json.endpoints.includes("/api/automation"));
  assert.ok(json.endpoints.includes("/api/execute"));
});

test("Authentication matrix enforces 200 valid, 401 missing/invalid, and 503 missing ULTRA_AUTH_TOKEN on production", async () => {
  const prodEnv = makeBaseEnv({
    AI: { run: async () => ({ response: '{"reply":"Authorized"}' }) }
  });

  // 1. Missing Bearer token -> 401
  const missingTokenRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ message: "Hello" })
    }),
    prodEnv
  );
  assert.equal(missingTokenRes.status, 401);
  const missingJson = await missingTokenRes.json();
  assert.equal(missingJson.errorType, "auth");

  // 2. Invalid Bearer token -> 401
  const wrongTokenRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
      method: "POST",
      headers: {
        Authorization: "Bearer wrong-token-999",
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ message: "Hello" })
    }),
    prodEnv
  );
  assert.equal(wrongTokenRes.status, 401);
  const wrongJson = await wrongTokenRes.json();
  assert.equal(wrongJson.errorType, "auth");
  assert.ok(wrongJson.error.includes("Invalid Bearer"));

  // 3. Missing Worker ULTRA_AUTH_TOKEN secret -> 503 even if DEV_ALLOW_UNAUTHENTICATED=true on workers.dev
  const noSecretProdEnv = makeBaseEnv({
    ULTRA_AUTH_TOKEN: "",
    DEV_ALLOW_UNAUTHENTICATED: "true"
  });
  const missingSecretRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/status"),
    noSecretProdEnv
  );
  assert.equal(missingSecretRes.status, 503);
  const missingSecretJson = await missingSecretRes.json();
  assert.equal(missingSecretJson.errorType, "auth");

  // 4. Localhost dev bypass works ONLY on localhost when DEV_ALLOW_UNAUTHENTICATED=true
  const localDevRes = await worker.fetch(
    new Request("http://localhost:8787/api/status"),
    noSecretProdEnv
  );
  assert.equal(localDevRes.status, 200);
  const localDevJson = await localDevRes.json();
  assert.equal(localDevJson.authMode, "dev_unauthenticated");

  // 5. Valid Bearer token -> 200
  const validRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
      method: "POST",
      headers: {
        Authorization: "Bearer test-secret-token-123",
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ provider: "cloudflare", message: "Hello" })
    }),
    prodEnv
  );
  assert.equal(validRes.status, 200);
  const validJson = await validRes.json();
  assert.equal(validJson.ok, true);
});

test("POST /api/voice honors explicit provider, deduplicates trailing history, and classifies upstream auth/quota errors", async () => {
  const realFetch = globalThis.fetch;
  try {
    let seenUrl = "";
    let seenOpenAiBody = null;
    globalThis.fetch = async (url, init) => {
      seenUrl = String(url);
      if (seenUrl.includes("api.openai.com/v1/responses")) {
        seenOpenAiBody = JSON.parse(init.body);
        return new Response(
          JSON.stringify({
            output_text: JSON.stringify({
              thoughtSummary: "Responded via OpenAI",
              reply: "OpenAI active!",
              nextActionNeeded: false,
              toolCalls: []
            })
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response(
        JSON.stringify({ error: { message: "API key not valid" } }),
        { status: 401, headers: { "Content-Type": "application/json" } }
      );
    };

    const env = makeBaseEnv({
      GEMINI_API_KEY: "bad-gem",
      OPENAI_API_KEY: "good-oai",
      AI: { run: async () => ({ response: '{"reply":"CF reply"}' }) }
    });

    // 1. Explicit OpenAI selection must NOT hit Gemini and should deduplicate trailing user message
    const oaiRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          provider: "openai",
          message: "Hello Ultra",
          history: [
            { role: "assistant", content: "Hi!" },
            { role: "user", content: "Hello Ultra" }
          ]
        })
      }),
      env
    );
    assert.equal(oaiRes.status, 200);
    const oaiJson = await oaiRes.json();
    assert.equal(oaiJson.usedProvider, "openai");
    assert.equal(oaiJson.reply, "OpenAI active!");
    assert.equal(seenOpenAiBody.input.length, 2); // 1 prior assistant + 1 user (deduped!)

    // 2. Explicit Gemini with invalid key returns structured errorType=auth without falling back
    const gemErrRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ provider: "gemini", message: "Test" })
      }),
      env
    );
    assert.equal(gemErrRes.status, 401);
    const gemErrJson = await gemErrRes.json();
    assert.equal(gemErrJson.errorType, "auth");
    assert.deepEqual(gemErrJson.attemptedProviders, ["gemini"]);

    // 3. Explicit Cloudflare Workers AI executes Workers AI without calling OpenAI/Gemini
    const cfRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ provider: "cloudflare", message: "Status?" })
      }),
      env
    );
    assert.equal(cfRes.status, 200);
    const cfJson = await cfRes.json();
    assert.equal(cfJson.usedProvider, "workersai");
    assert.equal(cfJson.reply, "CF reply");

    // 4. Malformed JSON returns 400 validation error
    const badJsonRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: "{bad"
      }),
      env
    );
    assert.equal(badJsonRes.status, 400);
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("POST /api/tts uses gemini-3.8-flash-tts, strips RIFF WAV headers cleanly, and falls back to OpenAI PCM", async () => {
  const realFetch = globalThis.fetch;
  try {
    let requestedGeminiUrl = "";
    const wavB64 = buildSampleWavBytes(24, 24000);

    globalThis.fetch = async (url) => {
      requestedGeminiUrl = String(url);
      if (requestedGeminiUrl.includes("gemini-3.8-flash-tts")) {
        return new Response(
          JSON.stringify({
            candidates: [{
              content: {
                parts: [{ inlineData: { mimeType: "audio/wav;rate=24000", data: wavB64 } }]
              }
            }]
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (String(url).includes("api.openai.com/v1/audio/speech")) {
        return new Response(new Uint8Array([1, 2, 3, 4, 5, 6]), { status: 200 });
      }
      return new Response("Not found", { status: 404 });
    };

    const env = makeBaseEnv({ GEMINI_API_KEY: "gem-tts", OPENAI_API_KEY: "oai-tts" });
    const ttsRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/tts", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ text: "Hello from Ultra!", gender: "FEMALE", language: "Auto" })
      }),
      env
    );
    assert.equal(ttsRes.status, 200);
    assert.ok(requestedGeminiUrl.includes("gemini-3.8-flash-tts:generateContent"));
    const ttsJson = await ttsRes.json();
    assert.equal(ttsJson.provider, "gemini:gemini-3.8-flash-tts");
    assert.equal(ttsJson.mimeType, "audio/pcm");
    assert.equal(ttsJson.sampleRate, 24000);
    const decoded = atob(ttsJson.audioBase64);
    assert.equal(decoded.length, 24);
    assert.notEqual(decoded.slice(0, 4), "RIFF");

    // Force OpenAI TTS path
    const oaiTtsRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/tts", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ text: "OpenAI voice check", provider: "openai", gender: "MALE" })
      }),
      env
    );
    assert.equal(oaiTtsRes.status, 200);
    const oaiTtsJson = await oaiTtsRes.json();
    assert.equal(oaiTtsJson.provider, "openai:tts-1");
    assert.equal(oaiTtsJson.mimeType, "audio/pcm");
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("POST /api/memory enforces Firebase Auth UID isolation, cross-user ownership lock, PrivacyGuard, and encryption metadata", async () => {
  const realFetch = globalThis.fetch;
  const fixture = await createTestRsaJwksFixture();
  try {
    globalThis.fetch = async (url) => {
      if (String(url) === FIREBASE_JWKS_URL) {
        return fixture.jwksResponse();
      }
      return new Response("Not found", { status: 404 });
    };

    const db = makeFakeD1();
    const env = makeBaseEnv({ DB: db });
    const baseHeaders = {
      Authorization: "Bearer test-secret-token-123",
      "Content-Type": "application/json"
    };

    // 1. Missing FIREBASE_PROJECT_ID -> 503
    const noProjectRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: baseHeaders,
        body: JSON.stringify({ operation: "list" })
      }),
      makeBaseEnv({ DB: db, FIREBASE_PROJECT_ID: "" })
    );
    assert.equal(noProjectRes.status, 503);

    // 2. Missing X-Firebase-Auth -> 401
    const noFbRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: baseHeaders,
        body: JSON.stringify({ operation: "list" })
      }),
      env
    );
    assert.equal(noFbRes.status, 401);

    // 3. Expired / wrong issuer / wrong audience / invalid sig Firebase JWT -> 401
    const expiredJwt = await fixture.signFirebaseJwt("uid-alice", { exp: Math.floor(Date.now() / 1000) - 60 });
    const wrongIssJwt = await fixture.signFirebaseJwt("uid-alice", { iss: "https://evil.example.com" });
    const wrongAudJwt = await fixture.signFirebaseJwt("uid-alice", { aud: "other-project" });
    const goodAliceJwt = await fixture.signFirebaseJwt("uid-alice");
    const tamperedJwt = goodAliceJwt.slice(0, -4) + "AAAA";
    for (const badToken of [expiredJwt, wrongIssJwt, wrongAudJwt, tamperedJwt]) {
      const badRes = await worker.fetch(
        new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
          method: "POST",
          headers: { ...baseHeaders, "X-Firebase-Auth": badToken },
          body: JSON.stringify({ operation: "list" })
        }),
        env
      );
      assert.equal(badRes.status, 401);
    }

    const aliceHeaders = { ...baseHeaders, "X-Firebase-Auth": goodAliceJwt };
    const goodBobJwt = await fixture.signFirebaseJwt("uid-bob");
    const bobHeaders = { ...baseHeaders, "X-Firebase-Auth": goodBobJwt };

    // 4. PrivacyGuard blocks OTP/secrets even for authenticated Firebase user
    const piiRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: aliceHeaders,
        body: JSON.stringify({ operation: "save", title: "Login", content: "My OTP is 492817" })
      }),
      env
    );
    assert.equal(piiRes.status, 422);

    // 5. Alice saves memory (forged body.userId = "uid-bob" must be ignored)
    const saveRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: aliceHeaders,
        body: JSON.stringify({
          operation: "save",
          id: "mem_alice_coffee",
          userId: "uid-bob",
          title: "Coffee",
          content: "Prefers black coffee"
        })
      }),
      env
    );
    assert.equal(saveRes.status, 201);
    const saveJson = await saveRes.json();
    assert.equal(saveJson.encrypted, false);
    assert.equal(db.memoryRows[0].user_id, "uid-alice");

    // 6. Encrypted ENCv1 payload persists and reports encrypted: true
    const encSaveRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: aliceHeaders,
        body: JSON.stringify({
          operation: "save",
          id: "mem_alice_enc",
          title: "Project",
          content: "ENCv1:AbCdEfGhIjKlMnOpQrStUvWxYz123456==",
          encrypted: true
        })
      }),
      env
    );
    assert.equal(encSaveRes.status, 201);
    const encSaveJson = await encSaveRes.json();
    assert.equal(encSaveJson.encrypted, true);

    // 7. Alice searches her memories
    const aliceSearch = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: aliceHeaders,
        body: JSON.stringify({ operation: "search", query: "coffee" })
      }),
      env
    );
    const aliceSearchJson = await aliceSearch.json();
    assert.equal(aliceSearchJson.memories.length, 1);

    // 8. Bob cannot see Alice's memories, cannot overwrite Alice's ID (403), and cannot delete Alice's row
    const bobList = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: bobHeaders,
        body: JSON.stringify({ operation: "list" })
      }),
      env
    );
    const bobListJson = await bobList.json();
    assert.equal(bobListJson.memories.length, 0);

    const bobOverwrite = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: bobHeaders,
        body: JSON.stringify({
          operation: "save",
          id: "mem_alice_coffee",
          title: "Hijacked",
          content: "Tampered"
        })
      }),
      env
    );
    assert.equal(bobOverwrite.status, 403);

    const bobDelete = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: bobHeaders,
        body: JSON.stringify({ operation: "delete", id: "mem_alice_coffee" })
      }),
      env
    );
    const bobDeleteJson = await bobDelete.json();
    assert.equal(bobDeleteJson.deleted, 0);
    assert.equal(db.memoryRows.length, 2);

    // 9. Alice deletes one item and clears the rest
    const aliceDelete = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: aliceHeaders,
        body: JSON.stringify({ operation: "delete", id: "mem_alice_coffee" })
      }),
      env
    );
    const aliceDeleteJson = await aliceDelete.json();
    assert.equal(aliceDeleteJson.deleted, 1);

    const aliceClear = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: aliceHeaders,
        body: JSON.stringify({ operation: "clear" })
      }),
      env
    );
    const aliceClearJson = await aliceClear.json();
    assert.equal(aliceClearJson.deleted, 1);
    assert.equal(db.memoryRows.length, 0);
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("POST /api/awareness, /api/automation (UID-scoped), and /api/execute enforce validation and risk gates", async () => {
  const realFetch = globalThis.fetch;
  const fixture = await createTestRsaJwksFixture();
  try {
    globalThis.fetch = async (url) => {
      if (String(url) === FIREBASE_JWKS_URL) return fixture.jwksResponse();
      return new Response("Not found", { status: 404 });
    };
    const aliceJwt = await fixture.signFirebaseJwt("uid-alice");
    const bobJwt = await fixture.signFirebaseJwt("uid-bob");
    const db = makeFakeD1();
    const env = makeBaseEnv({ DB: db });
    const headers = {
      Authorization: "Bearer test-secret-token-123",
      "X-Firebase-Auth": aliceJwt,
      "Content-Type": "application/json"
    };

    // Awareness recommendation on low battery
    const awareRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/awareness", {
        method: "POST",
        headers,
        body: JSON.stringify({ batteryPercent: 12, charging: false, online: true, networkType: "wifi" })
      }),
      env
    );
    assert.equal(awareRes.status, 200);
    const awareJson = await awareRes.json();
    assert.ok(awareJson.recommendations.some((r) => r.includes("Battery is low")));

    // Automation CRUD scoped to verified Firebase UID
    const autoAdd = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/automation", {
        method: "POST",
        headers,
        body: JSON.stringify({ operation: "add", name: "Morning YouTube", actionTool: "open_app" })
      }),
      env
    );
    assert.equal(autoAdd.status, 201);
    const autoAddJson = await autoAdd.json();

    const bobAutoList = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/automation", {
        method: "POST",
        headers: { ...headers, "X-Firebase-Auth": bobJwt },
        body: JSON.stringify({ operation: "list" })
      }),
      env
    );
    assert.equal((await bobAutoList.json()).rules.length, 0);

    const aliceToggle = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/automation", {
        method: "POST",
        headers,
        body: JSON.stringify({ operation: "toggle", id: autoAddJson.id, enabled: false })
      }),
      env
    );
    assert.equal(aliceToggle.status, 200);

    const aliceDel = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/automation", {
        method: "POST",
        headers,
        body: JSON.stringify({ operation: "delete", id: autoAddJson.id })
      }),
      env
    );
    assert.equal((await aliceDel.json()).deleted, 1);

    // Execute validation + HIGH risk confirmation gate
    const highRiskUnconfirmed = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/execute", {
        method: "POST",
        headers,
        body: JSON.stringify({ toolId: "make_phone_call", args: { target: "Mom" }, confirmed: false })
      }),
      env
    );
    assert.equal(highRiskUnconfirmed.status, 403);
    const gateJson = await highRiskUnconfirmed.json();
    assert.equal(gateJson.requiresConfirmation, true);

    const lowRiskOk = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/execute", {
        method: "POST",
        headers,
        body: JSON.stringify({ toolId: "open_app", args: { appName: "YouTube" } })
      }),
      env
    );
    assert.equal(lowRiskOk.status, 200);
    const execJson = await lowRiskOk.json();
    assert.equal(execJson.validated, true);
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("POST /api/research verifies citations and accurately reports researchLogSaved based on D1 binding", async () => {
  const realFetch = globalThis.fetch;
  try {
    globalThis.fetch = async (url) => {
      const u = String(url);
      if (u.includes("en.wikipedia.org")) {
        return new Response(
          JSON.stringify({
            query: {
              search: [{ title: "Solid-state battery", snippet: "Uses solid electrodes and solid electrolytes." }]
            }
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (u.includes("api.duckduckgo.com")) {
        return new Response(JSON.stringify({ AbstractText: "", RelatedTopics: [] }), { status: 200 });
      }
      if (u.includes("generativelanguage.googleapis.com")) {
        return new Response(
          JSON.stringify({
            candidates: [{
              content: {
                parts: [{
                  text: JSON.stringify({
                    executiveSummary: "Solid-state batteries replace liquid electrolytes.",
                    detailedFindings: "Higher theoretical energy density.",
                    contradictions: "Manufacturing cost remains debated.",
                    limitations: "Commercial scale-up is ongoing.",
                    recommendations: "Monitor automotive validation."
                  })
                }]
              }
            }]
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response("Not found", { status: 404 });
    };

    const db = makeFakeD1();
    const withDbRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/research", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ query: "Solid-state battery", mode: "DEEP" })
      }),
      makeBaseEnv({ DB: db, GEMINI_API_KEY: "gem-research" })
    );
    assert.equal(withDbRes.status, 200);
    const withDbJson = await withDbRes.json();
    assert.equal(withDbJson.researchLogSaved, true);
    assert.equal(db.researchRows.length, 1);
    assert.equal(withDbJson.citations.length, 1);
    assert.ok(withDbJson.citations[0].url.startsWith("https://en.wikipedia.org/wiki/"));

    const withoutDbRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/research", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ query: "Solid-state battery", mode: "DEEP" })
      }),
      makeBaseEnv({ GEMINI_API_KEY: "gem-research" })
    );
    const withoutDbJson = await withoutDbRes.json();
    assert.equal(withoutDbJson.researchLogSaved, false);
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("ULTRA_KV per-IP rate limiting returns X-RateLimit-Remaining and 429 when limit exceeded", async () => {
  const kvStore = new Map();
  const fakeKv = {
    async get(k) {
      return kvStore.has(k) ? kvStore.get(k) : null;
    },
    async put(k, v) {
      kvStore.set(k, v);
    }
  };
  const env = makeBaseEnv({
    ULTRA_KV: fakeKv,
    RATE_LIMIT_PER_MIN: "5",
    AI: { run: async () => ({ response: '{"reply":"Rate ok"}' }) }
  });

  for (let i = 0; i < 5; i++) {
    const res = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "CF-Connecting-IP": "203.0.113.42",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ provider: "cloudflare", message: "Ping" })
      }),
      env
    );
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("X-RateLimit-Remaining"), String(4 - i));
  }

  const limitedRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
      method: "POST",
      headers: {
        Authorization: "Bearer test-secret-token-123",
        "CF-Connecting-IP": "203.0.113.42",
        "Content-Type": "application/json"
      },
      body: JSON.stringify({ provider: "cloudflare", message: "Blocked" })
    }),
    env
  );
  assert.equal(limitedRes.status, 429);
  const limitedJson = await limitedRes.json();
  assert.equal(limitedJson.errorType, "rate_limit");
});

test("D1 SQL migrations 0001..0003 apply cleanly on SQLite and match all Worker queries", () => {
  const migrationsDir = path.resolve(process.cwd(), "migrations");
  const files = fs.readdirSync(migrationsDir).filter((f) => f.endsWith(".sql")).sort();
  assert.deepEqual(files, ["0001_init.sql", "0002_intelligence_upgrade.sql", "0003_worker_routes.sql"]);

  const sqlite = new DatabaseSync(":memory:");
  try {
    for (const file of files) {
      const sql = fs.readFileSync(path.join(migrationsDir, file), "utf8");
      sqlite.exec(sql);
    }
    const tableRows = sqlite
      .prepare("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name")
      .all();
    const tables = tableRows.map((r) => r.name);
    for (const expected of [
      "tasks",
      "audit_logs",
      "memory_snapshots",
      "research_logs",
      "feedback_metrics",
      "automation_rules"
    ]) {
      assert.ok(tables.includes(expected), `Missing table ${expected}`);
    }

    // Exercise memory_snapshots upsert & ownership select against real SQLite schema
    sqlite.prepare(
      "INSERT INTO memory_snapshots (id, user_id, category, title, content_redacted, expires_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)"
    ).run("mem_1", "uid-alice", "PREFERENCE", "Tea", "ENCv1:abc", 0, Date.now());
    const owner = sqlite.prepare("SELECT user_id FROM memory_snapshots WHERE id = ?1 LIMIT 1").get("mem_1");
    assert.equal(owner.user_id, "uid-alice");
  } finally {
    sqlite.close();
  }
});

test("POST /api/voice covers Gemini 200 OK, auto fallback, empty message 400, missing AI 503, 504 timeout, tools shapes, and TTS model guard", async () => {
  const realFetch = globalThis.fetch;
  try {
    let requestedGeminiUrls = [];

    // 1. Gemini provider selection (200 OK) + tools array + TTS-as-chat model guard
    globalThis.fetch = async (url) => {
      const u = String(url);
      requestedGeminiUrls.push(u);
      if (u.includes("generativelanguage.googleapis.com")) {
        return new Response(
          JSON.stringify({
            candidates: [{
              content: {
                parts: [{
                  text: JSON.stringify({
                    thoughtSummary: "Concise user-facing summary",
                    reply: "Gemini online reply!",
                    nextActionNeeded: false,
                    toolCalls: []
                  })
                }]
              }
            }]
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response("Not found", { status: 404 });
    };

    const gemEnv = makeBaseEnv({
      GEMINI_API_KEY: "gem-valid-key",
      AI: { run: async () => ({ response: '{"reply":"Workers AI fallback reply"}' }) }
    });

    const gemOkRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          provider: "gemini",
          model: "gemini-3.8-flash-tts",
          message: "Explain quantum computing briefly",
          tools: [{ toolId: "open_app" }]
        })
      }),
      gemEnv
    );
    assert.equal(gemOkRes.status, 200);
    const gemOkJson = await gemOkRes.json();
    assert.equal(gemOkJson.ok, true);
    assert.equal(gemOkJson.usedProvider, "gemini");
    assert.equal(gemOkJson.reply, "Gemini online reply!");
    assert.ok(requestedGeminiUrls[0].includes("/models/gemini-3.8-flash:generateContent"));
    assert.ok(!requestedGeminiUrls[0].includes("gemini-3.8-flash-tts"));

    // 2. Auto provider fallback (Gemini 502 -> Workers AI 200 OK) + string tools payload
    globalThis.fetch = async () => new Response(
      JSON.stringify({ error: { message: "Temporary Gemini outage" } }),
      { status: 502, headers: { "Content-Type": "application/json" } }
    );
    const autoFallbackRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          provider: "auto",
          message: "Hello fallback",
          tools: "[]"
        })
      }),
      gemEnv
    );
    assert.equal(autoFallbackRes.status, 200);
    const autoJson = await autoFallbackRes.json();
    assert.equal(autoJson.usedProvider, "workersai");
    assert.deepEqual(autoJson.attemptedProviders, ["gemini", "workersai"]);
    assert.equal(autoJson.reply, "Workers AI fallback reply");

    // 3. Empty message -> 400 validation error
    const emptyMsgRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ message: "   " })
      }),
      gemEnv
    );
    assert.equal(emptyMsgRes.status, 400);
    const emptyMsgJson = await emptyMsgRes.json();
    assert.equal(emptyMsgJson.errorType, "validation");

    // 4. Missing AI provider configuration -> 503 configuration error
    const noAiEnv = makeBaseEnv();
    const noAiRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ provider: "auto", message: "Anyone home?" })
      }),
      noAiEnv
    );
    assert.equal(noAiRes.status, 503);
    const noAiJson = await noAiRes.json();
    assert.equal(noAiJson.errorType, "configuration");

    // 5. Upstream provider timeout -> 504 timeout error
    globalThis.fetch = async () => {
      const err = new Error("The operation was aborted due to timeout");
      err.name = "TimeoutError";
      throw err;
    };
    const timeoutRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ provider: "gemini", message: "Trigger timeout" })
      }),
      makeBaseEnv({ GEMINI_API_KEY: "gem-valid-key" })
    );
    assert.equal(timeoutRes.status, 504);
    const timeoutJson = await timeoutRes.json();
    assert.equal(timeoutJson.errorType, "timeout");
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("wrangler.toml binds existing ultra-loader-db safely and Worker preserves pre-existing D1 tables", async () => {
  const wranglerRaw = fs.readFileSync(path.resolve(process.cwd(), "wrangler.toml"), "utf8");
  assert.match(wranglerRaw, /^name\s*=\s*"ultra-ai-voice"/m);
  assert.match(wranglerRaw, /\[ai\]\s*\nbinding\s*=\s*"AI"/);
  assert.match(wranglerRaw, /\[\[d1_databases\]\]/);
  assert.equal((wranglerRaw.match(/^binding\s*=\s*"DB"/gm) || []).length, 1);
  assert.match(wranglerRaw, /database_name\s*=\s*"ultra-loader-db"/);
  assert.match(wranglerRaw, /database_id\s*=\s*"5e266d3f-850d-4f1f-9033-e9281dd5b399"/);
  assert.match(wranglerRaw, /\[\[kv_namespaces\]\]/);
  assert.equal((wranglerRaw.match(/^binding\s*=\s*"ULTRA_KV"/gm) || []).length, 1);
  assert.match(wranglerRaw, /id\s*=\s*"b0882d9581de4ae19cea30dd845ee767"/);
  assert.ok(!wranglerRaw.includes("REPLACE_WITH_REAL_D1_DATABASE_ID"));
  assert.ok(!wranglerRaw.includes("<your-kv-namespace-id>"));

  const sqlite = new DatabaseSync(":memory:");
  const realFetch = globalThis.fetch;
  const fixture = await createTestRsaJwksFixture();
  try {
    // Seed existing Ultra Loader production tables that must remain untouched
    sqlite.exec(`
      CREATE TABLE activation_keys (key_code TEXT PRIMARY KEY, status TEXT NOT NULL);
      INSERT INTO activation_keys (key_code, status) VALUES ('UL-KEEP-001', 'ACTIVE');
    `);

    const sqliteD1Adapter = {
      prepare(sql) {
        let bindings = [];
        return {
          bind(...args) {
            bindings = args;
            return this;
          },
          async first() {
            return sqlite.prepare(sql).get(...bindings) || null;
          },
          async run() {
            const info = sqlite.prepare(sql).run(...bindings);
            return { meta: { changes: Number(info.changes || 0) } };
          },
          async all() {
            const results = sqlite.prepare(sql).all(...bindings);
            return { results };
          }
        };
      }
    };

    globalThis.fetch = async (url) => {
      if (String(url) === FIREBASE_JWKS_URL) return fixture.jwksResponse();
      return new Response("Not found", { status: 404 });
    };

    const jwt = await fixture.signFirebaseJwt("uid-existing-db");
    const env = makeBaseEnv({ DB: sqliteD1Adapter });

    const saveRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "X-Firebase-Auth": jwt,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({
          operation: "save",
          id: "mem_sqlite_check",
          title: "Language",
          content: "Prefers Bengali and English"
        })
      }),
      env
    );
    assert.equal(saveRes.status, 201);

    const existingRow = sqlite.prepare("SELECT status FROM activation_keys WHERE key_code = 'UL-KEEP-001'").get();
    assert.equal(existingRow.status, "ACTIVE");

    const listRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "X-Firebase-Auth": jwt,
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ operation: "list" })
      }),
      env
    );
    assert.equal(listRes.status, 200);
    const listJson = await listRes.json();
    assert.equal(listJson.memories.length, 1);
    assert.equal(listJson.memories[0].id, "mem_sqlite_check");
  } finally {
    globalThis.fetch = realFetch;
    sqlite.close();
  }
});

test("GET /api/status?probe=true & /api/diagnostics perform real D1, KV write/read/delete, Gemini, OpenAI, and Workers AI checks (never fake-pass invalid keys)", async () => {
  const realFetch = globalThis.fetch;
  try {
    const kvStore = new Map();
    const deletedKeys = [];
    const fakeKv = {
      async get(k) {
        return kvStore.has(k) ? kvStore.get(k) : null;
      },
      async put(k, v) {
        kvStore.set(k, v);
      },
      async delete(k) {
        deletedKeys.push(k);
        kvStore.delete(k);
      }
    };
    const sqlite = new DatabaseSync(":memory:");
    const sqliteD1 = {
      prepare(sql) {
        let bindings = [];
        return {
          bind(...args) {
            bindings = args;
            return this;
          },
          async first() {
            return sqlite.prepare(sql).get(...bindings) || null;
          },
          async run() {
            const info = sqlite.prepare(sql).run(...bindings);
            return { meta: { changes: Number(info.changes || 0) } };
          },
          async all() {
            const results = sqlite.prepare(sql).all(...bindings);
            return { results };
          }
        };
      }
    };

    try {
      // Case A: Gemini returns 401 (bad key), OpenAI succeeds, Workers AI fails, D1 + KV pass
      globalThis.fetch = async (url) => {
        const u = String(url);
        if (u.includes("generativelanguage.googleapis.com")) {
          return new Response(JSON.stringify({ error: { message: "API key not valid" } }), { status: 401 });
        }
        if (u.includes("api.openai.com/v1/responses")) {
          return new Response(JSON.stringify({ output_text: "OK" }), { status: 200 });
        }
        return new Response("Not found", { status: 404 });
      };

      const envPartial = makeBaseEnv({
        DB: sqliteD1,
        ULTRA_KV: fakeKv,
        GEMINI_API_KEY: "bad-gem-key",
        OPENAI_API_KEY: "valid-oai-key",
        AI: {
          run: async () => {
            throw new Error("Workers AI edge unavailable");
          }
        }
      });

      const diagRes = await worker.fetch(
        new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/status?probe=true", {
          headers: {
            Authorization: "Bearer test-secret-token-123",
            "X-Ultra-Client": "android/3.1.0"
          }
        }),
        envPartial
      );
      assert.equal(diagRes.status, 200);
      const diagJson = await diagRes.json();
      assert.equal(diagJson.probe.d1.ok, true);
      assert.ok(diagJson.probe.d1.tablesReady >= 5);
      assert.equal(diagJson.probe.kv.ok, true);
      assert.equal(diagJson.probe.kv.readWriteVerified, true);
      assert.equal(deletedKeys.length, 1);
      assert.equal(kvStore.size, 0);
      // Must NOT report Gemini as connected just because GEMINI_API_KEY is set!
      assert.equal(diagJson.probe.providers.gemini.configured, true);
      assert.equal(diagJson.probe.providers.gemini.ok, false);
      assert.equal(diagJson.probe.providers.gemini.errorType, "auth");
      // OpenAI succeeded via real API call
      assert.equal(diagJson.probe.providers.openai.ok, true);
      assert.equal(diagJson.probe.providers.openai.status, 200);
      // Workers AI threw an error -> must report false
      assert.equal(diagJson.probe.providers.workers_ai.ok, false);

      // Case B: Gemini 404 model fallback recovers on gemini-3.5-flash-lite + OpenAI research HTTP error falls back to Workers AI
      const seenGeminiModels = [];
      globalThis.fetch = async (url) => {
        const u = String(url);
        if (u.includes("gemini-3.8-flash:generateContent")) {
          seenGeminiModels.push("gemini-3.8-flash");
          return new Response(JSON.stringify({ error: { message: "Model not found" } }), { status: 404 });
        }
        if (u.includes("gemini-3.5-flash-lite:generateContent")) {
          seenGeminiModels.push("gemini-3.5-flash-lite");
          return new Response(
            JSON.stringify({
              candidates: [{ content: { parts: [{ text: JSON.stringify({ reply: "Fallback model OK", thoughtSummary: "Recovered" }) }] } }]
            }),
            { status: 200 }
          );
        }
        if (u.includes("api.openai.com/v1/responses")) {
          return new Response(JSON.stringify({ error: { message: "Quota exhausted" } }), { status: 429 });
        }
        if (u.includes("en.wikipedia.org")) {
          return new Response(JSON.stringify({ query: { search: [] } }), { status: 200 });
        }
        if (u.includes("api.duckduckgo.com")) {
          return new Response(JSON.stringify({ AbstractText: "", RelatedTopics: [] }), { status: 200 });
        }
        return new Response("Not found", { status: 404 });
      };

      const fallbackEnv = makeBaseEnv({
        DB: sqliteD1,
        ULTRA_KV: fakeKv,
        GEMINI_API_KEY: "valid-gem-key",
        OPENAI_API_KEY: "quota-oai-key",
        AI: {
          run: async () => ({
            response: JSON.stringify({
              executiveSummary: "Workers AI recovered research synthesis",
              detailedFindings: "OpenAI 429 bypassed cleanly",
              contradictions: "",
              limitations: "",
              recommendations: ""
            })
          })
        }
      });

      const voiceFallbackRes = await worker.fetch(
        new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
          method: "POST",
          headers: {
            Authorization: "Bearer test-secret-token-123",
            "X-Ultra-Client": "android/3.1.0",
            "Content-Type": "application/json"
          },
          body: JSON.stringify({ provider: "gemini", message: "Test Gemini fallback" })
        }),
        fallbackEnv
      );
      assert.equal(voiceFallbackRes.status, 200);
      const voiceFallbackJson = await voiceFallbackRes.json();
      assert.equal(voiceFallbackJson.provider, "gemini:gemini-3.5-flash-lite");
      assert.deepEqual(seenGeminiModels, ["gemini-3.8-flash", "gemini-3.5-flash-lite"]);

      const researchFallbackRes = await worker.fetch(
        new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/research", {
          method: "POST",
          headers: {
            Authorization: "Bearer test-secret-token-123",
            "Content-Type": "application/json"
          },
          body: JSON.stringify({ query: "Cloudflare Workers", mode: "QUICK" })
        }),
        makeBaseEnv({
          DB: sqliteD1,
          OPENAI_API_KEY: "quota-oai-key",
          AI: fallbackEnv.AI
        })
      );
      assert.equal(researchFallbackRes.status, 200);
      const researchJson = await researchFallbackRes.json();
      assert.ok(researchJson.provider.startsWith("cloudflare-ai:"));
      assert.equal(researchJson.executiveSummary, "Workers AI recovered research synthesis");
    } finally {
      sqlite.close();
    }
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("Hybrid Free Brain: freeFirst routing, Modal DeepSeek OpenAI-compatible endpoint, normalized errors, cooldown skip & reset", async () => {
  const realFetch = globalThis.fetch;
  let modalCalls = 0;
  let geminiCalls = 0;
  try {
    globalThis.fetch = async (url, init) => {
      const u = String(url);
      if (u === "https://apumsw1--ep-deepseek-v4-1-flash-1017-server.us-west.modal.direct/v1/models") {
        return new Response(
          JSON.stringify({ data: [{ id: "deepseek-v4.1-flash" }] }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (u === "https://apumsw1--ep-deepseek-v4-1-flash-1017-server.us-west.modal.direct/v1/chat/completions") {
        modalCalls += 1;
        const body = JSON.parse(init.body);
        assert.equal(body.model, "deepseek-v4.1-flash");
        return new Response(
          JSON.stringify({
            choices: [{
              message: {
                content: JSON.stringify({
                  thoughtSummary: "Modal DeepSeek responded",
                  reply: "Modal DeepSeek operational.",
                  nextActionNeeded: false,
                  toolCalls: []
                })
              }
            }]
          }),
          { status: 200, headers: { "Content-Type": "application/json" } }
        );
      }
      if (u.includes("generativelanguage.googleapis.com")) {
        geminiCalls += 1;
        return new Response(
          JSON.stringify({ error: { message: "Quota exceeded for billing project" } }),
          { status: 429, headers: { "Content-Type": "application/json" } }
        );
      }
      return new Response("Not found", { status: 404 });
    };

    const env = makeBaseEnv({
      GEMINI_API_KEY: "gem-quota-key",
      MODAL_API_URL: "https://apumsw1--ep-deepseek-v4-1-flash-1017-server.us-west.modal.direct",
      MODAL_API_KEY: "secret-modal-token-do-not-leak",
      AI: {
        run: async () => ({
          response: JSON.stringify({
            thoughtSummary: "Workers AI free brain",
            reply: "Workers AI handled it cleanly.",
            nextActionNeeded: false,
            toolCalls: []
          })
        })
      }
    });

    // 1. Explicit Modal/DeepSeek invocation works & uses /v1/models + /v1/chat/completions
    const modalRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ provider: "modal", message: "Ping DeepSeek" })
      }),
      env
    );
    assert.equal(modalRes.status, 200);
    const modalJson = await modalRes.json();
    assert.equal(modalJson.usedProvider, "modal");
    assert.equal(modalJson.reply, "Modal DeepSeek operational.");
    assert.equal(modalCalls, 1);

    // 2. freeFirst prefers Cloudflare Workers AI directly without calling Gemini
    const freeFirstRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ provider: "auto", freeFirst: true, message: "Free brain check" })
      }),
      env
    );
    assert.equal(freeFirstRes.status, 200);
    const freeFirstJson = await freeFirstRes.json();
    assert.equal(freeFirstJson.usedProvider, "workersai");
    assert.equal(geminiCalls, 0);

    // 3. Explicit Gemini quota exhaustion classifies QUOTA_EXHAUSTED and places Gemini into cooldown
    const gemQuotaRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ provider: "gemini", message: "Trigger quota" })
      }),
      env
    );
    assert.equal(gemQuotaRes.status, 429);
    const gemQuotaJson = await gemQuotaRes.json();
    assert.equal(gemQuotaJson.normalizedError, "QUOTA_EXHAUSTED");

    // 4. Auto mode skips cooled-down Gemini and goes straight to Workers AI without calling Gemini again
    const callsBeforeAuto = geminiCalls;
    const autoSkipRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: {
          Authorization: "Bearer test-secret-token-123",
          "Content-Type": "application/json"
        },
        body: JSON.stringify({ provider: "auto", message: "Route around cooldown" })
      }),
      env
    );
    assert.equal(autoSkipRes.status, 200);
    const autoSkipJson = await autoSkipRes.json();
    assert.equal(autoSkipJson.usedProvider, "workersai");
    assert.equal(geminiCalls, callsBeforeAuto);

    // 5. Status snapshot reports quota_exhausted + zero leaked keys; ?reset=true clears cooldown
    const statusRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/status", {
        headers: { Authorization: "Bearer test-secret-token-123" }
      }),
      env
    );
    const statusRaw = await statusRes.text();
    const statusJson = JSON.parse(statusRaw);
    assert.equal(statusJson.providerHealth.gemini.status, "quota_exhausted");
    assert.equal(statusJson.providerHealth.modal.status, "available");
    assert.ok(!statusRaw.includes("secret-modal-token-do-not-leak"));

    const resetRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/status?reset=true", {
        headers: { Authorization: "Bearer test-secret-token-123" }
      }),
      env
    );
    const resetJson = await resetRes.json();
    assert.equal(resetJson.providerHealth.gemini.status, "configured");
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("Modal Proxy Auth headers (Modal-Key/Modal-Secret), Research dedup/verification, and /api/github/* allowlist & draft-PR safety", async () => {
  const realFetch = globalThis.fetch;
  let capturedModalHeaders = null;
  let createdBranchPayload = null;
  let createdPrPayload = null;
  try {
    globalThis.fetch = async (url, init = {}) => {
      const u = String(url);
      if (u.endsWith("/v1/models")) {
        return new Response(JSON.stringify({ data: [{ id: "deepseek-v4.1-flash" }] }), { status: 200 });
      }
      if (u.endsWith("/v1/chat/completions")) {
        capturedModalHeaders = init.headers;
        return new Response(
          JSON.stringify({
            choices: [{ message: { content: JSON.stringify({ thoughtSummary: "OK", reply: "Modal proxy auth succeeded.", nextActionNeeded: false, toolCalls: [] }) } }]
          }),
          { status: 200 }
        );
      }
      if (u.includes("en.wikipedia.org")) {
        return new Response(
          JSON.stringify({
            query: {
              search: [
                { title: "Kotlin", snippet: "Kotlin is a statically typed language" },
                { title: "Kotlin", snippet: "Duplicate hit to dedupe" }
              ]
            }
          }),
          { status: 200 }
        );
      }
      if (u.includes("api.duckduckgo.com")) {
        return new Response(
          JSON.stringify({
            Heading: "Kotlin",
            AbstractText: "Modern JVM & Android language",
            AbstractURL: "https://kotlinlang.org"
          }),
          { status: 200 }
        );
      }
      if (u === "https://api.github.com/repos/apumsw1/ULTRA-AI") {
        return new Response(JSON.stringify({ default_branch: "main" }), { status: 200 });
      }
      if (u === "https://api.github.com/repos/apumsw1/ULTRA-AI/commits/main") {
        return new Response(JSON.stringify({ sha: "abc123def456", commit: { message: "feat: base" } }), { status: 200 });
      }
      if (u.startsWith("https://api.github.com/repos/apumsw1/ULTRA-AI/actions/runs")) {
        return new Response(JSON.stringify({ workflow_runs: [{ id: 1, name: "Build ULTRA AI APK", status: "completed", conclusion: "success", head_branch: "main" }] }), { status: 200 });
      }
      if (u === "https://api.github.com/repos/apumsw1/ULTRA-AI/git/ref/heads/main") {
        return new Response(JSON.stringify({ object: { sha: "base-sha-999" } }), { status: 200 });
      }
      if (u === "https://api.github.com/repos/apumsw1/ULTRA-AI/git/refs" && init.method === "POST") {
        createdBranchPayload = JSON.parse(init.body);
        return new Response(JSON.stringify({ ref: createdBranchPayload.ref }), { status: 201 });
      }
      if (u.startsWith("https://api.github.com/repos/apumsw1/ULTRA-AI/contents/docs/EVOLUTION.md") && (!init.method || init.method === "GET")) {
        return new Response(JSON.stringify({ message: "Not Found" }), { status: 404 });
      }
      if (u.startsWith("https://api.github.com/repos/apumsw1/ULTRA-AI/contents/docs/EVOLUTION.md") && init.method === "PUT") {
        return new Response(JSON.stringify({ content: { path: "docs/EVOLUTION.md" } }), { status: 200 });
      }
      if (u === "https://api.github.com/repos/apumsw1/ULTRA-AI/pulls" && init.method === "POST") {
        createdPrPayload = JSON.parse(init.body);
        return new Response(JSON.stringify({ number: 42, html_url: "https://github.com/apumsw1/ULTRA-AI/pull/42", draft: true }), { status: 201 });
      }
      return new Response("Not found", { status: 404 });
    };

    const env = makeBaseEnv({
      MODAL_API_URL: "https://apumsw1--ep-deepseek-v4-1-flash-1017-server.us-west.modal.direct",
      MODAL_KEY: "ak-test-key-123",
      MODAL_SECRET: "as-test-secret-456",
      GITHUB_TOKEN: "ghp_test_worker_only_token",
      AI: {
        run: async () => ({
          response: JSON.stringify({
            executiveSummary: "Kotlin is corroborated across sources.",
            detailedFindings: "Wikipedia + DuckDuckGo match.",
            contradictions: "",
            limitations: "",
            recommendations: ""
          })
        })
      }
    });

    // 1. Modal Proxy Auth uses Modal-Key & Modal-Secret headers (not Authorization Bearer)
    const modalRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/voice", {
        method: "POST",
        headers: { Authorization: "Bearer test-secret-token-123", "Content-Type": "application/json" },
        body: JSON.stringify({ provider: "modal", message: "Verify proxy auth" })
      }),
      env
    );
    assert.equal(modalRes.status, 200);
    assert.equal(capturedModalHeaders["Modal-Key"], "ak-test-key-123");
    assert.equal(capturedModalHeaders["Modal-Secret"], "as-test-secret-456");
    assert.equal(capturedModalHeaders.Authorization, undefined);

    // 2. Research deduplicates Wikipedia repeat and includes verification score
    const researchRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/research", {
        method: "POST",
        headers: { Authorization: "Bearer test-secret-token-123", "Content-Type": "application/json" },
        body: JSON.stringify({ query: "Kotlin", mode: "QUICK" })
      }),
      env
    );
    assert.equal(researchRes.status, 200);
    const researchJson = await researchRes.json();
    assert.equal(researchJson.citations.length, 2);
    assert.equal(researchJson.verification.multiSourceCorroborated, true);
    assert.equal(researchJson.verification.confidenceScore, 70);
    assert.equal(researchJson.verification.confidenceLevel, "medium");

    // 3. GitHub status & allowlist enforcement
    const ghBadRepo = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/github/status?repo=other/repo", {
        headers: { Authorization: "Bearer test-secret-token-123" }
      }),
      env
    );
    assert.equal(ghBadRepo.status, 403);

    const ghStatusRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/github/status", {
        headers: { Authorization: "Bearer test-secret-token-123" }
      }),
      env
    );
    assert.equal(ghStatusRes.status, 200);
    const ghStatusJson = await ghStatusRes.json();
    assert.equal(ghStatusJson.repository, "apumsw1/ULTRA-AI");
    assert.equal(ghStatusJson.writeConfigured, true);

    // 4. Restricted path rejected on read & propose-pr
    const ghBlockedRead = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/github/read", {
        method: "POST",
        headers: { Authorization: "Bearer test-secret-token-123", "Content-Type": "application/json" },
        body: JSON.stringify({ path: "../.env" })
      }),
      env
    );
    assert.equal(ghBlockedRead.status, 422);

    // 5. Draft PR opens on ultra-evo/* branch against main, never auto-merged
    const ghPrRes = await worker.fetch(
      new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/github/propose-pr", {
        method: "POST",
        headers: { Authorization: "Bearer test-secret-token-123", "Content-Type": "application/json" },
        body: JSON.stringify({
          title: "Improve documentation",
          branchSlug: "docs-check",
          description: "Autonomous evolution log",
          changes: [{ path: "docs/EVOLUTION.md", content: "# Evolution Log\nVerified." }]
        })
      }),
      env
    );
    assert.equal(ghPrRes.status, 201);
    const ghPrJson = await ghPrRes.json();
    assert.equal(ghPrJson.draft, true);
    assert.equal(ghPrJson.autoMerged, false);
    assert.ok(ghPrJson.branch.startsWith("ultra-evo/docs-check-"));
    assert.ok(createdBranchPayload.ref.startsWith("refs/heads/ultra-evo/"));
    assert.equal(createdPrPayload.base, "main");
    assert.equal(createdPrPayload.draft, true);
  } finally {
    globalThis.fetch = realFetch;
  }
});



