package dev.workbench.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

/** 逐边精确归因：同前缀双上游各查各的完整正文，不再用 200 字摘录互相串边。 */
class HandoffAttributionDecisionTest {
  private static String excerptOf(String text) {
    return text.length() <= 200 ? text : text.substring(0, 200);
  }

  @Test
  void samePrefixUpstreamsDoNotShareFullAttribution() {
    String prefix = "A".repeat(300);
    String first = prefix + "END-FIRST";
    String second = prefix + "TAIL-SECOND";
    String prompt = "前置上下文\n" + first + "\n结束";
    var firstDecision =
        HandoffAttributionStore.decideFirstCall(first, excerptOf(first), prompt);
    var secondDecision =
        HandoffAttributionStore.decideFirstCall(second, excerptOf(second), prompt);
    assertEquals("INJECTED_FULL", firstDecision.status());
    assertEquals(first.length(), firstDecision.injectedChars());
    assertNotEquals("INJECTED_FULL", secondDecision.status(), "另一条边不得因同前缀被判全量");
    assertEquals("INJECTED_COMPACTED", secondDecision.status());
    assertEquals(300, secondDecision.injectedChars(), "只保留真正出现在提示词里的前缀");
  }

  @Test
  void longTextPresenceIsDecidedByFullBodyNotTwoHundredCharExcerpt() {
    String full = "X".repeat(500);
    String prompt = "只有摘录：" + excerptOf(full);
    var decision = HandoffAttributionStore.decideFirstCall(full, excerptOf(full), prompt);
    assertEquals("INJECTED_COMPACTED", decision.status());
    assertEquals(200, decision.injectedChars());
  }

  @Test
  void middleWindowRetentionIsCountedExactlyNotAsPrefix() {
    String middle = "MIDDLE-WINDOW-UNIQUE-0123456789";
    String full = "A".repeat(100) + middle + "B".repeat(100);
    String prompt = "压缩头\n" + middle + "\n压缩尾";
    var decision = HandoffAttributionStore.decideFirstCall(full, excerptOf(full), prompt);
    assertEquals("INJECTED_COMPACTED", decision.status());
    assertEquals(middle.length(), decision.injectedChars(), "中段窗口必须按实际命中字符计入");
  }

  @Test
  void droppedEdgeHasZeroCharactersAndZeroTokens() {
    var decision =
        HandoffAttributionStore.decideFirstCall("完整正文", "完整正", "提示词里没有这条边");
    assertEquals("DROPPED_BY_COMPACTION", decision.status());
    assertEquals(0, decision.injectedChars());
    assertEquals(0, decision.estimatedTokens());
  }

  @Test
  void exactFullBodyMatchKeepsWholeCharacterCount() {
    String full = "Y".repeat(1234);
    var decision = HandoffAttributionStore.decideFirstCall(full, excerptOf(full), full + "\n");
    assertEquals("INJECTED_FULL", decision.status());
    assertEquals(1234, decision.injectedChars());
    assertEquals(309, decision.estimatedTokens(), "4 字符≈1 token 向上取整");
  }
}
