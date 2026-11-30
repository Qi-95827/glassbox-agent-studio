package dev.workbench.framework.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.workbench.domain.AgentRole;
import dev.workbench.domain.ToolKind;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 私有工具声明契约：规范摘要、风险抬升、角色准入与 L2 配置校验。
 *
 * <p>这些断言是「预览与执行同源」的地基：任何一处放宽都会让声明越过角色权限。
 */
class PrivateToolSpecTest {
  private final ObjectMapper json = new ObjectMapper();

  private PrivateToolSpec spec(
      String executor, String risk, List<String> extensions, String config, Integer secret) {
    return PrivateToolSpec.parse(
        json,
        "tool-1",
        "示例工具",
        "用于测试",
        executor,
        PrivateToolSpec.PROTOCOL_V2,
        risk,
        write(extensions),
        config,
        secret);
  }

  private String write(List<String> values) {
    try {
      return json.writeValueAsString(values);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void writeExecutorForcesHighRiskEvenWhenDeclaredLow() {
    var read = spec("READ", "LOW", List.of(".java"), null, null);
    var write = spec("WRITE", "LOW", List.of(".java"), null, null);
    assertEquals(ToolRiskLevel.LOW, read.minimumRiskLevel());
    assertEquals(ToolRiskLevel.HIGH, write.minimumRiskLevel());
    assertEquals(ToolEffect.WRITE, write.effect());
    assertEquals(ToolKind.WORKSPACE_WRITE, write.kind());
    assertEquals(ToolEffect.READ_ONLY, read.effect());
    assertEquals(ToolKind.WORKSPACE_READ, read.kind());
  }

  @Test
  void httpPostForcesHighRiskAndGetStaysDeclared() {
    String post =
        "{\"origin\":\"https://api.example.com\",\"method\":\"POST\",\"pathTemplate\":\"/v1/items\","
            + "\"allowedQueryKeys\":[],\"allowedPathPatterns\":[],\"maxBytes\":1024,"
            + "\"timeoutMs\":5000,\"maxResponseBytes\":4096}";
    String get = post.replace("\"POST\"", "\"GET\"");
    var write = spec("HTTP", "LOW", List.of(), post, 3);
    var read = spec("HTTP", "LOW", List.of(), get, 3);
    assertEquals(ToolRiskLevel.HIGH, write.minimumRiskLevel());
    assertEquals(ToolEffect.WRITE, write.effect());
    assertEquals(ToolRiskLevel.LOW, read.minimumRiskLevel());
    assertEquals(ToolEffect.READ_ONLY, read.effect());
    assertEquals(ToolKind.PRIVATE_HTTP, read.kind());
    assertEquals("https://api.example.com", read.http().origin());
    assertEquals("GET", read.http().method());
  }

  @Test
  void descriptionDoesNotChangeSpecIdentity() {
    String config =
        "{\"origin\":\"https://api.example.com\",\"method\":\"GET\",\"pathTemplate\":\"/v1/x\","
            + "\"allowedQueryKeys\":[],\"allowedPathPatterns\":[],\"maxBytes\":1024,"
            + "\"timeoutMs\":5000,\"maxResponseBytes\":4096}";
    var withDescription = spec("HTTP", "LOW", List.of(), config, 3);
    var reconstructed =
        PrivateToolSpec.parse(
            json,
            "tool-1",
            "示例工具",
            "示例工具",
            "HTTP",
            PrivateToolSpec.PROTOCOL_V2,
            "LOW",
            "[]",
            config,
            3);
    assertEquals(
        withDescription.specSha256(),
        reconstructed.specSha256(),
        "Agent 组件快照只保留名称，摘要不能因描述缺失而漂移");
  }

  @Test
  void digestCoversSecretVersionSoRotationChangesSpec() {
    String config =
        "{\"origin\":\"https://api.example.com\",\"method\":\"GET\",\"pathTemplate\":\"/v1/x\","
            + "\"allowedQueryKeys\":[\"q\"],\"allowedPathPatterns\":[],\"maxBytes\":1024,"
            + "\"timeoutMs\":5000,\"maxResponseBytes\":4096}";
    var v1 = spec("HTTP", "LOW", List.of(), config, 1);
    var v2 = spec("HTTP", "LOW", List.of(), config, 2);
    assertNotEquals(v1.specSha256(), v2.specSha256());
    // 同一份声明重复解析必须得到完全相同的摘要。
    var again = spec("HTTP", "LOW", List.of(), config, 1);
    assertEquals(v1.specSha256(), again.specSha256());
    assertEquals(64, v1.specSha256().length());
  }

  @Test
  void queryKeyOrderDoesNotChangeDigestButArrayOrderDoes() {
    String configA =
        "{\"origin\":\"https://api.example.com\",\"method\":\"GET\",\"pathTemplate\":\"/v1/x\","
            + "\"allowedQueryKeys\":[\"a\",\"b\"],\"allowedPathPatterns\":[],\"maxBytes\":1024,"
            + "\"timeoutMs\":5000,\"maxResponseBytes\":4096}";
    String configB =
        "{\"allowedQueryKeys\":[\"a\",\"b\"],\"pathTemplate\":\"/v1/x\",\"method\":\"GET\","
            + "\"origin\":\"https://api.example.com\",\"allowedPathPatterns\":[],\"maxBytes\":1024,"
            + "\"timeoutMs\":5000,\"maxResponseBytes\":4096}";
    assertEquals(
        spec("HTTP", "LOW", List.of(), configA, 1).specSha256(),
        spec("HTTP", "LOW", List.of(), configB, 1).specSha256(),
        "对象键顺序不应影响规范摘要");
    String reordered =
        configA.replace("\"allowedQueryKeys\":[\"a\",\"b\"]", "\"allowedQueryKeys\":[\"b\",\"a\"]");
    assertNotEquals(
        spec("HTTP", "LOW", List.of(), configA, 1).specSha256(),
        spec("HTTP", "LOW", List.of(), reordered, 1).specSha256(),
        "数组顺序必须影响摘要");
  }

  @Test
  void roleAdmissionMatrixIsStrict() {
    var read = spec("READ", "LOW", List.of(".java"), null, null);
    var write = spec("WRITE", "LOW", List.of(".java"), null, null);
    String get =
        "{\"origin\":\"https://api.example.com\",\"method\":\"GET\",\"pathTemplate\":\"/v1/x\","
            + "\"allowedQueryKeys\":[],\"allowedPathPatterns\":[],\"maxBytes\":1024,"
            + "\"timeoutMs\":5000,\"maxResponseBytes\":4096}";
    var httpRead = spec("HTTP", "LOW", List.of(), get, 1);
    var httpWrite = spec("HTTP", "HIGH", List.of(), get.replace("\"GET\"", "\"PUT\""), 1);
    assertFalse(PrivateToolSpec.decide(AgentRole.REVIEWER, read).allowed());
    assertTrue(PrivateToolSpec.decide(AgentRole.ANALYST, read).allowed());
    assertFalse(PrivateToolSpec.decide(AgentRole.ANALYST, write).allowed());
    assertTrue(PrivateToolSpec.decide(AgentRole.CODER, write).allowed());
    assertTrue(PrivateToolSpec.decide(AgentRole.ANALYST, httpRead).allowed());
    assertFalse(PrivateToolSpec.decide(AgentRole.ANALYST, httpWrite).allowed());
    assertTrue(PrivateToolSpec.decide(AgentRole.CODER, httpWrite).allowed());
    assertEquals("REVIEWER_FORBIDDEN", PrivateToolSpec.decide(AgentRole.REVIEWER, read).reasonCode());
    assertEquals(
        "ANALYST_WRITE_FORBIDDEN", PrivateToolSpec.decide(AgentRole.ANALYST, write).reasonCode());
  }

  @Test
  void emptySpecSetYieldsZeroGrantsForEveryRole() {
    for (var role : AgentRole.values()) {
      var resolution =
          PrivateToolGrants.resolve(role, List.of(), List.of("src/a.java"), List.of("src/a.java"));
      assertTrue(resolution.granted().isEmpty(), role + " 空集必须授予 0 个工具");
      assertTrue(resolution.cropped().isEmpty(), role + " 空集不应产生裁剪记录");
    }
  }

  @Test
  void croppedSpecsAreObservableAndNeverGranted() {
    var write = spec("WRITE", "LOW", List.of(".java"), null, null);
    var resolution =
        PrivateToolGrants.resolve(
            AgentRole.ANALYST, List.of(write), List.of("src/a.java"), List.of("src/a.java"));
    assertTrue(resolution.granted().isEmpty(), "被裁剪的工具不得出现在授予列表");
    assertEquals(1, resolution.cropped().size(), "裁剪必须可观测");
    assertEquals("ANALYST_WRITE_FORBIDDEN", resolution.cropped().getFirst().reasonCode());
  }

  @Test
  void invalidHttpConfigurationsAreRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> spec("HTTP", "LOW", List.of(), "{\"origin\":\"ftp://x\",\"method\":\"GET\"}", 1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                "HTTP",
                "LOW",
                List.of(),
                "{\"origin\":\"https://user:pass@api.example.com\",\"method\":\"GET\","
                    + "\"pathTemplate\":\"/x\"}",
                1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                "HTTP",
                "LOW",
                List.of(),
                "{\"origin\":\"https://api.example.com\",\"method\":\"DELETE\","
                    + "\"pathTemplate\":\"/x\"}",
                1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                "HTTP",
                "LOW",
                List.of(),
                "{\"origin\":\"https://api.example.com\",\"method\":\"GET\","
                    + "\"pathTemplate\":\"/x\",\"timeoutMs\":60000}",
                1));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                "HTTP",
                "LOW",
                List.of(),
                "{\"origin\":\"https://api.example.com\",\"method\":\"GET\","
                    + "\"pathTemplate\":\"/x\",\"maxResponseBytes\":1048576}",
                1));
  }

  @Test
  void unknownExecutorIsRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> spec("SHELL", "LOW", List.of(".sh"), null, null));
  }

  @Test
  void legacySpecKeepsOriginalDigestAndStaysReadOnly() {
    var legacy =
        PrivateToolSpec.legacy("tool-9", "只读工具", "SEARCH", List.of(".JS"), "abc123");
    assertEquals("abc123", legacy.specSha256());
    assertEquals(PrivateToolSpec.PROTOCOL_V1, legacy.specProtocol());
    assertEquals(ToolKind.WORKSPACE_SEARCH, legacy.kind());
    assertEquals(ToolRiskLevel.LOW, legacy.minimumRiskLevel());
    assertEquals(List.of(".js"), legacy.fileExtensions());
  }

  @Test
  void writePathPatternsAreParsedAndBoundIntoDigest() {
    String config = "{\"allowedPathPatterns\":[\"*.txt\",\"src/**/*.java\"]}";
    var withPatterns = spec("WRITE", "HIGH", List.of(".txt", ".java"), config, null);
    var withoutPatterns = spec("WRITE", "HIGH", List.of(".txt", ".java"), null, null);
    assertEquals(List.of("*.txt", "src/**/*.java"), withPatterns.allowedPathPatterns());
    assertTrue(withPatterns.configJson().contains("allowedPathPatterns"));
    assertNotEquals(
        withoutPatterns.specSha256(),
        withPatterns.specSha256(),
        "声明路径模式必须改变规格摘要");
    assertEquals(
        withPatterns.specSha256(),
        withPatterns.withVersion(3).specSha256(),
        "版本号不参与规范摘要");
    assertTrue(
        withoutPatterns.allowedPathPatterns().isEmpty(), "未声明时保持空列表与旧摘要不变");
  }

  @Test
  void unsafeWritePathPatternsAreRejected() {
    for (String pattern :
        List.of("../etc/passwd", "/etc/passwd", "src/../secret", "C:/Windows/**")) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              spec(
                  "WRITE",
                  "HIGH",
                  List.of(".txt"),
                  "{\"allowedPathPatterns\":[\"" + pattern + "\"]}",
                  null),
          "不安全模式必须拒绝：" + pattern);
    }
    assertThrows(
        IllegalArgumentException.class,
        () ->
            spec(
                "WRITE",
                "HIGH",
                List.of(".txt"),
                "{\"allowedPathPatterns\":\"*.txt\"}",
                null));
  }

  @Test
  void readExecutorIgnoresWritePathPatternConfig() {
    var plain = spec("READ", "LOW", List.of(".txt"), null, null);
    var withExtraConfig =
        spec(
            "READ",
            "LOW",
            List.of(".txt"),
            "{\"allowedPathPatterns\":[\"*.txt\"]}",
            null);
    assertTrue(withExtraConfig.allowedPathPatterns().isEmpty());
    assertEquals(plain.specSha256(), withExtraConfig.specSha256(), "只读工具不受写入模式影响");
  }
}
