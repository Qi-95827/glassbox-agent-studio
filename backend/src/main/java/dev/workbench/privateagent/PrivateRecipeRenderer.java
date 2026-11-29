package dev.workbench.privateagent;

import dev.workbench.privateagent.PrivateComponentModels.RecipeView;
import dev.workbench.privateagent.PrivateComponentModels.ToolRecipe;

/**
 * 配方文件的纯文本渲染。
 *
 * <p>配方只包含固定版本声明与摘要：没有密文、没有明文凭据、没有工作区文件内容。Markdown 直接由结构化
 * 字段拼装，不引入模板引擎，也不需要转义用户文本——这里输出的是纯文本代码块，不参与 HTML 渲染。
 */
final class PrivateRecipeRenderer {
  private PrivateRecipeRenderer() {}

  static String markdown(RecipeView recipe) {
    var builder = new StringBuilder();
    builder.append("# 私有 Agent 配方：").append(recipe.name()).append(" v").append(recipe.version())
        .append("\n\n");
    builder.append("- 协议：`").append(recipe.specProtocol()).append("`\n");
    builder.append("- 规格摘要：`").append(recipe.specSha256()).append("`\n");
    builder.append("- 权限类别：`").append(recipe.permissionRole()).append("`\n");
    builder.append("- 模型策略：`").append(recipe.modelStrategy()).append("` / `")
        .append(recipe.modelMode()).append("`\n");
    if (recipe.defaultBudget() != null)
      builder.append("- 默认预算：模型 ")
          .append(recipe.defaultBudget().maxModelCalls() == null
              ? "继承"
              : recipe.defaultBudget().maxModelCalls())
          .append(" 次，工具 ")
          .append(recipe.defaultBudget().maxToolCalls() == null
              ? "继承"
              : recipe.defaultBudget().maxToolCalls())
          .append(" 次\n");
    builder.append("\n## 职责\n\n").append(recipe.responsibility()).append("\n");
    if (recipe.outputRequirements() != null && !recipe.outputRequirements().isBlank())
      builder.append("\n## 输出要求\n\n").append(recipe.outputRequirements()).append("\n");
    builder.append("\n## 内置工具白名单\n\n");
    if (recipe.builtinTools().isEmpty()) builder.append("（空：授予 0 项）\n");
    else for (String tool : recipe.builtinTools()) builder.append("- `").append(tool).append("`\n");
    builder.append("\n## Skill\n\n");
    if (recipe.skills().isEmpty()) builder.append("（无）\n");
    else
      for (var skill : recipe.skills())
        builder.append("- ").append(skill.name()).append(" v").append(skill.version())
            .append(" · 摘要 `").append(skill.sha256()).append("`\n");
    builder.append("\n## 私有工具\n\n");
    if (recipe.toolRecipes().isEmpty()) builder.append("（无）\n");
    else
      for (ToolRecipe tool : recipe.toolRecipes()) {
        builder.append("- ").append(tool.name()).append(" v").append(tool.version())
            .append(" · ").append(tool.executorKind()).append(" · 风险 ").append(tool.riskLevel())
            .append(" · 摘要 `").append(tool.specSha256()).append("`\n");
        if (tool.origin() != null)
          builder.append("  - origin：`").append(tool.origin()).append("`\n")
              .append("  - 方法：`").append(tool.method()).append("`\n")
              .append("  - 路径模板：`").append(tool.pathTemplate()).append("`\n")
              .append("  - 凭据：")
              .append(tool.secretVersion() == null ? "无" : "版本 v" + tool.secretVersion())
              .append("（密文不导出）\n");
      }
    builder.append("\n## MCP 子集\n\n");
    if (recipe.mcpTools().isEmpty()) builder.append("（空：授予 0 项，或该版本为 v1 按全部启用工具装配）\n");
    else
      for (var mcp : recipe.mcpTools())
        builder.append("- `mcp::").append(mcp.serverSlug()).append("::").append(mcp.toolName())
            .append("` · 风险 ").append(mcp.pinnedRiskLevel()).append("\n");
    builder.append("\n## 结构化 Prompt 段\n\n");
    if (recipe.promptSections().isEmpty()) builder.append("（无）\n");
    else
      recipe.promptSections()
          .forEach(
              (key, value) -> builder.append("### ").append(key).append("\n\n").append(value).append("\n\n"));
    builder.append("\n## 说明\n\n");
    for (String note : recipe.notes()) builder.append("- ").append(note).append("\n");
    return builder.toString();
  }
}
