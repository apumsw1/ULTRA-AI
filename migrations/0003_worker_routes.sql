-- ULTRA AI Cloudflare D1 Schema (Migration 0003)
-- Adds user-approved automation workflows table for /api/automation

CREATE TABLE IF NOT EXISTS automation_rules (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  name TEXT NOT NULL,
  description TEXT NOT NULL DEFAULT '',
  trigger_type TEXT NOT NULL DEFAULT 'MANUAL_WORKFLOW',
  action_tool TEXT NOT NULL DEFAULT 'open_app',
  action_args_json TEXT NOT NULL DEFAULT '{}',
  enabled INTEGER NOT NULL DEFAULT 1,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_automation_user_updated
  ON automation_rules(user_id, updated_at DESC);
