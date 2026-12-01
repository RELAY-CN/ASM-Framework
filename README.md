<div align="center">
<h1>IronCore ASM-Framework</h1>

----
**IronCore ASM-Framework** 是一个 **IronCore** 的依赖项目  
为 `IronCore` 提供 ASM 支持  
同样的, 你也可以应用于自己的项目之中

[![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-blue.svg)](https://kotlinlang.org)
[![ASM](https://img.shields.io/badge/ASM-9.11.1-green.svg)](https://asm.ow2.io)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

</div>

## 简介

ASM-F 是 IronCore 使用的 Kotlin 字节码补丁库。给 Mixin 标注目标类和方法，在类加载前或组包时调用 `AsmProcessor.transform`。已有 JAR 可以逐个 class 处理，运行时只需带上最终字节码实际引用的类。

## 快速开始

### 1. 添加依赖

```kotlin
repositories {
    mavenCentral()
    // 若使用项目私有仓库，按实际坐标配置
}

dependencies {
    implementation("kim.der.relay-cn:ASM-Framework:<version>")
}
```

`<version>` 使用已发布版本号；当前版本为 `0.0.2`。发布状态以 Maven Central 为准。

Java/Kotlin 包名统一为 `kim.der.relaycn.asm`。升级后请同步更新 import、反射类名及字节码中的类名引用，并重新编译使用方代码。

### 2. 写第一个 Mixin

```kotlin
import kim.der.relaycn.asm.api.annotation.*

@AsmMixin("com/example/TargetClass")
object DemoMixin {
    @AsmInject(
        method = "run(Ljava/lang/String;)V",
        target = InjectionPoint.HEAD,
        cancellable = true,
        require = 1,
        allow = 1,
    )
    fun onRun(ci: CallbackInfo, target: TargetClass, input: String) {
        // 参数顺序：CallbackInfo → 目标 this（可选）→ 原方法参数前缀
        if (input.isBlank()) {
            ci.cancel()
        }
    }
}
```

### 3. 注册并转换

```kotlin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.AsmScanner
import kim.der.relaycn.asm.transformer.AsmProcessor

// 手动注册，或扫描包
AsmRegistry.register(DemoMixin::class.java)
// AsmScanner.scanPackage("com.example.mixin")

val processor = AsmProcessor()
val transformed = processor.transform(
    className = "com/example/TargetClass",
    classfileBuffer = originalBytes,
    loader = null,
)
```

更完整的场景、参数顺序与排错说明见 [GUIDE.md](GUIDE.md)。

可选 Java Agent：

```bash
java -javaagent:ASM-Framework-0.0.2-agent.jar -cp your-app.jar com.example.Main
```

使用 `agent` classifier 的独立 JAR（版本号按实际发布替换），其中包含 Kotlin 和 ASM 运行依赖。
JAR Manifest 已声明 `Premain-Class` / `Agent-Class`；Mixin 仍需在目标类加载前注册。
普通无 classifier 的 JAR 用于 Gradle/Maven 依赖，由依赖管理器提供运行依赖。

框架运行环境为 Java 11+；构建使用 JDK 17+ 和 Gradle Wrapper。`gradle build` 同时生成普通库和独立 agent。
可用 `gradle test -PtestJavaVersion=11` 在已安装的 JDK 11 上验证运行兼容性。
Native Image 配置仅在 GraalVM 下显式执行 `gradle collectNativeImageConfig` 时采集到
`build/native-image-agent/collected`，不会写入源码或自动进入发布产物；应用需按实际入口采集自己的配置。

## JVM 注入怎么选

通过 `AsmRegistry` 手动注册，或通过 `AsmScanner` 在运行期扫描 Mixin。需要检查生成的指令时，用 `AsmBytecodeDump` 导出 class 或 ASM Trace。

- `@AsmInject(TAIL/RETURN)` 与普通指令点注入可通过 `@Local` 只读捕获当前作用域内的局部变量。`Slice` 支持 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 与 `CONSTANT` 边界。
- 定位数组字段时可用字段来源过滤。裸数组长度使用的 ARRAY_LENGTH 直接匹配指令。普通 `@AsmInject(ARRAY_LENGTH)` 可观察裸 `ARRAYLENGTH` 指令，需要改写裸 `ARRAYLENGTH` 时请使用 `@Redirect`、`@WrapOperation`、`@WrapWithCondition` 或 `@ModifyExpressionValue`。
- `@RedirectAllMethods` 可把同一组重定向规则应用到目标类所有普通方法，跳过 `<init>` / `<clinit>`。`@Redirect.method` 不参与目标方法筛选，`ordinal` / `slice` 按单个普通方法内计算。
- 几个补丁分别匹配同一方法的不同版本时，用 `@Group` 检查总命中数。同组 `min`、`max` 与 `expect` 必须一致，空白名称或非法范围会在转换阶段失败。
- `@WrapMethod` 保留原入口的 `synchronized` 和 `varargs`。`@Copy` 复制辅助方法时也保留这两个标志及 `static`。
- 在 Mixin 的同名同类型字段上加 `@field:VolatileField`，可给目标类已有字段加上 `volatile`。目标字段为 final 时转换会报错。

## 同一份规则处理 JAR 和 DEX

例如两个平台都调用 `clear(int)`，一个调用 `desktop/GL`，另一个调用 `mobile/GL`。把这两个 owner 列在规则上，桥接类提供同签名的静态方法。

```kotlin
@RedirectStaticOwner("desktop/GL", "mobile/GL", bridge = RenderBridge::class)
class RenderCalls

val redirect = StaticCallRedirects(RenderCalls::class.java)
val result = redirect.transform(inputBytes)
```

`transform` 接受 class、普通 JAR 和单个 DEX。它只改静态调用，按方法名、参数和返回值匹配，保留其他重载。处理 APK 时先取出各个 `classes*.dex`，将结果交给自己的打包、对齐和签名步骤。带签名的 JAR 如有命中会报错。

只有处理 DEX 的工具需要在 Gradle 中配置 `google()`，并添加 `runtimeOnly("com.android.tools.smali:smali-dexlib2:3.0.9")`。JVM 的注入点、栈帧和局部变量注解继续使用 `AsmProcessor`。

## 使用开发版

在本仓库执行 `gradle publishToMavenLocal -PreleaseVersion=local -PunsignedLocal`，消费项目从 `mavenLocal()` 引用 `kim.der.relay-cn:ASM-Framework:local`。需要团队复现同一构建时，添加仓库 `https://jitpack.io`，使用 `com.github.RELAY-CN:ASM-Framework:<提交号>`。

## 文档

- **[API.md](API.md)** - 完整的 API 参考，包含所有注解和类的详细说明
- **[GUIDE.md](GUIDE.md)** - 使用指南，包含常见场景、最佳实践和故障排除
- **[REDIRECTION_MIGRATION.md](REDIRECTION_MIGRATION.md)** - 旧 Redirection manager/listener 方案迁移到注解式 Mixin API 的说明

## 贡献

### Maven Central 发布

使用 `gradle build dokkaJavadocJar signMavenPublication` 验证构建与签名，再运行
`gradle publishAndReleaseToMavenCentral -PmavenCentralDeploymentValidation=PUBLISHED` 发布并等待 Central 确认。
发布前需提交源码，再重新构建，使 JAR 中的 `GitCommitHash.txt` 对应发布提交。

Central 凭据通过 `mavenCentralUsername` / `mavenCentralPassword` 配置在未纳入版本控制的
`gradle.properties` 或对应的 `ORG_GRADLE_PROJECT_` 环境变量中。
签名可使用 `signingInMemoryKey`，也可使用本机 GPG：配置 `signing.gnupg.keyName` 为签名密钥指纹，
并按需设置 `signing.gnupg.executable`、`signing.gnupg.homeDir`，由 GPG agent 管理私钥和解锁。
密钥、密码及本机路径不应提交到版本控制。

欢迎提交 Issue 和 Pull Request！

## 许可证

本项目采用 Apache License 2.0，详见 [LICENSE](LICENSE)。

Copyright 2020-2026 Dr (dr@der.kim) and contributors.
