import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.js";

function makeBaseEnv(overrides = {}) {
  return {
    ULTRA_AUTH_TOKEN: "test-secret-token-123",
    DEV_ALLOW_UNAUTHENTICATED: "false",
    DEFAULT_PROVIDER: "auto",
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
  return {
    memoryRows,
    automationRows,
    auditRows,
    prepare(sql) {
      let bindings = [];
      return {
        bind(...args) {
          bindings = args;
          return this;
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
          if (sql.includes("INSERT INTO memory_snapshots")) {
            const idx = memoryRows.findIndex((r) => r.id === bindings[0]);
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
            if (sql.includes("id = ?1")) {
              const idx = memoryRows.findIndex((r) => r.id === bindings[0] && r.user_id === bindings[1]);
              if (idx >= 0) memoryRows.splice(idx, 1);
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
            const likeRaw = String(bindings[2] || "%%").replace(/%/g, "").toLowerCase();
            const results = memoryRows.filter((r) => {
              if (r.user_id !== userId) return false;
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

test("GET / and GET /health report version 3.2.0, availableProviders, zero secrets, and provider status", async () => {
  const env = makeBaseEnv({
    AI: { run: async () => ({ response: "{}" }) },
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
  assert.deepEqual(rootJson.availableProviders, ["gemini", "openai", "workers_ai"]);

  const healthRes = await worker.fetch(new Request("https://ultra-ai-voice.ultraloader.workers.dev/health"), env);
  assert.equal(healthRes.status, 200);
  const healthRaw = await healthRes.text();
  const healthJson = JSON.parse(healthRaw);
  assert.equal(healthJson.status, "online");
  assert.equal(healthJson.authConfigured, true);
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

test("POST /api/memory, /api/awareness, /api/automation, and /api/execute enforce privacy, validation, and risk gates", async () => {
  const db = makeFakeD1();
  const env = makeBaseEnv({ DB: db });
  const headers = {
    Authorization: "Bearer test-secret-token-123",
    "Content-Type": "application/json"
  };

  // Privacy guard blocks OTP/secrets
  const piiRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
      method: "POST",
      headers,
      body: JSON.stringify({ operation: "save", title: "Login", content: "My OTP is 492817" })
    }),
    env
  );
  assert.equal(piiRes.status, 422);

  // Safe save + search
  const saveRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
      method: "POST",
      headers,
      body: JSON.stringify({ operation: "save", title: "Coffee", content: "Prefers black coffee" })
    }),
    env
  );
  assert.equal(saveRes.status, 201);

  const searchRes = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/memory", {
      method: "POST",
      headers,
      body: JSON.stringify({ operation: "search", query: "coffee" })
    }),
    env
  );
  const searchJson = await searchRes.json();
  assert.equal(searchJson.memories.length, 1);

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

  // Automation CRUD
  const autoAdd = await worker.fetch(
    new Request("https://ultra-ai-voice.ultraloader.workers.dev/api/automation", {
      method: "POST",
      headers,
      body: JSON.stringify({ operation: "add", name: "Morning YouTube", actionTool: "open_app" })
    }),
    env
  );
  assert.equal(autoAdd.status, 201);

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
