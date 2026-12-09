# Java-Doc

在仓库根目录运行 `gradle :Java-Doc:dokkaGenerateHtml`，然后用浏览器打开 `Java-Doc/pages/snapshot/index.html`。可以搜索 `StaticCallRedirects` 查看 JAR 和 DEX 共用的静态调用重定向入口。

[Java-Doc/build.gradle.kts](../Java-Doc/build.gradle.kts) 聚合根项目的 Dokka 输出，正文来自源码与 KDoc。可搜索 `AsmRegistry`、`AsmProcessor` 和 `StaticCallRedirects`，查看注册、处理与重定向接口。生成页面保留在本地，不纳入版本控制。

[返回 README](../README.md) · [入门指南](getting-started.md)
