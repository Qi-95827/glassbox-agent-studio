package dev.workbench.framework.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 规范化 JSON 与摘要工具。
 *
 * <p>审批摘要必须能被人工与测试逐字节复核，因此规则写死为：UTF-8、对象键按字典序稳定排序、 数组保持原序、拒绝重复键、不使用浮点近似。任何一条不满足都直接失败，而不是退化成「差不多相同」。
 */
public final class CanonicalJson {
  private CanonicalJson() {}

  /** 严格解析：重复键直接拒绝，避免「后者覆盖前者」造成摘要与真实参数不一致。 */
  public static JsonNode parse(ObjectMapper json, String text) {
    try {
      var mapper =
          json.copy()
              .enable(
                  com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
              .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
      return mapper.readTree(text);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("参数不是有效 JSON，或包含重复键。", e);
    }
  }

  /** 规范化文本：对象键排序、数组保序、无多余空白。 */
  public static String canonical(ObjectMapper json, JsonNode node) {
    if (node == null || node.isNull() || node.isMissingNode()) return "null";
    try {
      var mapper =
          json.copy()
              .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
              .disable(SerializationFeature.INDENT_OUTPUT);
      return mapper.writeValueAsString(sort(node));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("无法写出规范化 JSON。", e);
    }
  }

  /** 对对象或数组计算规范化摘要；文本输入按 JSON 解析后再规范化。 */
  public static String digest(ObjectMapper json, String text) {
    return sha256(canonical(json, parse(json, text)));
  }

  public static String digest(ObjectMapper json, Object value) {
    try {
      JsonNode node = json.valueToTree(value);
      return sha256(canonical(json, node));
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("无法计算规范化摘要。", e);
    }
  }

  public static String sha256(String text) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("无法计算 SHA-256。", e);
    }
  }

  private static JsonNode sort(JsonNode node) {
    if (node == null || node.isNull()) return node;
    var factory = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance;
    if (node.isObject()) {
      var sorted = new TreeMap<String, JsonNode>();
      Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
      while (fields.hasNext()) {
        var entry = fields.next();
        sorted.put(entry.getKey(), sort(entry.getValue()));
      }
      var object = factory.objectNode();
      sorted.forEach(object::set);
      return object;
    }
    if (node.isArray()) {
      var array = factory.arrayNode();
      for (JsonNode item : node) array.add(sort(item));
      return array;
    }
    return node;
  }
}
