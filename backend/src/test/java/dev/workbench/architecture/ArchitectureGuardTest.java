package dev.workbench.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.web.bind.annotation.RestController;

/** 固化分层边界，防止重构成果再次退化。 */
@AnalyzeClasses(packages = "dev.workbench", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureGuardTest {

  /** 顶层业务包必须构成有向无环图。 */
  @ArchTest
  static final ArchRule topLevelPackagesMustBeFreeOfCycles =
      com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices()
          .matching("dev.workbench.(*)..")
          .should()
          .beFreeOfCycles();

  /** domain 只允许纯领域模型与纯逻辑。 */
  @ArchTest
  static final ArchRule domainMustStayPure =
      noClasses()
          .that()
          .resideInAPackage("dev.workbench.domain..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "dev.workbench.persistence..",
              "dev.workbench.infrastructure..",
              "dev.workbench.orchestration..",
              "dev.workbench.planning..",
              "dev.workbench.task..",
              "dev.workbench.studio..",
              "org.springframework.web..",
              "jakarta.persistence..");

  /** framework 只保留契约、纯图模型与无状态引擎内核。 */
  @ArchTest
  static final ArchRule frameworkMustNotDependOnBusinessOrPersistence =
      noClasses()
          .that()
          .resideInAPackage("dev.workbench.framework..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "dev.workbench.persistence..",
              "dev.workbench.task..",
              "dev.workbench.bug..",
              "dev.workbench.workspace..",
              "dev.workbench.privateagent..",
              "dev.workbench.planning..",
              "dev.workbench.memory..",
              "dev.workbench.agent..",
              "dev.workbench.orchestration..",
              "dev.workbench.evaluation..",
              "dev.workbench.observability..",
              "dev.workbench.auth..",
              "dev.workbench.audit..",
              "dev.workbench.external..",
              "dev.workbench.report..",
              "dev.workbench.studio..",
              "org.springframework.web..",
              "io.agentscope..");

  /** AgentScope SDK 只能出现在基础设施适配层；app 仅保留装配配置。 */
  @ArchTest
  static final ArchRule agentScopeSdkMustStayInInfrastructure =
      noClasses()
          .that()
          .resideOutsideOfPackages(
              "dev.workbench.infrastructure..",
              "dev.workbench.persistence.agentscope..",
              "dev.workbench.app..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("io.agentscope..");

  /** Controller 不直接持有 JPA 仓储或 EntityManager。 */
  @ArchTest
  static final ArchRule controllersMustNotDependOnJpa =
      noClasses()
          .that()
          .areAnnotatedWith(RestController.class)
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage(
              "org.springframework.data.repository..",
              "jakarta.persistence..",
              "dev.workbench.persistence.repository..",
              "dev.workbench.persistence.entity..");

  /**
   * 主代码禁止 JPA {@code @Lob}：大正文必须走受控列或文件，不能用大对象注解绕过长度与迁移治理。
   *
   * <p>同时覆盖「类被标注」与「字段/方法/构造器被标注」两种形态；当前全仓零使用，因此零误报。
   */
  @ArchTest
  static final ArchRule mainCodeMustNotUseLob =
      com.tngtech.archunit.lang.CompositeArchRule.of(
              com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses()
                  .should()
                  .beAnnotatedWith(jakarta.persistence.Lob.class))
          .and(
              com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields()
                  .should()
                  .beAnnotatedWith(jakarta.persistence.Lob.class))
          .and(
              com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noCodeUnits()
                  .should()
                  .beAnnotatedWith(jakarta.persistence.Lob.class))
          .because("主代码禁止使用 @Lob，大正文必须走受控列或文件");

  /**
   * 出站 HTTP 客户端只能由统一出站封装创建。
   *
   * <p>规则只禁止「创建」客户端（{@code newHttpClient()} / {@code newBuilder()}）：{@code HttpClient} 自带连接池、
   * 代理与超时语义，业务或适配器代码自建客户端会绕过 {@code OutboundUrlGuard} 的地址与凭据防护。
   * 复用注入的共享客户端仍然合法，因此不会误伤正常调用方。唯一白名单为 {@code dev.workbench.framework.outbound}。
   */
  @ArchTest
  static final ArchRule httpClientCreationOnlyInsideOutboundAdapters =
      noClasses()
          .that()
          .resideOutsideOfPackages("dev.workbench.framework.outbound..")
          .should()
          .callMethod(java.net.http.HttpClient.class, "newHttpClient")
          .orShould()
          .callMethod(java.net.http.HttpClient.class, "newBuilder")
          .orShould()
          .callMethod(okhttp3.OkHttpClient.class, "newBuilder")
          .orShould()
          .callConstructor(okhttp3.OkHttpClient.class)
          .orShould()
          .callConstructor(okhttp3.OkHttpClient.Builder.class)
          .because("出站 HTTP 客户端必须由统一出站封装创建，禁止业务或适配器代码自建客户端绕过防护");

  /**
   * 规则 7 的正反夹具：出站包内允许 `OkHttpClient.newBuilder()`，业务包内必须被拒绝。
   *
   * <p>主规则只扫描主代码；这里单独导入两个测试夹具验证约束本身不会过宽或失效。
   */
  @org.junit.jupiter.api.Test
  void okHttpClientNewBuilderRuleHasBothFixtures() {
    var importer = new com.tngtech.archunit.core.importer.ClassFileImporter();
    var rule =
        noClasses()
            .that()
            .resideOutsideOfPackages("dev.workbench.framework.outbound..")
            .should()
            .callMethod(okhttp3.OkHttpClient.class, "newBuilder");
    rule.allowEmptyShould(true)
        .check(
            importer.importClasses(
                dev.workbench.framework.outbound.OutboundNewBuilderFixture.class));
    var violation =
        org.junit.jupiter.api.Assertions.assertThrows(
            AssertionError.class,
            () ->
                rule.check(
                    importer.importClasses(
                        dev.workbench.framework.tool.BusinessNewBuilderFixture.class)));
    org.junit.jupiter.api.Assertions.assertTrue(
        violation.getMessage().contains("BusinessNewBuilderFixture"),
        "反例必须被规则拒绝且指出具体类：" + violation.getMessage());
  }

  /**
   * studio 是顶层业务包，入度必须为 0。
   *
   * <p>蓝图工作室依赖 planning、privateagent 与 persistence；任何反向依赖都会把「工作室」变成内核的一部分，
   * 让执行引擎无法在缺少 studio 的场景下独立运行。这条规则用可失败测试硬保证 {@code in-degree(studio) == 0}。
   */
  @ArchTest
  static final ArchRule noPackageMayDependOnStudio =
      noClasses()
          .that()
          .resideOutsideOfPackages("dev.workbench.studio..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("dev.workbench.studio..")
          .because("studio 入度必须为 0：工作流工作室只能依赖内核，内核不得反向依赖工作室");
}
