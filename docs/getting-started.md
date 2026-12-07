# ASM-Framework 入门指南

项目使用 Apache License 2.0，详见 [LICENSE](../LICENSE)。

## 快速开始

### 1. 添加依赖

本文示例对应当前 classfile API。先在框架仓库执行：

```bash
gradle publishToMavenLocal -PreleaseVersion=local -PunsignedLocal
```

```kotlin
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation("kim.der.relay-cn:ASM-Framework:local")
}
```

本文使用 Class 便捷注册及 classfile 转换入口，升级见 [classfile API 迁移](API.md#classfile-api-迁移)。Maven Central 发布坐标为 `kim.der.relay-cn:ASM-Framework:<version>`，使用前请确认所需版本已发布且包含新 API。

Java/Kotlin 包名统一为 `kim.der.relaycn.asm`。升级后请同步更新 import、反射类名及字节码中的类名引用，并重新编译使用方代码。

### 2. 准备目标类与 Mixin

以下三个文件放在消费项目的 `src/main/kotlin/com/example/`。先创建 `TargetClass.kt`：

```kotlin
package com.example

class TargetClass {
    fun run(input: String) {
        println("run: $input")
    }
}
```

再创建 `DemoMixin.kt`：

```kotlin
package com.example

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
    fun onRun(ci: CallbackInfo, input: String) {
        // 本例不需要目标 this；取消空白输入时，原方法体不会执行。
        if (input.isBlank()) {
            ci.cancel()
        }
    }
}
```

### 3. 注册并转换

创建 `Transform.kt`。读取资源字节不会加载目标类，转换结果写入独立目录：

```kotlin
package com.example

import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.utils.transformer.ClassFileSource
import java.nio.file.Files
import java.nio.file.Path

fun main() {
    val source = ClassFileSource.fromLoader(Thread.currentThread().contextClassLoader)
    val originalBytes = requireNotNull(source.read("com/example/TargetClass"))
    AsmRegistry.register(DemoMixin::class.java)
    val transformed = AsmProcessor().transform(
        className = "com/example/TargetClass",
        classfileBuffer = originalBytes,
        source = source,
    )
    val output = Path.of("build/transformed/com/example/TargetClass.class")
    Files.createDirectories(output.parent)
    Files.write(output, transformed)
    println(output.toAbsolutePath())
}
```

在 IDE 中运行 `com.example.TransformKt`，或从已有应用启动配置调用它。
`DemoMixin::class.java` 允许 JVM 加载声明类；注册只取类名和定义加载器，再解析其 `.class` 资源，不初始化 Kotlin object，
不反射枚举成员或读取注解。若自定义加载器不公开准确的 class 资源，或希望完全避免加载 Mixin，使用字节入口：

```kotlin
AsmRegistry.register(mixinBytes, mixinSource)
```

`mixinBytes` 是保留的原始 classfile，`mixinSource` 提供注解定义等依赖；它可以与目标转换使用的 `source` 不同。
写出 class 不会替换当前 JVM 中已经加载的类；组包时用此文件替换同路径目标 class，或让加载器在定义目标类前使用返回字节。
转换后的程序仍需在运行 classpath 中提供 `DemoMixin`、ASM-Framework 及其运行依赖。
执行 `TargetClass().run(" ")` 不应有输出，`TargetClass().run("hello")` 应输出 `run: hello`。

更完整的场景、参数顺序与排错说明见 [GUIDE.md](GUIDE.md)。

可选 Java Agent：

```bash
java -javaagent:ASM-Framework-0.0.2-agent.jar -cp your-app.jar com.example.Main
```

使用 `agent` classifier 的独立 JAR（版本号按实际发布替换），其中包含 Kotlin 和 ASM 运行依赖。
JAR Manifest 已声明 `Premain-Class` / `Agent-Class`；Mixin 仍需在目标类加载前注册。
普通无 classifier 的 JAR 用于 Gradle/Maven 依赖，由依赖管理器提供运行依赖。

框架运行环境为 Java 11+；构建使用 JDK 17+ 和本地 Gradle。`gradle build` 同时生成普通库和独立 agent。
可用 `gradle test -PtestJavaVersion=11` 在已安装的 JDK 11 上验证运行兼容性。
默认测试还会以 `-Xverify:all` 启动 JVM；需要查看生产代码覆盖率时运行 `gradle jacocoTestReport`，
报告输出到 `build/reports/jacoco/test/`，不会从分母中排除生产类。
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

例如两个平台都调用 `clear(int)`，一个调用 `desktop/GL`，另一个调用 `mobile/GL`。把这两个 owner 列在规则上，桥接类提供同签名的 `public static` 方法；Kotlin `object` 的方法需添加 `@JvmStatic`。桥接类及其依赖必须在转换后程序的运行时可见。

```kotlin
@RedirectStaticOwner("desktop/GL", "mobile/GL", bridge = RenderBridge::class)
class RenderCalls

// loader 来自工具入口；离线场景也可传入从目录或内存读取的 ClassFileSource。
val source = ClassFileSource.fromLoader(loader)
val ruleBytes = requireNotNull(source.read("example/RenderCalls"))
val redirect = StaticCallRedirects(ruleBytes, source)
val result = redirect.transform(inputBytes)
```

`transform` 接受 class、普通 JAR 和单个 DEX。它只改静态调用，按源 owner、方法名、参数和返回值匹配，保留其他重载。处理 APK 时先取出各个 `classes*.dex`，将结果交给自己的打包、对齐和签名步骤。带签名的 JAR 如有命中会报错。

只有处理 DEX 的工具需要在 Gradle 中配置 `google()`，并添加 `runtimeOnly("com.android.tools.smali:smali-dexlib2:3.0.9")`。JVM 的注入点、栈帧和局部变量注解继续使用 `AsmProcessor`。

## 使用开发版

上方 `local` 坐标仅用于本地联调。团队构建应固定到已发布且包含 classfile API 的版本或 JitPack 提交，升级时同步重新编译全部消费者。

## Maven Central 发布

使用 `gradle build dokkaJavadocJar signMavenPublication` 验证构建与签名，再运行
`gradle publishAndReleaseToMavenCentral -PmavenCentralDeploymentValidation=PUBLISHED` 发布并等待 Central 确认。
发布前需提交源码，再重新构建，使 JAR 中的 `GitCommitHash.txt` 对应发布提交。

Central 凭据通过 `mavenCentralUsername` / `mavenCentralPassword` 配置在未纳入版本控制的
`gradle.properties` 或对应的 `ORG_GRADLE_PROJECT_` 环境变量中。
签名可使用 `signingInMemoryKey`，也可使用本机 GPG：配置 `signing.gnupg.keyName` 为签名密钥指纹，
并按需设置 `signing.gnupg.executable`、`signing.gnupg.homeDir`，由 GPG agent 管理私钥和解锁。
密钥、密码及本机路径不应提交到版本控制。
