-- V7-3（PostgreSQL）：按尝试与检查精确归因的交接透视；与 H2 V21 语义严格一致。
-- 大文本列使用 TEXT；清理凭证只保存身份与时间。

CREATE TABLE IF NOT EXISTS workflow_handoff_context_attributions (
  receiver_attempt_id VARCHAR(36) NOT NULL,
  dependency_node_id VARCHAR(36) NOT NULL,
  run_id VARCHAR(36) NOT NULL,
  model_call_id VARCHAR(36),
  attribution_status VARCHAR(32) NOT NULL,
  raw_chars INT NOT NULL,
  injected_chars INT NOT NULL,
  estimated_tokens INT,
  excerpt_preview TEXT,
  created_at VARCHAR(40) NOT NULL,
  updated_at VARCHAR(40) NOT NULL,
  PRIMARY KEY(receiver_attempt_id, dependency_node_id),
  CHECK (attribution_status IN ('ACCEPTED_NO_MODEL_CALL','INJECTED_FULL','INJECTED_COMPACTED','DROPPED_BY_COMPACTION'))
);

CREATE INDEX IF NOT EXISTS idx_handoff_attr_run ON workflow_handoff_context_attributions(run_id);

CREATE TABLE IF NOT EXISTS model_call_payload_purges (
  model_call_id VARCHAR(36) PRIMARY KEY,
  run_id VARCHAR(36) NOT NULL,
  purged_at VARCHAR(40) NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_model_call_payload_purges_run ON model_call_payload_purges(run_id);
