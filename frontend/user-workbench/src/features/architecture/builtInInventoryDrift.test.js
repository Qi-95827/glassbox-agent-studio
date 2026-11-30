import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { ALL_ARCHITECTURE_TOPICS } from './architectureCatalog';
import {
  ARCHUNIT_GUARD_RULES,
  BUILT_IN_SYSTEM_CHECKS,
  BUILT_IN_TEMPLATE_AGENTS,
  BUILT_IN_TOOLS_INVENTORY,
  BUILT_IN_WORKFLOW_TEMPLATES,
  MIGRATION_MILESTONES,
  RUNTIME_ENGINES_INVENTORY,
  SAFETY_GUARD_CLASSES
} from './builtInInventoryCatalog';
import { SAFETY_MAIN_TOPICS, SAFETY_SUB_TOPICS } from './safetyArchitectureCatalog';

const THIS_DIR = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(THIS_DIR, '../../../../..');

function repoFileExists(relativePath) {
  return fs.existsSync(path.join(REPO_ROOT, relativePath));
}

describe('Built-in internals & safety catalog source-truth drift guard', () => {
  it('verifies every declared Java sourcePath exists on disk', () => {
    const allPaths = new Set();

    for (const topic of [...SAFETY_MAIN_TOPICS, ...SAFETY_SUB_TOPICS]) {
      for (const node of Object.values(topic.nodes)) {
        for (const detail of node.classDetails ?? []) {
          allPaths.add(detail.sourcePath);
        }
      }
    }
    for (const tool of BUILT_IN_TOOLS_INVENTORY) {
      for (const src of tool.sourcePaths) allPaths.add(src);
    }
    for (const agent of BUILT_IN_TEMPLATE_AGENTS) allPaths.add(agent.sourcePath);
    for (const tpl of BUILT_IN_WORKFLOW_TEMPLATES) allPaths.add(tpl.sourcePath);
    for (const chk of BUILT_IN_SYSTEM_CHECKS) allPaths.add(chk.sourcePath);
    for (const guard of SAFETY_GUARD_CLASSES) allPaths.add(guard.sourcePath);
    for (const rule of ARCHUNIT_GUARD_RULES) allPaths.add(rule.sourcePath);
    for (const engine of RUNTIME_ENGINES_INVENTORY) allPaths.add(engine.sourcePath);

    expect(allPaths.size).toBeGreaterThanOrEqual(35);
    const missing = [...allPaths].filter(rel => !repoFileExists(rel));
    expect(missing).toEqual([]);
  });

  it('lists only real physical tables present in both H2 and PG migration scripts', () => {
    const tableNames = dir => {
      const files = fs
        .readdirSync(path.join(REPO_ROOT, dir))
        .filter(name => name.endsWith('.sql'));
      const names = new Set();
      for (const file of files) {
        const sql = fs.readFileSync(path.join(REPO_ROOT, dir, file), 'utf8');
        for (const match of sql.matchAll(
          /CREATE TABLE(?:\s+IF NOT EXISTS)?\s+([A-Za-z0-9_]+)/gi
        )) {
          names.add(match[1].toLowerCase());
        }
      }
      return names;
    };
    const h2 = tableNames('backend/src/main/resources/db/migration');
    const pg = tableNames('backend/src/main/resources/db/migration-pg');
    for (const milestone of MIGRATION_MILESTONES) {
      for (const table of milestone.keyTables) {
        expect(table, `non-physical table name in ${milestone.id}`).toMatch(
          /^[a-z][a-z0-9_]*$/
        );
        expect(h2.has(table), `${milestone.id} table ${table} missing in H2`).toBe(true);
        expect(pg.has(table), `${milestone.id} table ${table} missing in PG`).toBe(true);
      }
    }
  });

  it('covers every ToolKind enum constant defined in backend ToolKind.java', () => {
    const toolKindSource = fs.readFileSync(
      path.join(REPO_ROOT, 'backend/src/main/java/dev/workbench/domain/ToolKind.java'),
      'utf8'
    );
    const enumConstants = [...toolKindSource.matchAll(/^\s+([A-Z0-9_]+)\s*\(/gm)].map(m => m[1]);
    const catalogKinds = BUILT_IN_TOOLS_INVENTORY.map(item => item.toolKind);

    expect(enumConstants.length).toBeGreaterThanOrEqual(8);
    expect([...catalogKinds].sort()).toEqual([...enumConstants].sort());
  });

  it('verifies every listed ArchUnit rule name exists in ArchitectureGuardTest.java', () => {
    const guardTestSource = fs.readFileSync(
      path.join(
        REPO_ROOT,
        'backend/src/test/java/dev/workbench/architecture/ArchitectureGuardTest.java'
      ),
      'utf8'
    );
    for (const rule of ARCHUNIT_GUARD_RULES) {
      expect(guardTestSource).toContain(rule.ruleName);
    }
    expect(ARCHUNIT_GUARD_RULES.length).toBe(9);
  });

  it('verifies all cross-diagram topic and node anchors resolve cleanly', () => {
    const topicById = new Map(ALL_ARCHITECTURE_TOPICS.map(topic => [topic.id, topic]));

    for (const topic of [...SAFETY_MAIN_TOPICS, ...SAFETY_SUB_TOPICS]) {
      expect(topicById.has(topic.id)).toBe(true);
      for (const node of Object.values(topic.nodes)) {
        if (node.drillTo) {
          expect(topicById.has(node.drillTo)).toBe(true);
        }
      }
    }

    const linkedItems = [
      ...BUILT_IN_TOOLS_INVENTORY,
      ...SAFETY_GUARD_CLASSES,
      ...RUNTIME_ENGINES_INVENTORY
    ];
    for (const item of linkedItems) {
      const targetTopic = topicById.get(item.linkedTopicId);
      expect(targetTopic, `Missing linked topic ${item.linkedTopicId}`).toBeDefined();
      expect(
        targetTopic?.nodes?.[item.linkedNodeId],
        `Missing linked node ${item.linkedNodeId} in ${item.linkedTopicId}`
      ).toBeDefined();
    }
  });
});
