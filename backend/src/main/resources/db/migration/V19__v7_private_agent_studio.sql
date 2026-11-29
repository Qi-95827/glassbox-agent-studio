-- V7-1：私有 Agent 工坊 v2 协议、L1 受控写入与 L2 受控 HTTP 工具。
-- 只做增量列与新增表，绝不改写 V1~V18 的历史表结构与既有行。

-- 1. 私有 Agent 声明协议：显式判别 v1/v2，绝不靠空数组猜测。
ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS spec_protocol VARCHAR(32) DEFAULT 'private-agent-v1' NOT NULL;
ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS builtin_tools_json VARCHAR(1000) DEFAULT '[]' NOT NULL;
ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS mcp_tool_refs_json VARCHAR(4000) DEFAULT '[]' NOT NULL;
ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS default_budget_json VARCHAR(500);
ALTER TABLE private_agents ADD COLUMN IF NOT EXISTS prompt_sections_json CLOB;

ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS spec_protocol VARCHAR(32) DEFAULT 'private-agent-v1' NOT NULL;
ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS builtin_tools_json VARCHAR(1000) DEFAULT '[]' NOT NULL;
ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS mcp_tool_refs_json VARCHAR(4000) DEFAULT '[]' NOT NULL;
ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS default_budget_json VARCHAR(500);
ALTER TABLE private_agent_versions ADD COLUMN IF NOT EXISTS prompt_sections_json CLOB;

-- 2. 私有工具声明协议：执行器、风险级别、冻结配置与可空凭据版本。
ALTER TABLE private_tools ADD COLUMN IF NOT EXISTS spec_protocol VARCHAR(32) DEFAULT 'private-tool-v1' NOT NULL;
ALTER TABLE private_tools ADD COLUMN IF NOT EXISTS risk_level VARCHAR(16) DEFAULT 'LOW' NOT NULL;
ALTER TABLE private_tools ADD COLUMN IF NOT EXISTS config_json CLOB;
ALTER TABLE private_tools ADD COLUMN IF NOT EXISTS secret_version INT;

ALTER TABLE private_tool_versions ADD COLUMN IF NOT EXISTS spec_protocol VARCHAR(32) DEFAULT 'private-tool-v1' NOT NULL;
ALTER TABLE private_tool_versions ADD COLUMN IF NOT EXISTS risk_level VARCHAR(16) DEFAULT 'LOW' NOT NULL;
ALTER TABLE private_tool_versions ADD COLUMN IF NOT EXISTS config_json CLOB;
ALTER TABLE private_tool_versions ADD COLUMN IF NOT EXISTS secret_version INT;

-- 3. 携密工具的凭据版本：按工具行锁串行分配版本，轮换写入撤销时间。
CREATE TABLE IF NOT EXISTS private_tool_secret_versions (
  tool_id VARCHAR(36) NOT NULL,
  secret_version INT NOT NULL,
  encrypted_secret_json CLOB NOT NULL,
  secret_masked_summary VARCHAR(500),
  created_at VARCHAR(40) NOT NULL,
  revoked_at VARCHAR(40),
  PRIMARY KEY(tool_id, secret_version),
  FOREIGN KEY(tool_id) REFERENCES private_tools(id)
);

CREATE INDEX IF NOT EXISTS idx_private_tool_secret_live ON private_tool_secret_versions(tool_id, revoked_at);

-- 4. 审批单绑定工具规格摘要与实际生效参数摘要；历史行保留 NULL。
ALTER TABLE tool_approval_requests ADD COLUMN IF NOT EXISTS tool_spec_sha256 VARCHAR(64);
ALTER TABLE tool_approval_requests ADD COLUMN IF NOT EXISTS final_args_sha256 VARCHAR(64);

CREATE INDEX IF NOT EXISTS idx_tool_approval_requests_spec ON tool_approval_requests(run_id, node_id, tool_name, tool_spec_sha256);
