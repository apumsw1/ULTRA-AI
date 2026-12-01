-- ULTRA AI Cloudflare D1 Schema (Migration 0002)
-- Adds anonymized research logs and feedback analytics tables for ULTRA Intelligence Upgrade

CREATE TABLE IF NOT EXISTS research_logs (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  mode TEXT NOT NULL,
  query_topic TEXT NOT NULL,
  source_count INTEGER NOT NULL DEFAULT 0,
  provider TEXT NOT NULL DEFAULT '',
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_research_user_created
  ON research_logs(user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS feedback_metrics (
  id TEXT PRIMARY KEY,
  tool_id TEXT NOT NULL,
  agent_role TEXT NOT NULL,
  success INTEGER NOT NULL DEFAULT 1,
  rating INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_feedback_created
  ON feedback_metrics(created_at DESC);
