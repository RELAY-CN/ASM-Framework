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

IronCore ASM-Framework 是一个基于 ASM 的字节码操作框架，提供了类似 Fabric Mixin 的注解驱动编程模型。它允许开发者通过简单的注解来修改、增强或替换目标类的行为，而无需直接操作复杂的字节码。

框架采用 Kotlin 编写，充分利用了 Kotlin 的类型系统和语言特性，提供了类型安全、易于使用的 API。通过注解系统，开发者可以声明式地定义字节码转换规则，框架会自动处理字节码的解析、转换和生成。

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

## 特性

- **类似 Fabric Mixin 的注解系统** - 简洁易用的注解驱动编程，无需直接操作字节码
- **强大的注入点支持** - HEAD, TAIL, RETURN, INVOKE, INVOKE_ASSIGN, INVOKE_STRING, FIELD, FIELD_ASSIGN, LOAD, STORE, NEW, CAST, INSTANCEOF, JUMP, SWITCH, CONSTANT, THROW，以及裸数组长度使用的 ARRAY_LENGTH，满足各种场景需求；普通 `@AsmInject(ARRAY_LENGTH)` 可观察裸 `ARRAYLENGTH` 指令，需要改写裸 `ARRAYLENGTH` 时请使用 `@Redirect`、`@WrapOperation`、`@WrapWithCondition` 或 `@ModifyExpressionValue`
- **注入命中数契约** - `@AsmInject`、`@ModifyArg`、`@ModifyArgs`、`@ModifyReceiver`、`@WrapOperation`、`@WrapMethod`、`@WrapWithCondition`、`@ModifyVariable`、`@ModifyReturnValue`、`@ModifyExpressionValue`、`@ModifyConstant` 与 `@Redirect` 支持 `require`、`allow` 与 `expect`，可在目标字节码漂移时快速发现补丁失效
- **组级命中数契约** - `@Group` 可把同一 Mixin 内多个候选处理器合并为一个总命中数契约，适合多版本字节码适配中的“当前版本命中一个候选即可”场景；带组的候选操作未命中可按 0 累计；`@WrapMethod` 还支持显式旧版本目标方法缺失，而 `@ModifyConstant` 的目标方法仍必须存在，未分组处理器仍保持默认必须命中的契约；同组 `min`、`max` 与 `expect` 必须一致，空白名称或非法范围会在转换阶段失败
- **精确定位能力** - 普通 `@AsmInject(INVOKE/INVOKE_ASSIGN/INVOKE_STRING/FIELD/FIELD_ASSIGN/LOAD/STORE/NEW/CAST/INSTANCEOF/JUMP/SWITCH/CONSTANT/THROW/ARRAY_LENGTH)`、`@Redirect`、参数/receiver/表达式/变量/返回值/常量修改、操作包裹与条件包裹可用 `Slice` 把候选点限制在指定边界内，支持 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 与 `CONSTANT` 边界；普通 `@AsmInject(INVOKE_STRING)` 可通过 `ldc=` / `string=` 精确观察带直接字符串常量实参的普通调用点，且不接收或替换字符串，不匹配局部变量、字符串拼接、方法返回值或 `invokedynamic`；`@ModifyArg(INVOKE)`、`@ModifyArgs(INVOKE)`、`@ModifyReceiver(INVOKE)`、`@Redirect(INVOKE)`、`@WrapOperation(INVOKE)`、`@WrapWithCondition(INVOKE/INVOKE_ASSIGN)` 与 `@ModifyExpressionValue(INVOKE/INVOKE_ASSIGN)` 也可用同样的 `ldc=` / `string=` 过滤直接字符串实参候选，并在过滤后再计算 `ordinal` 与命中数；其中 `@ModifyReceiver(INVOKE)` 只检查调用参数来源，不匹配 receiver，字段 receiver 模式携带 `At.args` 会快速失败；普通 `@AsmInject(LOAD/STORE)`、`@Redirect(LOAD/STORE)`、`@WrapOperation(LOAD/STORE)`、`@ModifyExpressionValue(LOAD/STORE)` 与 `@ModifyVariable` 可按局部变量槽位或调试变量名过滤
- **直接字符串过滤字面量语义** - `ldc=` / `string=` 前缀后的文本按业务字面量精确匹配，前后空格不会被修剪
- **局部变量只读捕获** - `@AsmInject(TAIL/RETURN)` 与普通指令点注入可通过 `@Local` 只读捕获当前作用域内的局部变量，适合日志、诊断和取消判断；需要写回局部变量时仍应使用变量、表达式、重定向或包裹类注解
- **丰富的转换类型** - Inject, Overwrite, Redirect, RedirectAllMethods, ModifyArg, ModifyArgs, ModifyReceiver, WrapOperation, WrapMethod, WrapWithCondition, ModifyExpressionValue, ModifyVariable, ModifyReturnValue, Unique, AsmDelete, AddInterface, RemoveInterface, AddField, RemoveField 等十多种转换类型
- **参数修改能力** - `@ModifyArg` 可修改入口参数、普通调用参数、构造器参数或 `invokedynamic` 调用参数；`@ModifyArgs` 可批量修改普通调用、构造器调用或 `invokedynamic` 调用参数组；两者在 `INVOKE` 模式可通过 `at.args = ["ldc=value"]` 或 `["string=value"]` 锁定直接字符串实参调用点
- **receiver 改写能力** - `@ModifyReceiver` 可替换实例方法调用、实例字段读取与实例字段写入的 receiver，保留原参数、字段值与原操作逻辑
- **实用的重定向能力** - `@Redirect` 可替换方法调用、`invokedynamic` 调用、构造器调用、字段读取、字段写入、简单数组元素读写、字段来源或裸 `ARRAYLENGTH` 数组长度读取、局部变量读取或待写入值、类型转换、类型判断、条件跳转、`tableswitch` / `lookupswitch` selector、常量加载或即将抛出的异常，并支持追加目标方法参数前缀；`INVOKE` 路径可通过 `ldc=` / `string=` 只替换带直接字符串常量实参的调用；`@RedirectAllMethods` 可把同一组重定向规则应用到目标类所有普通方法（跳过 `<init>` / `<clinit>`），`@Redirect.method` 不参与目标方法筛选，并按全类总命中数校验 `require` / `allow` / `expect`；`ordinal` / `slice` 按单个普通方法内计算
- **可控的操作包裹能力** - `@WrapOperation` 可替换匹配方法调用、`invokedynamic` 调用、构造器调用、字段读取、字段写入、数组元素读写、字段来源或裸 `ARRAYLENGTH` 数组长度读取、类型转换、类型判断、局部变量读取或待写入值、条件跳转、`tableswitch` / `lookupswitch` selector、常量读取或即将抛出的异常，并通过 `Operation` 按需调用、跳过或多次执行原操作；`INVOKE` 路径可通过 `ldc=` / `string=` 只包裹带直接字符串常量实参的调用
- **整方法包裹能力** - `@WrapMethod` 可把整个目标方法体迁移为 `private synthetic` 原方法句柄，并用 handler 统一决定是否调用、改写参数或多次执行原方法；生成的 wrapper 会保留 `synchronized`、`varargs` 等 JVM 方法契约
- **实用的条件包裹能力** - `@WrapWithCondition` 可按条件跳过普通方法调用、`invokedynamic` 调用，或在调用完成后条件保留返回值，也可条件保留字段读取、字段写入、数组元素读取、数组元素写入、字段来源或裸 `ARRAYLENGTH` 数组长度读取、对象构造结果、局部变量读取或写入、类型转换、类型判断、常量加载/常量值、条件跳转、switch selector 或即将抛出的异常，适合保留原逻辑但控制副作用、调用返回值、构造表达式结果、局部状态、类型转换结果、类型判断结果、分支流向、switch 分派与异常抛出；`INVOKE` / `INVOKE_ASSIGN` 路径可通过 `ldc=` / `string=` 过滤直接字符串实参调用
- **表达式改写能力** - `@ModifyExpressionValue` 可改写普通调用或 `invokedynamic` 调用返回值、字段读取值、字段写入值、数组元素读取值、数组元素待写入值、字段数组长度、裸 `ARRAYLENGTH` 长度结果、对象构造结果、类型转换结果、类型判断结果、局部变量读取或待写入表达式值、条件跳转分支结果、`tableswitch` / `lookupswitch` selector、常量表达式值或即将抛出的异常；`INVOKE` / `INVOKE_ASSIGN` 路径可通过 `ldc=` / `string=` 过滤直接字符串实参调用
- **常量替换能力** - `@ModifyConstant`、`@Redirect(CONSTANT)`、`@ModifyExpressionValue(CONSTANT)` 与 `@WrapOperation(CONSTANT)` 可基于原常量值修改常量；支持 `Slice` 的注解共享 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 与 `CONSTANT` 边界；普通 `@AsmInject(CONSTANT, shift = Shift.REPLACE)` 可直接用 handler 返回值替换匹配常量加载
- **访问器与调用器能力** - `@Accessor` 可生成字段 getter/setter；final 字段 setter 需要配合 `@Mutable`，接口字段只支持 getter；`@Invoker` 可生成私有方法桥接和构造器工厂方法
- **唯一辅助方法能力** - `@Copy` 会复制 helper 并保留 `static`、`synchronized` 与 `varargs` 等 JVM 契约；
  `@Unique` 可配合 `@Copy` 在目标类已有同签名方法时自动复制为私有 synthetic 方法，
  并改写同一 Mixin 内 `@Overwrite`、`@Copy` 与 inline `@AsmInject` 方法体中的调用点
- **内联注入能力** - `@AsmInject(inline = true)` 可直接复制 handler 字节码，普通 try/catch 异常表会随 handler 一起内联且只覆盖 handler 自身指令
- **影子引用能力** - `@Shadow` 可校验并引用目标字段/方法，支持声明名、`shadow_` 前缀和显式目标名
- **调用点复用** - 基于 ASM 9.11.1；方法操作按调用点链接并复用句柄，避免每次反射查找
- **类型安全** - 完善的 Kotlin 类型系统支持，编译时类型检查
- **灵活注册** - 支持手动注册、包扫描、JAR 扫描、类加载器扫描等多种注册方式，并可通过 `*WithResult` 入口获取扫描诊断
- **路径匹配** - 支持使用路径匹配器动态匹配目标类，实现批量处理
- **调试导出** - `AsmBytecodeDump` 可把转换后字节码写出为 `.class` 或 ASM Trace 文本，便于反编译与指令级排查
- **Kotlin 友好** - 原生支持 Kotlin object 和 class，自动处理实例化

## 架构设计

框架采用分层架构设计，主要包含以下核心组件：

- **AsmRegistry** - ASM 注册器，负责管理和索引所有注册的 Mixin 类
- **AsmScanner** - ASM 扫描器，提供自动扫描和注册功能
- **AsmProcessor** - ASM 处理器，负责应用所有注册的转换规则
- **AsmTransformer** - 字节码转换器基类，封装了 ASM Tree API 的常用操作
- **Injector 系统** - 各种注入器实现，处理不同类型的字节码转换

框架通过 `AsmRegistry` 手动注册，或通过 `AsmScanner` 在运行期扫描 `@AsmMixin` 类后写入注册表。当需要转换类时，`AsmProcessor` 会查找所有相关的
Mixin，按路径匹配命中在前、精确目标命中在后的顺序应用转换规则；同一匹配来源内按 `@AsmMixin(priority = ...)`
从高到低排序，priority 相同时保持注册顺序，最终生成转换后的字节码。

## 工作原理

1. **注册阶段** - Mixin 类通过 `AsmRegistry` 或 `AsmScanner` 注册到框架中
2. **匹配阶段** - 当类需要转换时，框架根据类名查找所有匹配的 Mixin（路径匹配命中在前，精确目标命中在后；同一匹配来源内 priority 高者优先）
3. **转换阶段** - 框架按匹配列表顺序应用 Mixin；单个 Mixin 内部的 RETURN/TAIL 注入优先于 HEAD 注入，带 `@Group` 的处理器会在该 Mixin 全部方法级处理结束后统一校验组级命中数
4. **生成阶段** - 将转换后的 ClassNode 写回字节码数组

框架确保转换的顺序性和一致性，避免不同注入点之间的冲突，同时提供了完善的错误处理机制。

## 适用场景

- **游戏服务器开发** - 修改游戏逻辑、添加功能、修复 Bug
- **框架扩展** - 在不修改源码的情况下扩展第三方框架
- **性能优化** - 通过字节码级别优化提升性能
- **兼容性处理** - 适配不同版本的库或框架
- **功能增强** - 为现有类添加新功能或修改行为
- **调试和监控** - 注入日志、性能监控等代码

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
