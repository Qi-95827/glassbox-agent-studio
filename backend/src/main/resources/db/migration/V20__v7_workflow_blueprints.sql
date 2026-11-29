-- V7-2：可复用工作流蓝图、运行关联与幂等启动。
-- 只新增表与增量列；workflow_plans / plan_nodes 的历史列与既有 CHECK 约束保持不变。

CREATE TABLE IF NOT EXISTS workflow_blueprints (
  id VARCHAR(36) PRIMARY KEY,
  owner_scope_key VARCHAR(80) NOT NULL,
  name VARCHAR(120) NOT NULL,
  description VARCHAR(500),
  status VARCHAR(20) DEFAULT 'DRAFT' NOT NULL,
  current_version INT DEFAULT 0 NOT NULL,
  draft_graph_json CLOB NOT NULL,
  draft_sha256 VARCHAR(64) NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  updated_at VARCHAR(40) NOT NULL,
  archived_at VARCHAR(40)
);

CREATE INDEX IF NOT EXISTS idx_workflow_blueprints_owner_updated ON workflow_blueprints(owner_scope_key, updated_at);

CREATE TABLE IF NOT EXISTS workflow_blueprint_versions (
  blueprint_id VARCHAR(36) NOT NULL,
  version INT NOT NULL,
  required_scope VARCHAR(40) NOT NULL,
  max_attempts INT DEFAULT 2 NOT NULL,
  graph_sha256 VARCHAR(64) NOT NULL,
  snapshot_json CLOB NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  PRIMARY KEY(blueprint_id, version),
  FOREIGN KEY(blueprint_id) REFERENCES workflow_blueprints(id),
  CHECK (max_attempts BETWEEN 1 AND 2)
);

CREATE TABLE IF NOT EXISTS workflow_blueprint_nodes (
  id VARCHAR(36) PRIMARY KEY,
  blueprint_id VARCHAR(36) NOT NULL,
  version INT NOT NULL,
  sequence INT NOT NULL,
  node_key VARCHAR(64) NOT NULL,
  label VARCHAR(120) NOT NULL,
  semantic_role VARCHAR(20) NOT NULL,
  agent_kind VARCHAR(20) NOT NULL,
  definition_id VARCHAR(80),
  definition_version INT,
  read_patterns_json VARCHAR(2000) DEFAULT '[]' NOT NULL,
  write_patterns_json VARCHAR(2000) DEFAULT '[]' NOT NULL,
  outputs_json VARCHAR(2000) DEFAULT '[]' NOT NULL,
  budget_json VARCHAR(500),
  model_override_json VARCHAR(500),
  breakpoint_before BOOLEAN DEFAULT FALSE NOT NULL,
  pos_x INT,
  pos_y INT,
  FOREIGN KEY(blueprint_id, version) REFERENCES workflow_blueprint_versions(blueprint_id, version),
  UNIQUE (blueprint_id, version, node_key)
);

CREATE TABLE IF NOT EXISTS workflow_blueprint_edges (
  id VARCHAR(36) PRIMARY KEY,
  blueprint_id VARCHAR(36) NOT NULL,
  version INT NOT NULL,
  from_node_key VARCHAR(64) NOT NULL,
  to_node_key VARCHAR(64) NOT NULL,
  handoff_contract_json VARCHAR(2000),
  breakpoint_on_handoff BOOLEAN DEFAULT FALSE NOT NULL,
  UNIQUE (blueprint_id, version, from_node_key, to_node_key),
  FOREIGN KEY(blueprint_id, version, from_node_key) REFERENCES workflow_blueprint_nodes(blueprint_id, version, node_key),
  FOREIGN KEY(blueprint_id, version, to_node_key) REFERENCES workflow_blueprint_nodes(blueprint_id, version, node_key)
);

CREATE TABLE IF NOT EXISTS workflow_blueprint_revision_edges (
  id VARCHAR(36) PRIMARY KEY,
  blueprint_id VARCHAR(36) NOT NULL,
  version INT NOT NULL,
  reviewer_node_key VARCHAR(64) NOT NULL,
  target_node_key VARCHAR(64) NOT NULL,
  max_revisions INT NOT NULL,
  UNIQUE (blueprint_id, version, reviewer_node_key),
  FOREIGN KEY(blueprint_id, version, reviewer_node_key) REFERENCES workflow_blueprint_nodes(blueprint_id, version, node_key),
  FOREIGN KEY(blueprint_id, version, target_node_key) REFERENCES workflow_blueprint_nodes(blueprint_id, version, node_key),
  CHECK (max_revisions BETWEEN 1 AND 3)
);

ALTER TABLE workflow_plans ADD COLUMN IF NOT EXISTS source_blueprint_id VARCHAR(36);
ALTER TABLE workflow_plans ADD COLUMN IF NOT EXISTS source_blueprint_version INT;
ALTER TABLE workflow_plans ADD COLUMN IF NOT EXISTS source_blueprint_sha256 VARCHAR(64);

ALTER TABLE plan_nodes ADD COLUMN IF NOT EXISTS model_override_json VARCHAR(500);

CREATE TABLE IF NOT EXISTS plan_edge_contracts (
  run_id VARCHAR(36) NOT NULL,
  from_node_id VARCHAR(36) NOT NULL,
  to_node_id VARCHAR(36) NOT NULL,
  contract_json CLOB NOT NULL,
  contract_sha256 VARCHAR(64) NOT NULL,
  PRIMARY KEY(run_id, from_node_id, to_node_id)
);

CREATE TABLE IF NOT EXISTS workflow_blueprint_launches (
  id VARCHAR(36) PRIMARY KEY,
  owner_scope_key VARCHAR(80) NOT NULL,
  client_request_id VARCHAR(120) NOT NULL,
  request_sha256 VARCHAR(64) NOT NULL,
  blueprint_id VARCHAR(36) NOT NULL,
  version INT NOT NULL,
  run_id VARCHAR(36) NOT NULL,
  created_at VARCHAR(40) NOT NULL,
  UNIQUE (owner_scope_key, client_request_id)
);

CREATE INDEX IF NOT EXISTS idx_workflow_blueprint_launches_run ON workflow_blueprint_launches(run_id);
