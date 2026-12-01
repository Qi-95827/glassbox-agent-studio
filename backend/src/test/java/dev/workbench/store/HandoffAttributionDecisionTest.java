package dev.workbench.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.List;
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

  @Test
  void twoMessagesSplitAtResultColonNeverStitchIntoValidJson() {
    String full47 = "B".repeat(47);
    String msg1 = "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":";
    String msg2 = "\"" + full47 + "\"}]}";

    var byMessages =
        HandoffAttributionStore.decideFirstCall(
            full47, excerptOf(full47), List.of(msg1, msg2), "node-b");
    assertEquals("DROPPED_BY_COMPACTION", byMessages.status());
    assertEquals(0, byMessages.injectedChars(), "按消息隔离时，下一条消息正文绝不能补全上一条消息的 result");

    var byJoinedString =
        HandoffAttributionStore.decideFirstCall(
            full47, excerptOf(full47), msg1 + "\n" + msg2, "node-b");
    assertEquals("DROPPED_BY_COMPACTION", byJoinedString.status());
    assertEquals(0, byJoinedString.injectedChars(), "即使单串按换行拼接，也不得跨行 readTree 拼出合法 JSON");
  }

  @Test
  void trailingIncompleteEscapeStopsCountingBeforeThreshold() {
    String fullWithSlash = "A".repeat(23) + "\\" + "Z".repeat(50);
    String truncatedBackslash =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(23)
            + "\\";
    var slashDecision =
        HandoffAttributionStore.decideFirstCall(
            fullWithSlash, excerptOf(fullWithSlash), truncatedBackslash, "node-b");
    assertEquals("DROPPED_BY_COMPACTION", slashDecision.status());
    assertEquals(0, slashDecision.injectedChars(), "尾部孤立反斜杠不可证，绝不能凑成第 24 个字符");

    String fullWithUnicode = "A".repeat(23) + "\\u12" + "Z".repeat(50);
    String truncatedUnicode =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(23)
            + "\\u12";
    var unicodeDecision =
        HandoffAttributionStore.decideFirstCall(
            fullWithUnicode, excerptOf(fullWithUnicode), truncatedUnicode, "node-b");
    assertEquals("DROPPED_BY_COMPACTION", unicodeDecision.status());
    assertEquals(0, unicodeDecision.injectedChars(), "不完整 \\u 转义必须立即停计，不得输出字面 \\u");

    String truncatedHighSurrogate =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(23)
            + "\\uD83D";
    var surrogateDecision =
        HandoffAttributionStore.decideFirstCall(
            "A".repeat(23) + "\uD83D\uDE00" + "Z".repeat(50),
            excerptOf("A".repeat(23) + "\uD83D\uDE00"),
            truncatedHighSurrogate,
            "node-b");
    assertEquals("DROPPED_BY_COMPACTION", surrogateDecision.status());
    assertEquals(0, surrogateDecision.injectedChars(), "缺少低代理项的悬空高代理转义必须停计");

    // 完整可证的 \\ 转义应当计入第 24 个字符。
    String completeBackslash =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(23)
            + "\\\\";
    var completeDecision =
        HandoffAttributionStore.decideFirstCall(
            fullWithSlash, excerptOf(fullWithSlash), completeBackslash, "node-b");
    assertEquals("INJECTED_COMPACTED", completeDecision.status());
    assertEquals(24, completeDecision.injectedChars());

    // 24 个可证字符后跟孤立反斜杠：只计 24 个字符。
    String twentyFourPlusTrailingSlash =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(24)
            + "\\";
    var twentyFourDecision =
        HandoffAttributionStore.decideFirstCall(
            "A".repeat(24) + "\\" + "Z".repeat(50),
            excerptOf("A".repeat(24) + "\\"),
            twentyFourPlusTrailingSlash,
            "node-b");
    assertEquals("INJECTED_COMPACTED", twentyFourDecision.status());
    assertEquals(24, twentyFourDecision.injectedChars());
  }

  @Test
  void nullResultNeverBorrowsFollowingFieldValueOnTruncatedLine() {
    String full = "B".repeat(50);
    String truncated =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":null,\"other\":\""
            + full;
    var decision =
        HandoffAttributionStore.decideFirstCall(full, excerptOf(full), truncated, "node-b");
    assertEquals("DROPPED_BY_COMPACTION", decision.status());
    assertEquals(0, decision.injectedChars(), "result 为 null 时不得借用同对象后续字段的字符串值");
  }

  @Test
  void rawUnpairedSurrogatesStopCountingWhileCompleteRawEmojiCountsTwentyFive() {
    String emoji = "\uD83D\uDE00";
    String full = "A".repeat(23) + emoji + "Z".repeat(50);

    String loneRawHigh =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(23)
            + emoji.charAt(0);
    var highDecision =
        HandoffAttributionStore.decideFirstCall(full, excerptOf(full), loneRawHigh, "node-b");
    assertEquals("DROPPED_BY_COMPACTION", highDecision.status());
    assertEquals(0, highDecision.injectedChars(), "原始孤立高代理项必须立即停计，不能跨过 24 字符阈值");

    String loneRawLow =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(23)
            + emoji.charAt(1);
    var lowDecision =
        HandoffAttributionStore.decideFirstCall(
            "A".repeat(23) + emoji.charAt(1) + "Z".repeat(50),
            excerptOf(full),
            loneRawLow,
            "node-b");
    assertEquals("DROPPED_BY_COMPACTION", lowDecision.status());
    assertEquals(0, lowDecision.injectedChars(), "原始孤立低代理项必须立即停计");

    String completeRawEmoji =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(23)
            + emoji;
    var completeDecision =
        HandoffAttributionStore.decideFirstCall(full, excerptOf(full), completeRawEmoji, "node-b");
    assertEquals("INJECTED_COMPACTED", completeDecision.status());
    assertEquals(25, completeDecision.injectedChars(), "完整原始代理对应按 UTF-16 计为 25 字符");

    // 混合方向 1：原始高代理项 + Unicode 转义低代理项。
    String rawHighEscapedLow =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(23)
            + emoji.charAt(0)
            + "\\uDE00";
    var rawHighDecision =
        HandoffAttributionStore.decideFirstCall(full, excerptOf(full), rawHighEscapedLow, "node-b");
    assertEquals("INJECTED_COMPACTED", rawHighDecision.status());
    assertEquals(25, rawHighDecision.injectedChars(), "原始高代理 + 转义低代理应还原为完整 25 码元");

    // 混合方向 2：Unicode 转义高代理项 + 原始低代理项。
    String escapedHighRawLow =
        "{\"dependencies\":[{\"dependencyNodeId\":\"node-b\",\"result\":\""
            + "A".repeat(23)
            + "\\uD83D"
            + emoji.charAt(1);
    var escapedHighDecision =
        HandoffAttributionStore.decideFirstCall(full, excerptOf(full), escapedHighRawLow, "node-b");
    assertEquals("INJECTED_COMPACTED", escapedHighDecision.status());
    assertEquals(25, escapedHighDecision.injectedChars(), "转义高代理 + 原始低代理应还原为完整 25 码元");
  }
}
