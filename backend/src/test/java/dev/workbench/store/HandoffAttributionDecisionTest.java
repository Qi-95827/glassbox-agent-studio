package dev.workbench.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** 首调归因判定的纯函数：摘录裁剪与「完整注入 / 被压缩丢弃」两种可靠结论。 */
class HandoffAttributionDecisionTest {
  @Test
  void excerptIsMaskedBeforeTruncation() {
    String json =
        "{\"api_key\":\"sk-live-1234567890\",\"Authorization\":\"Bearer tok-abcdef\","
            + "\"note\":\"ok\"}";
    String masked = HandoffAttributionStore.excerpt(json);
    org.junit.jupiter.api.Assertions.assertFalse(masked.contains("sk-live-1234567890"));
    org.junit.jupiter.api.Assertions.assertFalse(masked.contains("tok-abcdef"));
    org.junit.jupiter.api.Assertions.assertTrue(masked.contains("***MASKED***"));

    String text = "Authorization: Bearer sk-test-abcdef\n其余正文";
    String textMasked = HandoffAttributionStore.excerpt(text);
    org.junit.jupiter.api.Assertions.assertFalse(textMasked.contains("sk-test-abcdef"));
  }

  @Test
  void excerptIsTrimmedAndCapped() {
    assertNull(HandoffAttributionStore.excerpt(null));
    assertNull(HandoffAttributionStore.excerpt("   "));
    assertEquals("abc", HandoffAttributionStore.excerpt("  abc  "));
    assertEquals(200, HandoffAttributionStore.excerpt("x".repeat(500)).length());
  }

  @Test
  void fullInjectionWhenPromptContainsExcerpt() {
    assertEquals(
        "INJECTED_FULL",
        HandoffAttributionStore.decideFirstCallStatus("前置结果正文", "系统提示\n前置结果正文\n用户目标"));
    var decision =
        HandoffAttributionStore.decideFirstCall("前置结果正文", "系统提示\n前置结果正文\n用户目标");
    assertEquals(6, decision.injectedChars());
    assertEquals(2, decision.estimatedTokens(), "按 4 字符约 1 token 向上取整");
  }

  @Test
  void partiallyRetainedExcerptIsCompactedNotDropped() {
    String excerpt = "长".repeat(200);
    String prompt = "系统提示\n" + excerpt.substring(0, 80) + "\n用户目标";
    var decision = HandoffAttributionStore.decideFirstCall(excerpt, prompt);
    assertEquals("INJECTED_COMPACTED", decision.status(), "只保留可见前缀时应判为部分注入");
    assertEquals(80, decision.injectedChars(), "保留量按最长命中前缀近似");
    assertEquals(20, decision.estimatedTokens());
  }

  @Test
  void droppedWhenExcerptMissingOrUnavailable() {
    assertEquals(
        "DROPPED_BY_COMPACTION",
        HandoffAttributionStore.decideFirstCallStatus("前置结果正文", "只保留了目标"));
    assertEquals("DROPPED_BY_COMPACTION", HandoffAttributionStore.decideFirstCallStatus(null, "任意"));
    assertEquals("DROPPED_BY_COMPACTION", HandoffAttributionStore.decideFirstCallStatus("摘录", "  "));
    assertEquals(0, HandoffAttributionStore.decideFirstCall(null, "任意").estimatedTokens());
  }
}
