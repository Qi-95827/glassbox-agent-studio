-- V7-3：按尝试与检查精确归因的交接透视。
-- 归因行随运行审计主干保留；载荷清理凭证只保存身份与时间，不引用会被删除的载荷行。

CREATE TABLE IF NOT EXISTS workflow_handoff_context_attributions (
  receiver_attempt_id VARCHAR(36) NOT NULL,
  dependency_node_id VARCHAR(36) NOT NULL,
  run_id VARCHAR(36) NOT NULL,
  model_call_id VARCHAR(36),
  attribution_status VARCHAR(32) NOT NULL,
  raw_chars INT NOT NULL,
  injected_chars INT NOT NULL,
  estimated_tokens INT,
  excerpt_preview CLOB,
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
