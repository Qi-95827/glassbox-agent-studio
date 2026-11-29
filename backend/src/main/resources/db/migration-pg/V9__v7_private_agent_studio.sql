-- V7-1（PostgreSQL）：私有 Agent 工坊 v2 协议、L1 受控写入与 L2 受控 HTTP 工具。
-- 与 H2 V19 语义严格一致；大文本列统一使用 TEXT（对应 H2 的 CLOB）。

ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS spec_protocol VARCHAR(32) DEFAULT 'private-agent-v1' NOT NULL;
ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS builtin_tools_json VARCHAR(1000) DEFAULT '[]' NOT NULL;
ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS mcp_tool_refs_json VARCHAR(4000) DEFAULT '[]' NOT NULL;
ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS default_budget_json VARCHAR(500);
ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS prompt_sections_json TEXT;

ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS spec_protocol VARCHAR(32) DEFAULT 'private-agent-v1' NOT NULL;
ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS builtin_tools_json VARCHAR(1000) DEFAULT '[]' NOT NULL;
ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS mcp_tool_refs_json VARCHAR(4000) DEFAULT '[]' NOT NULL;
ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS default_budget_json VARCHAR(500);
ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS prompt_sections_json TEXT;

ALTER TABLE private_tools ADD COLUMN IF NOT EXISTS spec_protocol VARCHAR(32) DEFAULT 'private-tool-v1' NOT NULL;
ALTER TABLE private_tools ADD COLUMN IF NOT EXISTS risk_level VARCHAR(16) DEFAULT 'LOW' NOT NULL;
ALTER TABLE private_tools ADD COLUMN IF NOT EXISTS config_json TEXT;
ALTER TABLE private_tools ADD COLUMN IF NOT EXISTS secret_version INT;

ALTER TABLE private_tool_versions ADD COLUMN IF NOT EXISTS spec_protocol VARCHAR(32) DEFAULT 'private-tool-v1' NOT NULL;
ALTER TABLE private_tool_versions ADD COLUMN IF NOT EXISTS risk_level VARCHAR(16) DEFAULT 'LOW' NOT NULL;
ALTER TABLE private_tool_versions ADD COLUMN IF NOT EXISTS config_json TEXT;
ALTER TABLE private_tool_versions ADD COLUMN IF NOT EXISTS secret_version INT;

CREATE TABLE IF NOT EXISTS private_tool_secret_versions (
  tool_id VARCHAR(36) NOT NULL,
  secret_version INT NOT NULL,
  encrypted_secret_json TEXT NOT NULL,
  secret_masked_summary VARCHAR(500),
  created_at VARCHAR(40) NOT NULL,
  revoked_at VARCHAR(40),
  PRIMARY KEY(tool_id, secret_version),
  FOREIGN KEY(tool_id) REFERENCES private_tools(id)
);

CREATE INDEX IF NOT EXISTS idx_private_tool_secret_live ON private_tool_secret_versions(tool_id, revoked_at);

ALTER TABLE tool_approval_requests ADD COLUMN IF NOT EXISTS tool_spec_sha256 VARCHAR(64);
ALTER TABLE tool_approval_requests ADD COLUMN IF NOT EXISTS final_args_sha256 VARCHAR(64);

CREATE INDEX IF NOT EXISTS idx_tool_approval_requests_spec ON tool_approval_requests(run_id, node_id, tool_name, tool_spec_sha256);
