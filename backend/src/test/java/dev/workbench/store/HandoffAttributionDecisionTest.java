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
  void samePrefixUpstreamsUseTheirOwnSectionsNotWholePrompt() {
    String prefix = "A".repeat(300);
    String first = prefix + "END-FIRST";
    String second = prefix + "TAIL-SECOND";
    // 只有上游 A 的区段被保留；B 的区段整体缺失。
    String prompt =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-a\",\"result\":\""
            + first
            + "\"}]}";
    var firstDecision =
        HandoffAttributionStore.decideFirstCall(first, excerptOf(first), prompt, "node-a");
    var secondDecision =
        HandoffAttributionStore.decideFirstCall(second, excerptOf(second), prompt, "node-b");
    assertEquals("INJECTED_FULL", firstDecision.status());
    assertEquals(first.length(), firstDecision.injectedChars());
    assertEquals("DROPPED_BY_COMPACTION", secondDecision.status());
    assertEquals(0, secondDecision.injectedChars(), "共享前缀不得从另一条边的区段串入");
  }

  @Test
  void truncatedSectionNeverBorrowsTextFromFollowingMessage() {
    String full = "B".repeat(318);
    // 本行 result 只有 10 字符即被字面换行截断；下一行才是完整的 318 字符共享正文。
    String prompt =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + full.substring(0, 10)
            + "\n"
            + full
            + "\"}]}";
    var decision = HandoffAttributionStore.decideFirstCall(full, excerptOf(full), prompt, "node-b");
    assertEquals("DROPPED_BY_COMPACTION", decision.status());
    assertEquals(0, decision.injectedChars(), "后续消息的 318 字符不得计入上一条边");
  }

  @Test
  void truncatedSectionCountsOnlyItsOwnThirtyCharacterPrefix() {
    String full = "A".repeat(30) + "C".repeat(300);
    String prompt =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + full.substring(0, 30)
            + "\n"
            + full.substring(30)
            + "\"}]}";
    var decision = HandoffAttributionStore.decideFirstCall(full, excerptOf(full), prompt, "node-b");
    assertEquals("INJECTED_COMPACTED", decision.status());
    assertEquals(30, decision.injectedChars(), "只计本行保留的 30 字符，不能加上后续 300 字符");
  }

  @Test
  void sectionRetentionHonoursTwentyThreeAndTwentyFourCharacterBoundary() {
    String full = "P".repeat(100) + "UNIQUE-TAIL";
    String prompt23 =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-1\",\"result\":\""
            + full.substring(0, 23)
            + "\"}]}";
    String prompt24 =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-1\",\"result\":\""
            + full.substring(0, 24)
            + "\"}]}";
    var decision23 =
        HandoffAttributionStore.decideFirstCall(full, excerptOf(full), prompt23, "node-1");
    var decision24 =
        HandoffAttributionStore.decideFirstCall(full, excerptOf(full), prompt24, "node-1");
    assertEquals("DROPPED_BY_COMPACTION", decision23.status());
    assertEquals(0, decision23.injectedChars());
    assertEquals("INJECTED_COMPACTED", decision24.status());
    assertEquals(24, decision24.injectedChars());
  }

  @Test
  void sectionMiddleWindowIsCountedWithinItsOwnSection() {
    String middle = "MIDDLE-WINDOW-UNIQUE-0123456789";
    String full = "A".repeat(100) + middle + "B".repeat(100);
    String prompt =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-1\",\"result\":\""
            + middle
            + "\"}]}";
    var decision =
        HandoffAttributionStore.decideFirstCall(full, excerptOf(full), prompt, "node-1");
    assertEquals("INJECTED_COMPACTED", decision.status());
    assertEquals(middle.length(), decision.injectedChars());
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
