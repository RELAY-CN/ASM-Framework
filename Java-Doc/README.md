# Java-Doc

ASM-Framework 的 Dokka 文档聚合模块，展示注解、JVM 字节码处理器和静态调用重定向 API。

[项目概览](../README.md) · [生成说明](../docs/java-doc.md) · [入门指南](../docs/getting-started.md)

![ASM-Framework 的 JVM 注入与跨 JAR、DEX 静态调用重定向流程](../docs/images/transformation.svg)

## 生成与阅读

准备根项目的 JDK、Gradle 与依赖后，从仓库根目录执行。

```bash
gradle :Java-Doc:dokkaGenerateHtml
```

输出首页为 `Java-Doc/pages/snapshot/index.html`。可以搜索 `AsmRegistry`、`AsmProcessor` 和 `StaticCallRedirects`，查看注册、处理与重定向接口。

本目录 `build.gradle.kts` 聚合根项目的 Dokka 输出。文档正文来自源码与 KDoc，生成页面保留在本地。
