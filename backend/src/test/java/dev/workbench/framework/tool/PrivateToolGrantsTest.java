package dev.workbench.framework.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.AgentRole;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 私有写入工具的路径模式与写集/扩展名求交：只收窄、绝不扩大。 */
class PrivateToolGrantsTest {
  private static final ObjectMapper JSON = new ObjectMapper();

  private static PrivateToolSpec writeSpec(List<String> extensions, String config) {
    return PrivateToolSpec.parse(
        JSON,
        "tool-w",
        "写入工具",
        "测试",
        "WRITE",
        PrivateToolSpec.PROTOCOL_V2,
        "HIGH",
        write(extensions),
        config,
        null);
  }

  private static String write(List<String> values) {
    try {
      return JSON.writeValueAsString(values);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void patternsNarrowWriteGrantsButNeverReads() {
    var spec = writeSpec(List.of(".java"), "{\"allowedPathPatterns\":[\"src/**/*.java\"]}");
    var resolution =
        PrivateToolGrants.resolve(
            AgentRole.CODER,
            List.of(spec),
            List.of("README.md", "src/a/java/App.java"),
            List.of("README.md", "src/a/java/App.java", "docs/b/java/Other.java"));
    assertEquals(1, resolution.granted().size());
    assertEquals(
        List.of("src/a/java/App.java"),
        resolution.granted().getFirst().allowedPaths(),
        "仅保留同时命中写集、扩展名与模式的文件");
  }

  @Test
  void writeGrantWithoutMatchingPatternIsCropped() {
    var spec = writeSpec(List.of(".java"), "{\"allowedPathPatterns\":[\"src/**\"]}");
    var resolution =
        PrivateToolGrants.resolve(
            AgentRole.CODER, List.of(spec), List.of(), List.of("docs/App.java"));
    assertTrue(resolution.granted().isEmpty());
    assertEquals("NO_MATCHING_WRITE_FILE", resolution.cropped().getFirst().reasonCode());
  }

  @Test
  void readSetFilesNeverEnterWriteGrants() {
    var spec = writeSpec(List.of(".java"), null);
    var resolution =
        PrivateToolGrants.resolve(
            AgentRole.CODER,
            List.of(spec),
            List.of("src/ReadOnly.java", "src/Editable.java"),
            List.of("src/Editable.java"));
    assertEquals(
        List.of("src/Editable.java"),
        resolution.granted().getFirst().allowedPaths(),
        "只出现在读集中的文件绝不能进入写授权");
  }

  @Test
  void emptyPatternsPreserveHistoricalBehavior() {
    var spec = writeSpec(List.of(".java"), null);
    var resolution =
        PrivateToolGrants.resolve(
            AgentRole.CODER, List.of(spec), List.of(), List.of("docs/App.java"));
    assertEquals(List.of("docs/App.java"), resolution.granted().getFirst().allowedPaths());
  }

  @Test
  void filterPatternsIsPureNarrowingAndKeepsOrder() {
    List<String> paths = List.of("a.txt", "src/b.txt", "src/c.java");
    assertEquals(
        List.of("a.txt"), PrivateToolGrants.filterPatterns(paths, List.of("*.txt")));
    assertEquals(paths, PrivateToolGrants.filterPatterns(paths, List.of("src/**", "a.txt")));
    assertEquals(paths, PrivateToolGrants.filterPatterns(paths, List.of()));
    assertTrue(PrivateToolGrants.filterPatterns(paths, List.of("nope/**")).isEmpty());
  }
}
