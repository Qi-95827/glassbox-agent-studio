package dev.workbench.store;

import dev.workbench.domain.WorkbenchTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 交接上下文归因与载荷清理凭证。
 *
 * <p>归因行在接收尝试认领的同一事务内预插：此时还没有模型调用，因此状态固定为
 * {@code ACCEPTED_NO_MODEL_CALL}，注入字符为 0。首调绑定（{@code INJECTED_FULL} 等）需要模型适配层回调，
 * 本迭代尚未接线——这一点必须在报告与接口文案中如实标注，不能把「已认领」伪装成「已注入」。
 */
@Component
public class HandoffAttributionStore {
  private final JdbcTemplate jdbc;

  public HandoffAttributionStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** 接收尝试认领时预插；重复调用不覆盖已有行（后续调用不得覆盖首调）。 */
  public void accept(String receiverAttemptId, String dependencyNodeId, String runId, int rawChars) {
    accept(receiverAttemptId, dependencyNodeId, runId, rawChars, null);
  }

  /**
   * 预插归因并记录上游正文摘录（最多 200 字符）。
   *
   * <p>摘录只用于首调命中判定：最终提示词包含摘录即视为完整注入，否则视为被压缩丢弃；
   * 小比例改写无法从摘录可靠区分，因此不会伪造 {@code INJECTED_COMPACTED}。
   */
  public void accept(
      String receiverAttemptId,
      String dependencyNodeId,
      String runId,
      int rawChars,
      String upstreamText) {
    Integer existing =
        jdbc.queryForObject(
            "select count(*) from workflow_handoff_context_attributions"
                + " where receiver_attempt_id = ? and dependency_node_id = ?",
            Integer.class,
            receiverAttemptId,
            dependencyNodeId);
    if (existing != null && existing > 0) return;
    String now = WorkbenchTime.now();
    jdbc.update(
        "insert into workflow_handoff_context_attributions(receiver_attempt_id,"
            + " dependency_node_id, run_id, model_call_id, attribution_status, raw_chars,"
            + " injected_chars, estimated_tokens, excerpt_preview, created_at, updated_at)"
            + " values (?,?,?,null,'ACCEPTED_NO_MODEL_CALL',?,0,null,?,?,?)",
        receiverAttemptId,
        dependencyNodeId,
        runId,
        Math.max(0, rawChars),
        excerpt(upstreamText),
        now,
        now);
  }

  /**
   * 摘录上限固定 200 字符；**先对完整文本脱敏再截取**，避免密钥/令牌落在归因表或透视接口里。
   *
   * <p>JSON 走 {@code JsonLeafMasker} 的叶子脱敏与截断（失败自动回退文本脱敏），非 JSON 走
   * {@code SensitiveDataMasker} 的凭据规则；两者都只会返回掩码后的文本。
   */
  static String excerpt(String upstreamText) {
    if (upstreamText == null || upstreamText.isBlank()) return null;
    var masked =
        dev.workbench.framework.trace.JsonLeafMasker.maskAndTruncate(
            MASK_JSON, upstreamText, 200);
    String text = masked.text();
    if (text == null || text.isBlank()) return null;
    String stripped = text.strip();
    return stripped.length() <= 200 ? stripped : stripped.substring(0, 200);
  }

  private static final com.fasterxml.jackson.databind.ObjectMapper MASK_JSON =
      new com.fasterxml.jackson.databind.ObjectMapper();

  /**
   * 首调判定结果：状态与本次实际注入的字符数（估算 token 由字符数换算）。
   *
   * <p>「完整注入」= 提示词包含完整摘录；「部分注入」= 只包含较短的可见前缀（按最长命中前缀近似保留量）；
   * 两者都不命中 = 被压缩丢弃。这是近似判定，不解析压缩器内部区间，因此不声称精确。
   */
  record FirstCallDecision(String status, int injectedChars) {
    Integer estimatedTokens() {
      return injectedChars <= 0 ? 0 : (int) Math.ceil(injectedChars / 4.0);
    }
  }

  private static final int[] COMPACTED_PREFIX_STEPS = {120, 80, 40, 20};

  static FirstCallDecision decideFirstCall(String excerpt, String promptText) {
    if (excerpt == null || excerpt.isBlank() || promptText == null || promptText.isBlank())
      return new FirstCallDecision("DROPPED_BY_COMPACTION", 0);
    if (promptText.contains(excerpt)) return new FirstCallDecision("INJECTED_FULL", excerpt.length());
    for (int step : COMPACTED_PREFIX_STEPS) {
      if (excerpt.length() <= step) continue;
      String prefix = excerpt.substring(0, step);
      if (promptText.contains(prefix)) return new FirstCallDecision("INJECTED_COMPACTED", step);
    }
    return new FirstCallDecision("DROPPED_BY_COMPACTION", 0);
  }

  /**
   * 逐边判定：优先用该边**完整正文**命中，而不是 200 字摘录。
   *
   * <p>同前缀双上游各查各的正文，互不串边；未整体命中时，按该边正文与最终提示词的**公共子串覆盖**统计实际保留字符：
   * 压缩器保留中段窗口时同样计入（不再假设只保留前缀），任一连续命中不足 24 字符的碎片不计，避免通用套话虚增。
   */
  static FirstCallDecision decideFirstCall(String fullText, String excerpt, String promptText) {
    if (promptText == null || promptText.isBlank())
      return new FirstCallDecision("DROPPED_BY_COMPACTION", 0);
    if (fullText == null || fullText.isBlank()) return decideFirstCall(excerpt, promptText);
    if (promptText.contains(fullText))
      return new FirstCallDecision("INJECTED_FULL", fullText.length());
    int retained = retainedChars(fullText, promptText);
    return retained >= MIN_RETAINED_RUN
        ? new FirstCallDecision("INJECTED_COMPACTED", retained)
        : new FirstCallDecision("DROPPED_BY_COMPACTION", 0);
  }

  /** 连续命中少于此长度的碎片视为通用套话，不计入保留字符。 */
  private static final int MIN_RETAINED_RUN = 24;

  /** 生产路径按依赖节点分段判定：只在自身交付区段内统计，绝不拿整份提示词搜索。 */
  static FirstCallDecision decideFirstCall(
      String fullText, String excerpt, String promptText, String dependencyNodeId) {
    if (dependencyNodeId == null || dependencyNodeId.isBlank())
      return decideFirstCall(fullText, excerpt, promptText);
    String section = sectionText(promptText, dependencyNodeId);
    if (section == null) return new FirstCallDecision("DROPPED_BY_COMPACTION", 0);
    return decideFirstCall(fullText, excerpt, section);
  }

  private static final com.fasterxml.jackson.databind.ObjectMapper PROMPT_JSON =
      new com.fasterxml.jackson.databind.ObjectMapper();

  /**
   * 取该依赖在最终提示词中的独立交付区段。
   *
   * <p>正常输入是调度器序列化的 StepInput JSON，按 {@code dependencies[].dependencyNodeId} 精确取 {@code result}；
   * 压缩/截断导致 JSON 不可解析时按标记截取到下一个依赖标记，标记已丢失则返回 null（宁可判 0，也不跨边借用）。
   */
  private static String sectionText(String promptText, String dependencyNodeId) {
    if (promptText == null || promptText.isBlank()) return null;
    try {
      var root = PROMPT_JSON.readTree(promptText);
      var dependencies = root.path("dependencies");
      if (dependencies.isArray()) {
        for (var dependency : dependencies) {
          if (dependencyNodeId.equals(dependency.path("dependencyNodeId").asText())) {
            var result = dependency.get("result");
            return result == null || result.isNull() ? "" : result.asText();
          }
        }
      }
    } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
      // 压缩后可能不再是合法 JSON，走标记截取。
    }
    String marker = "\"dependencyNodeId\":\"" + dependencyNodeId + "\"";
    int start = promptText.indexOf(marker);
    if (start < 0) return null;
    // 调度器的 StepInput JSON 是单行；回退截取绝不能越过当前行的字面换行进入下一条消息。
    int lineEnd = firstLineBreak(promptText, start);
    int nextMarker = promptText.indexOf("\"dependencyNodeId\":\"", start + marker.length());
    int end = promptText.length();
    if (lineEnd >= 0) end = Math.min(end, lineEnd);
    if (nextMarker > start) end = Math.min(end, nextMarker);
    String section = promptText.substring(start, end);
    int resultKey = section.indexOf("\"result\":");
    if (resultKey < 0) return null;
    int quote = section.indexOf('"', resultKey + "\"result\":".length());
    if (quote < 0) return null;
    String raw = section.substring(quote);
    try {
      return PROMPT_JSON.readValue(raw, String.class);
    } catch (java.io.IOException failed) {
      // 截断导致字符串未闭合：只在当前单行内解码已保留的前缀，不把后续字段/消息算进来。
      return decodeJsonStringPrefix(raw);
    }
  }

  private static int firstLineBreak(String text, int from) {
    int lineFeed = text.indexOf('\n', from);
    int carriage = text.indexOf('\r', from);
    if (lineFeed < 0) return carriage;
    if (carriage < 0) return lineFeed;
    return Math.min(lineFeed, carriage);
  }

  /** 解码以引号开头、可能因截断未闭合的 JSON 字符串；遇到未转义引号或文本末尾停止。 */
  private static String decodeJsonStringPrefix(String raw) {
    if (raw == null || raw.isEmpty() || raw.charAt(0) != '"') return "";
    var decoded = new StringBuilder();
    for (int index = 1; index < raw.length(); index++) {
      char current = raw.charAt(index);
      if (current == '"') break;
      if (current != '\\' || index + 1 >= raw.length()) {
        decoded.append(current);
        continue;
      }
      char escaped = raw.charAt(++index);
      switch (escaped) {
        case '"' -> decoded.append('"');
        case '\\' -> decoded.append('\\');
        case '/' -> decoded.append('/');
        case 'b' -> decoded.append('\b');
        case 'f' -> decoded.append('\f');
        case 'n' -> decoded.append('\n');
        case 'r' -> decoded.append('\r');
        case 't' -> decoded.append('\t');
        case 'u' -> {
          if (index + 4 < raw.length()) {
            try {
              decoded.append((char) Integer.parseInt(raw.substring(index + 1, index + 5), 16));
              index += 4;
            } catch (NumberFormatException invalid) {
              decoded.append("\\u");
            }
          } else {
            decoded.append("\\u");
          }
        }
        default -> decoded.append(escaped);
      }
    }
    return decoded.toString();
  }

  /**
   * 用后缀自动机求 {@code fullText} 中被 {@code prompt} 覆盖的字符数。
   *
   * <p>对提示词每个位置取「以该位置结尾、且是 fullText 子串」的最长匹配，把该匹配在 fullText 中的出现区间标记为已保留；
   * 区间并集大小即实际保留字符数。中段窗口、前后拼接都能计入，且不会把同一段字符重复计数。
   */
  private static int retainedChars(String fullText, String promptText) {
    int n = fullText.length();
    if (n < MIN_RETAINED_RUN) return 0;
    int capacity = Math.max(2, n * 2 + 1);
    int[] link = new int[capacity];
    int[] length = new int[capacity];
    int[] firstEnd = new int[capacity];
    var transitions = new java.util.ArrayList<java.util.Map<Integer, Integer>>(capacity);
    for (int i = 0; i < capacity; i++) transitions.add(new java.util.HashMap<>());
    link[0] = -1;
    int size = 1;
    int last = 0;
    for (int index = 0; index < n; index++) {
      int symbol = fullText.charAt(index);
      int current = size++;
      length[current] = length[last] + 1;
      firstEnd[current] = index;
      int cursor = last;
      while (cursor != -1 && !transitions.get(cursor).containsKey(symbol)) {
        transitions.get(cursor).put(symbol, current);
        cursor = link[cursor];
      }
      if (cursor == -1) {
        link[current] = 0;
      } else {
        int next = transitions.get(cursor).get(symbol);
        if (length[cursor] + 1 == length[next]) {
          link[current] = next;
        } else {
          int clone = size++;
          length[clone] = length[cursor] + 1;
          firstEnd[clone] = firstEnd[next];
          transitions.set(clone, new java.util.HashMap<>(transitions.get(next)));
          link[clone] = link[next];
          while (cursor != -1 && transitions.get(cursor).getOrDefault(symbol, -1) == next) {
            transitions.get(cursor).put(symbol, clone);
            cursor = link[cursor];
          }
          link[next] = clone;
          link[current] = clone;
        }
      }
      last = current;
    }
    int[] diff = new int[n + 1];
    int state = 0;
    int matched = 0;
    for (int index = 0; index < promptText.length(); index++) {
      int symbol = promptText.charAt(index);
      while (state != 0 && !transitions.get(state).containsKey(symbol)) {
        state = link[state];
        matched = Math.min(matched, length[state]);
      }
      var next = transitions.get(state).get(symbol);
      if (next == null) {
        state = 0;
        matched = 0;
        continue;
      }
      state = next;
      matched++;
      if (matched >= MIN_RETAINED_RUN) {
        int end = firstEnd[state];
        int start = end - matched + 1;
        if (start >= 0 && end < n) {
          diff[start]++;
          diff[end + 1]--;
        }
      }
    }
    int covered = 0;
    int active = 0;
    for (int index = 0; index < n; index++) {
      active += diff[index];
      if (active > 0) covered++;
    }
    return covered;
  }

  /** 兼容旧断言：只返回状态。 */
  static String decideFirstCallStatus(String excerpt, String promptText) {
    return decideFirstCall(excerpt, promptText).status();
  }

  /**
   * 首次模型调用后回写归因：把该 Agent 的尝试行从「已认领未调模型」推进到实际注入状态。
   *
   * <p>尝试通过 {@code agent_id} 反查（一个 Agent 实例只对应一次尝试），只更新仍为
   * {@code ACCEPTED_NO_MODEL_CALL} 的行，重复调用不会覆盖已绑定的首调。注入字符按判定结果写入，
   * 估算 token 以「4 字符约 1 token」的保守换算写入 {@code estimated_tokens}，仅用于展示量级。
   */
  public int bindFirstModelCall(String agentId, String modelCallId, String promptText) {
    return bindFirstModelCall(agentId, modelCallId, promptText, java.util.Map.of());
  }

  /**
   * 逐边绑定：{@code fullTexts} 为依赖节点 → 该边完整正文；缺失时回退摘录判定。
   *
   * <p>只推进仍为 {@code ACCEPTED_NO_MODEL_CALL} 的行，重复调用不覆盖首调。
   */
  public int bindFirstModelCall(
      String agentId,
      String modelCallId,
      String promptText,
      java.util.Map<String, String> fullTexts) {
    if (agentId == null || modelCallId == null) return 0;
    var attempts =
        jdbc.queryForList(
            "select id from workflow_attempts where agent_id = ?", String.class, agentId);
    if (attempts.isEmpty()) return 0;
    String attemptId = attempts.getFirst();
    int updated = 0;
    for (var row : attributionsById(attemptId)) {
      if (!"ACCEPTED_NO_MODEL_CALL".equals(row.status())) continue;
      String fullText =
          fullTexts == null ? null : fullTexts.get(row.dependencyNodeId());
      var decision =
          decideFirstCall(fullText, row.excerptPreview(), promptText, row.dependencyNodeId());
      int injected = "INJECTED_FULL".equals(decision.status()) ? row.rawChars() : decision.injectedChars();
      updated +=
          jdbc.update(
              "update workflow_handoff_context_attributions set model_call_id = ?,"
                  + " attribution_status = ?, injected_chars = ?, estimated_tokens = ?, updated_at = ?"
                  + " where receiver_attempt_id = ? and dependency_node_id = ?"
                  + " and attribution_status = 'ACCEPTED_NO_MODEL_CALL'",
              modelCallId,
              decision.status(),
              injected,
              decision.estimatedTokens(),
              WorkbenchTime.now(),
              attemptId,
              row.dependencyNodeId());
    }
    return updated;
  }

  /** 一条归因行；{@code modelCallId} 为空表示尚未绑定模型调用。 */
  public record AttributionRow(
      String receiverAttemptId,
      String dependencyNodeId,
      String runId,
      String modelCallId,
      String status,
      int rawChars,
      int injectedChars,
      Integer estimatedTokens,
      String excerptPreview,
      String createdAt,
      String updatedAt) {}

  public List<AttributionRow> attributions(String runId) {
    return jdbc.query(
        "select receiver_attempt_id, dependency_node_id, run_id, model_call_id, attribution_status,"
            + " raw_chars, injected_chars, estimated_tokens, excerpt_preview, created_at, updated_at"
            + " from workflow_handoff_context_attributions where run_id = ?",
        (resultSet, index) ->
            new AttributionRow(
                resultSet.getString("receiver_attempt_id"),
                resultSet.getString("dependency_node_id"),
                resultSet.getString("run_id"),
                resultSet.getString("model_call_id"),
                resultSet.getString("attribution_status"),
                resultSet.getInt("raw_chars"),
                resultSet.getInt("injected_chars"),
                (Integer) resultSet.getObject("estimated_tokens"),
                resultSet.getString("excerpt_preview"),
                resultSet.getString("created_at"),
                resultSet.getString("updated_at")),
        runId);
  }

  /** 某次接收尝试对某个依赖的归因；缺失时返回空。 */
  public java.util.Optional<AttributionRow> attribution(
      String receiverAttemptId, String dependencyNodeId) {
    return attributionsById(receiverAttemptId).stream()
        .filter(row -> row.dependencyNodeId().equals(dependencyNodeId))
        .findFirst();
  }

  private List<AttributionRow> attributionsById(String receiverAttemptId) {
    return jdbc.query(
        "select receiver_attempt_id, dependency_node_id, run_id, model_call_id, attribution_status,"
            + " raw_chars, injected_chars, estimated_tokens, excerpt_preview, created_at, updated_at"
            + " from workflow_handoff_context_attributions where receiver_attempt_id = ?",
        (resultSet, index) ->
            new AttributionRow(
                resultSet.getString("receiver_attempt_id"),
                resultSet.getString("dependency_node_id"),
                resultSet.getString("run_id"),
                resultSet.getString("model_call_id"),
                resultSet.getString("attribution_status"),
                resultSet.getInt("raw_chars"),
                resultSet.getInt("injected_chars"),
                (Integer) resultSet.getObject("estimated_tokens"),
                resultSet.getString("excerpt_preview"),
                resultSet.getString("created_at"),
                resultSet.getString("updated_at")),
        receiverAttemptId);
  }

  /** 写入逐调用清理凭证；同一调用重复清理不产生新凭证。 */
  public boolean recordPurge(String modelCallId, String runId) {
    if (purged(modelCallId)) return false;
    int inserted =
        jdbc.update(
            "insert into model_call_payload_purges(model_call_id, run_id, purged_at)"
                + " values (?,?,?)",
            modelCallId,
            runId,
            WorkbenchTime.now());
    return inserted == 1;
  }

  public boolean purged(String modelCallId) {
    var count =
        jdbc.queryForObject(
            "select count(*) from model_call_payload_purges where model_call_id = ?",
            Integer.class,
            modelCallId);
    return count != null && count > 0;
  }

  public Map<String, String> purges(String runId) {
    var result = new java.util.LinkedHashMap<String, String>();
    jdbc.query(
        "select model_call_id, purged_at from model_call_payload_purges where run_id = ?",
        resultSet -> {
          result.put(resultSet.getString("model_call_id"), resultSet.getString("purged_at"));
        },
        runId);
    return Map.copyOf(result);
  }

  /** 只用于测试：清空某运行的归因与凭证。 */
  public void deleteRun(String runId) {
    jdbc.update("delete from workflow_handoff_context_attributions where run_id = ?", runId);
    jdbc.update("delete from model_call_payload_purges where run_id = ?", runId);
  }
}
