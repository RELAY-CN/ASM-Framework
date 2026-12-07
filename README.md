# ASM-Framework

[![Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

用 Kotlin 注解描述 JVM 字节码补丁，让转换规则与目标程序分开维护。
ASM-Framework 也提供独立的静态调用重定向入口，可将同一份桥接规则用于 class、JAR 和 DEX。

[开始使用](docs/getting-started.md) · [注解与 API](docs/API.md) · [完整教程](docs/GUIDE.md) · [生成 Java-Doc](docs/java-doc.md)

![ASM-Framework 架构示意：JVM 注入与跨 JAR、DEX 的静态调用重定向是两条独立路径](docs/images/transformation.svg)

## 选择转换入口

| 需要做什么 | 入口 | 适用范围 |
| --- | --- | --- |
| 在方法头尾注入、修改表达式、包装调用 | `AsmRegistry` → `AsmProcessor` | JVM class，支持 Java Agent |
| 将静态调用转到自己的桥接类 | `@RedirectStaticOwner` → `StaticCallRedirects` | class、普通 JAR、单个 DEX |

DEX 支持限定为静态调用重定向；JVM 的注入点、栈帧和局部变量注解不直接应用于 DEX。
APK 的解包、重打包与签名由使用方负责。

## 接入项目

当前示例使用 classfile API。先在本仓库执行 `gradle publishToMavenLocal -PreleaseVersion=local -PunsignedLocal`，再添加：

```kotlin
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation("kim.der.relay-cn:ASM-Framework:local")
}
```

支持 `AsmRegistry.register(MyMixin::class.java)` 便捷注册；离线工具可直接注册 classfile 字节。
元数据解析与转换统一使用 classfile，加载器边界及升级步骤见 [classfile API 迁移](docs/API.md#classfile-api-迁移)。
普通库运行要求 Java 11+；处理 DEX 时另外添加 smali 运行依赖，配置见[入门指南](docs/getting-started.md)。

在本仓库运行本地构建与测试：

```bash
gradle build
gradle publishToMavenLocal -PreleaseVersion=local -PunsignedLocal
```

本地消费坐标为 `kim.der.relay-cn:ASM-Framework:local`，配合 `mavenLocal()` 使用。
Maven Central 使用 `kim.der.relay-cn:ASM-Framework:<version>`；发布、签名与凭据配置见[发布说明](docs/getting-started.md#maven-central-发布)，选择版本前应确认其已发布。

## 继续阅读

- 源码入口：[`AsmRegistry`](src/main/kotlin/kim/der/relaycn/asm/AsmRegistry.kt) 收集规则，交给 [`AsmProcessor`](src/main/kotlin/kim/der/relaycn/asm/transformer/AsmProcessor.kt) 和 [`TargetClassContext`](src/main/kotlin/kim/der/relaycn/asm/transformer/TargetClassContext.kt) 转换目标；静态调用重定向走独立的 [`StaticCallRedirects`](src/main/kotlin/kim/der/relaycn/asm/transformer/StaticCallRedirects.kt)。
- [使用指南](docs/GUIDE.md)：注册、转换、常见场景和排错。
- [注解与 API](docs/API.md)、[注解用例](docs/ANNOTATION_USAGE.md)：匹配规则、处理器参数和示例。
- [旧版迁移](docs/REDIRECTION_MIGRATION.md)：迁移既有重定向规则。
- [Java-Doc](docs/java-doc.md)：生成当前源码的 API 文档。

本项目采用 Apache License 2.0，详见 [LICENSE](LICENSE)。
