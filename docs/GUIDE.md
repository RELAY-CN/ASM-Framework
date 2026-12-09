# ASM-Framework 使用指南

本文档提供 ASM-Framework 的详细使用指南和最佳实践。

## 目录

- [快速开始](#快速开始)
- [常见场景](#常见场景)
- [Handler 参数顺序](#handler-参数顺序)
- [最佳实践](#最佳实践)
- [调试技巧](#调试技巧)
- [故障排除](#故障排除)

## 快速开始

### 添加依赖

先在框架仓库执行 `gradle publishToMavenLocal -PreleaseVersion=local -PunsignedLocal`，再在消费项目的 `build.gradle.kts` 中添加：

```kotlin
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation("kim.der.relay-cn:ASM-Framework:local")
}
```

本地联调和 Maven Central 发布方式见[入门指南](getting-started.md)。

### 使用 ASM 注解

1. **创建 ASM 类**

```kotlin
import kim.der.relaycn.asm.api.annotation.*

@AsmMixin("com/example/TargetClass")
object MyAsm {
    
    @AsmInject(
        method = "targetMethod(Ljava/lang/String;)V",
        target = InjectionPoint.HEAD,
        cancellable = true
    )
    fun injectAtHead(callback: CallbackInfo) {
        if (shouldCancel()) {
            callback.cancel() // 取消原方法执行
        }
    }
    
    @ModifyArg(
        method = "process(Ljava/lang/String;)V",
        index = 0
    )
    fun modifyArg(original: String): String {
        return "modified: $original"
    }
    
    @Redirect(
        method = "doSomething()V",
        target = "java/lang/System.exit(I)V"
    )
    fun redirectExit(code: Int) {
        // 重定向方法调用
        println("Redirected: $code")
    }
}
```

2. **注册 ASM 类**

```kotlin
import kim.der.relaycn.asm.AsmRegistry
import kim.der.relaycn.asm.AsmScanner
import java.io.File

// 方式1: 手动注册
AsmRegistry.register(MyAsm::class.java)

// 方式2: 扫描包
AsmScanner.scanPackage("com.example.asms")

// 方式3: 扫描 JAR 文件
AsmScanner.scanJar(File("asms.jar"), "com.example.asms")

// 方式4: 使用路径匹配器注册
AsmRegistry.registerWithPathMatcher(MyAsm::class.java) { className ->
    className.startsWith("com/example/")
}
```

Class 便捷入口只读取名称与定义加载器，再解析资源字节；不会初始化 Kotlin object 或反射枚举成员。
类字面量本身允许 JVM 加载声明类。离线转换、资源已回收或资源委派与类定义不一致时，使用
`AsmRegistry.register(mixinBytes, mixinSource)`，直接传入准确的 classfile 和依赖来源。

同一目标类匹配多个 Mixin 时，路径匹配与精确注册统一按 `@AsmMixin(priority = ...)` 从高到低应用，
priority 相同则保持注册顺序。默认 `-1` 不允许跨 Mixin 重复修改同一方法；需要组合时，每个参与者都必须设置非 `-1` 的 priority。
后执行的 Mixin 使用前一次改写结果，例如 `@ModifyReturnValue` 依次接收前一个 handler 的返回值。

如果需要排查哪些类已注册、被跳过或 classfile 解析失败，可使用带结果的扫描入口：

```kotlin
val scanResult = AsmScanner.scanPackageWithResult("com.example.asms")
scanResult.failures.forEach { failure ->
    println("${failure.className}: ${failure.reason}")
}
```

3. **应用转换**

```kotlin
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.utils.transformer.ClassFileSource

val processor = AsmProcessor()
// 此处的 loader 应能提供目标类的依赖，允许与注册 Mixin 的加载器不同。
val source = ClassFileSource.fromLoader(loader)
val transformedBytes = processor.transform(
    className = "com/example/TargetClass",
    classfileBuffer = originalBytes,
    source = source
)
```

4. **可选：以 Java Agent 挂载**

独立 `agent` classifier JAR 包含 Kotlin/ASM 运行依赖，并声明 `Premain-Class` / `Agent-Class = kim.der.relaycn.asm.agent.AsmBootstrap`。

```bash
java -javaagent:ASM-Framework-0.0.2-agent.jar -cp your-app.jar com.example.Main
```

注意：

- 版本号按实际发布替换；普通库 JAR 用于依赖管理，独立启动使用 `-agent.jar`
- Mixin 仍需在目标类加载前通过 `AsmRegistry` / `AsmScanner` 注册
- `premain(String?, Instrumentation)` 与 `agentmain(String?, Instrumentation)` 是 JVM 标准入口；旧的单参数 `agentmain(Instrumentation)` 仅兼容宿主直接调用，已标记废弃
- Agent 安装时会设置 `canRetransform = true`，便于后续对已加载类做 retransform
- 同一份框架类定义的重复 premain/agentmain 只安装一次 transformer，避免 handler 重复执行
- `@AsmDelete` 会改变类结构，只能用于目标类初次定义前的加载转换或离线转换；JVM retransform/redefine 不允许删除已加载类的字段或方法
- `@WrapMethod` 和包裹 `invokedynamic` 的 `@WrapOperation` 会增加辅助方法，同样需要初次加载或离线转换，不能在已加载类的 retransform/redefine 中首次应用

动态 attach 或在运行期注册 Mixin 之后，已经加载的目标类不会自动改写。可以对它们执行一次 retransform：

```kotlin
import kim.der.relaycn.asm.agent.AsmBootstrap

val result = AsmBootstrap.retransformLoaded() // 默认每批 50 个类
result.failures.forEach { (type, cause) -> println("retransform 失败: ${type.name}: $cause") }
```

只处理已加载、可修改，并且在其加载器当前所用注册表中有 Mixin 匹配的类。某一批失败时会逐个重试，失败的类记录在 `failures` 中，其余类照常完成。Agent 未安装时抛出 `IllegalStateException`。上面关于结构性修改的限制同样适用：会增删字段或方法的 Mixin 在 retransform 中会失败。

### 多房间或插件的注册表隔离

默认 `AsmRegistry` 是共享的。不同来源的同名 Mixin 不会互相覆盖，但同一表中匹配同一目标的规则仍会组合执行。
这里的共享以同一份框架类定义为边界。child-first 插件须把 `kim.der.relaycn.asm` 包委派给 Agent 所在加载器；
若插件自己加载另一份框架 JAR，向该副本注册或绑定不会影响宿主 Agent。
需要每个房间或插件各用一组规则时，为每个环境创建注册表，并将其传给扫描器与处理器：

```kotlin
import kim.der.relaycn.asm.MixinRegistry
import kim.der.relaycn.asm.agent.AsmCore

val registry = MixinRegistry()
val result = AsmScanner.scanClassLoaderWithResult(mixinLoader, "example.mixins", registry)
check(result.failures.isEmpty()) { result.failures.toString() }
val processor = AsmProcessor(registry)
// 离线转换使用 processor.transform(name, bytes, targetSource)。
// 使用 Agent 时，在目标类加载前显式绑定：
AsmCore.bindRegistry(targetLoader, registry)
try {
    targetLoader.loadClass("example.Target")
    // 在此运行该环境；非内联 handler 及依赖必须对 targetLoader 可见。
} finally {
    // 先结束该环境的加载工作，再解除强引用；共享表由其所有者决定何时 clear。
    AsmCore.unbindRegistry(targetLoader)
    registry.clear()
}
```

绑定按 loader 身份精确匹配，不继承父 loader 的绑定，也不合并全局规则；绑定空表可使该 loader 暂时不应用规则。
绑定本身不安装 Agent；未安装时 `AsmCore.transform` 仍返回原字节。解绑后新转换恢复默认全局规则。
`clear()` 不回滚已经定义的类，不关闭 loader，在途转换可继续使用先前快照。

注册表隔离保证规则与缓存不串用；运行期状态还取决于 JVM 的类定义与委派。
只有目标环境各自定义 handler Class，静态字段和 Kotlin object `INSTANCE` 才各自独立；
如果都委派到父 loader 的同一个 handler Class，运行状态仍然共享。

### 支持的注解

- **@AsmMixin** - 标记 Mixin 类
- **@Group** - 将同一 Mixin 内多个处理器合并为一个组级命中数契约
- **@AsmDelete** - 删除目标方法或字段；在同一 Mixin 的最终转换阶段执行，目标不存在、构造器/类初始化器、结构性 handler 重叠或类级整类删除意图会在转换阶段失败
- **@AddInterface** - 为目标类追加接口声明；接口名会去除首尾空白，空白接口名会在转换阶段失败
- **@RemoveInterface** - 从目标类移除接口声明；接口名会去除首尾空白，空白接口名会在转换阶段失败
- **@AsmInject** - 在指定位置注入代码
- **@Argument / @This / @AllArguments** - 显式读取目标方法的指定形参、receiver 或全部形参
- **@FieldValue** - 在普通 handler 中读取当前目标类的字段值，包括 private 字段
- **@Thrown** - 在 `EXCEPTION_EXIT` 读取真正逸出方法的异常
- **@Overwrite** - 完全覆盖方法
- **@ModifyArg** - 修改方法参数
- **@ModifyArgs** - 修改方法调用、构造器调用或 `invokedynamic` 调用参数组
- **@ModifyReceiver** - 修改实例方法调用或实例字段访问 receiver
- **@WrapOperation** - 用可调用原操作的 handler 包裹方法调用、`invokedynamic` 调用、构造器调用、字段读取、字段写入、数组元素读写、字段来源或裸 `ARRAYLENGTH` 数组长度读取、类型转换、类型判断、局部变量读取或待写入值、条件跳转、switch selector、常量读取或即将抛出的异常；`INVOKE` 可按直接字符串实参过滤
- **@WrapMethod** - 用可调用原方法的 handler 包裹整个目标方法体
- **@WrapWithCondition** - 按条件跳过普通调用、`invokedynamic` 调用，或在调用完成后条件保留返回值，也可条件保留字段读取、字段写入、数组元素读取、数组元素写入、字段来源或裸 `ARRAYLENGTH` 数组长度读取、对象构造结果、局部变量读取或写入、类型转换、类型判断、常量加载、条件跳转、switch selector 或即将抛出的异常；`INVOKE` / `INVOKE_ASSIGN` 可按直接字符串实参过滤
- **@ModifyExpressionValue** - 修改表达式值；`INVOKE` / `INVOKE_ASSIGN` 可按直接字符串实参过滤
- **@ModifyVariable** - 修改方法参数或局部变量
- **@ModifyReturnValue** - 修改返回值
- **@ModifyConstant** - 修改常量值
- **@Redirect** - 重定向方法调用、`invokedynamic` 调用、构造器调用、字段访问、简单数组元素访问、字段来源或裸 `ARRAYLENGTH` 数组长度读取、局部变量读取或待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载或即将抛出的异常；`INVOKE` 可按直接字符串实参过滤
- **@RedirectAllMethods** - 将 `@Redirect` 应用于目标类所有普通方法，跳过构造器与类初始化器；`@Redirect.method` 不参与筛选，并按全类总命中数校验 `require` / `allow` / `expect`
- **@Shadow** - 引用目标类的字段/方法
- **@Accessor** - 生成字段访问器
- **@Invoker** - 调用私有方法
- **@Copy** - 复制方法到目标类
- **@Unique** - 避免复制辅助方法与目标类已有方法冲突
- **@AddField** - 添加字段
- **@RemoveField** - 移除字段
- **@RemoveMethod** - 移除方法；目标方法不存在时转换失败
- **@RemoveSynchronized** - 移除 synchronized；目标方法不存在时转换失败，并移除方法标志与 monitor 指令
- **@ReplaceAllMethods** - 替换所有普通方法，跳过构造器与类初始化器

`@AddInterface` / `@RemoveInterface` 的接口名会去除首尾空白，空白接口名会在转换阶段失败；新增时已存在的接口会去重，移除时目标类未声明的接口会跳过。

详细说明请参考 [API.md](API.md)

## 常见场景

### 场景 1: 拦截方法调用

```kotlin
@AsmMixin("com/example/Service")
object LoggingMixin {
    @AsmInject(method = "process(Ljava/lang/String;)V", target = InjectionPoint.HEAD)
    fun logProcess(callback: CallbackInfo, param: String) {
        println("Processing: $param")
    }

    @AsmInject(
        method = "process(Ljava/lang/String;)V",
        target = InjectionPoint.INVOKE,
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/io/PrintStream.println(Ljava/lang/String;)V",
            shift = Shift.BEFORE,
        ),
    )
    fun beforePrintln(message: String, param: String) {
        println("About to print $message for $param")
    }

    @AsmInject(
        method = "process(Ljava/lang/String;)V",
        target = InjectionPoint.INVOKE_STRING,
        at = At(
            value = InjectionPoint.INVOKE_STRING,
            target = "com/example/Audit.emit(Ljava/lang/String;)V",
            args = ["ldc=marker"],
        ),
        require = 1,
        allow = 1,
    )
    fun beforeMarkerAudit(param: String) {
        println("Audit marker in process: $param")
    }
}
```

普通 `@AsmInject` handler 首参可以是 `CallbackInfo`，非 `void` 目标方法也可以使用带返回值类型标注的
`CallbackInfoReturnable<T>`。`HEAD`、`TAIL`、`RETURN` 与字段、`NEW`、`CAST`、`INSTANCEOF`、`JUMP`、`SWITCH`、`CONSTANT`、`ARRAY_LENGTH`、`THROW`
等指令点注入可在回调参数后继续接收目标方法参数前缀。`INVOKE` 的 `Shift.BEFORE` / `Shift.AFTER`
注入会先接收匹配调用的方法参数前缀，再追加目标方法参数前缀，例如上面的 `message` 来自 `println` 调用点，
`param` 来自 `process` 目标方法。`INVOKE_ASSIGN` 默认在匹配调用完成后插入 handler；需要调用前注入时使用 `INVOKE`。
普通 `INVOKE` / `INVOKE_ASSIGN` 也可匹配 `invokedynamic` 调用；动态调用没有 receiver，handler 参数来自动态调用点描述符，
目标按 bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配。
普通 `INVOKE_STRING` 只观察普通方法调用实参中的直接 `LDC String`，必须在 `At.target` 写包含 owner 的 `owner.name(desc)` 或 `owner/name(desc)` 调用描述符，并在
`At.args` 中声明唯一一个 `ldc=value` 或 `string=value`。它不会把字符串传给 handler，也不会替换字符串；
handler 只能像上面的 `beforeMarkerAudit` 一样继续接收目标方法参数前缀。局部变量中的同值字符串、字符串拼接、
方法返回值或 `invokedynamic` 生成的字符串不会被 `INVOKE_STRING` 匹配。
`ldc=` / `string=` 后面的过滤值按字面量精确匹配，前后空格也会保留。
需要替换、包裹、条件控制或改写调用返回时，可在 `@Redirect(INVOKE)`、`@WrapOperation(INVOKE)`、
`@WrapWithCondition(INVOKE/INVOKE_ASSIGN)` 或 `@ModifyExpressionValue(INVOKE/INVOKE_ASSIGN)` 上使用同样格式过滤直接字符串实参调用点。
除 `Shift.REPLACE` 这类替换原操作的注入外，普通 `HEAD`、`TAIL`、`RETURN`、`INVOKE BEFORE/AFTER`、`INVOKE_ASSIGN`
和非替换指令点注入的 handler 返回值会被丢弃，不会改写目标方法返回结果。普通 `@AsmInject(CONSTANT)` 的 `Shift.REPLACE`
会用 handler 返回值替换原常量加载，但不会把原常量值传给 handler。

只有声明 `cancellable = true` 的可取消回调才能调用 `CallbackInfo.cancel()`；当前 `HEAD`、`TAIL` 与普通 `INVOKE` / `INVOKE_ASSIGN`
的 `BEFORE` / `AFTER` 注入会在取消后提前返回。
如果目标方法有返回值，可取消回调调用 `CallbackInfo.setReturnValue(...)` 也会自动标记取消并返回该值。
普通 `RETURN` 与非 `void` `TAIL` 注入会把原始返回值预置到 `CallbackInfo`，handler 可调用 `setReturnValue(null)` 把引用类型返回值明确替换为 `null`；
`TAIL` handler 修改后的回调返回值会写回原返回点。
handler 可用 `callback.isCancellable()` 判断当前回调是否允许取消，用 `callback.isCancelled()` 判断是否已经请求取消。
`CallbackInfoReturnable<T>` 继承自 `CallbackInfo`，可直接使用同一组 `cancel()`、`isCancellable()`、`isCancelled()`、`getReturnValue()` 与 `setReturnValue(...)`
方法，也可使用 `value` 属性、`setTypedReturnValue(value)`、`getTypedReturnValue()` 以及 `getReturnValueI()` 等 primitive getter，
适合让 handler 签名直接表达目标返回值类型并迁移 Mixin 风格代码。

#### 选取参数并记录方法失败

本节使用的新绑定和 `EXCEPTION_EXIT` 不包含在前文固定的 `fd45fcc0d3` 依赖中。
请先按[使用开发版](getting-started.md#使用开发版)从当前源码发布到 `mavenLocal()`，再运行以下示例。

为实例方法 `Service.send(long id, String route, double ratio)` 记录第二个参数与失败信息时，可以这样声明：

```kotlin
import kim.der.relaycn.asm.api.annotation.*

@AsmMixin("com/example/Service")
object SendTrace {
    @JvmStatic
    @AsmInject(method = "send(JLjava/lang/String;D)V")
    fun before(@Argument(1) route: String, @This service: Any, @Argument(2) ratio: Double) {
        println("service=$service route=$route ratio=$ratio")
    }

    @JvmStatic
    @AsmInject(method = "send(JLjava/lang/String;D)V", target = InjectionPoint.EXCEPTION_EXIT)
    fun failed(@Thrown failure: Throwable, @AllArguments inputs: Array<Any?>) {
        println("send failed: $failure, inputs=${inputs.contentToString()}")
    }
}
```

`@Argument` 按形参序号选取，`long` 和 `double` 各算一个参数，无需保留调试变量表。
`@AllArguments` 提供新数组并装箱基础类型；修改数组元素不会写回方法参数。
普通注入读取当前位置的值；异常出口保存入口参数，原方法的 catch/finally 先执行，只通知仍然逸出的异常。
回调正常结束后继续抛出同一个异常；回调自身失败会正常传播。

这些绑定用于非 inline `@AsmInject`；静态方法不能使用 `@This`，异常出口不支持构造方法或取消返回。
普通注入位置的参数槽被复用为不兼容类型会在转换时失败。完整边界和调用点参数区别见
[显式参数绑定](API.md#显式参数绑定)与 [EXCEPTION_EXIT](API.md#exception_exit)，可执行用例见
[注解测试索引](ANNOTATION_USAGE.md)。

需要在普通 `@AsmInject` 中只读观察局部变量时，可以在 `TAIL` / `RETURN` 或普通指令点 handler 参数上显式标记 `@Local`：

```kotlin
@AsmMixin("com/example/Target")
object ReturnLocalAuditMixin {
    @AsmInject(
        method = "format(Ljava/lang/String;)Ljava/lang/String;",
        target = InjectionPoint.RETURN,
        require = 1,
        allow = 1,
    )
    @JvmStatic
    fun afterFormat(
        callback: CallbackInfoReturnable<String>,
        @Local(name = "second") second: String,
        input: String,
    ) {
        println("input=$input second=$second result=${callback.value}")
    }
}
```

普通指令点也可以只读捕获同一作用域内的局部变量，而不接收或替换该指令本身的栈顶值：

```kotlin
@AsmInject(
    method = "format(Ljava/lang/String;)Ljava/lang/String;",
    target = InjectionPoint.LOAD,
    at = At(value = InjectionPoint.LOAD, args = ["name=second"]),
    require = 1,
    allow = 1,
)
@JvmStatic
fun beforeReadSecond(
    @Local(name = "first") first: String,
    input: String,
) {
    println("input=$input first=$first")
}
```

`@Local` 适合日志、诊断和取消判断这类只读观察局部变量的场景。它读取当前注入锚点可见的
LocalVariableTable 局部变量，缺少调试变量表、缺少匹配名称或槽位类型不兼容时会在转换阶段失败；变量名不稳定但
LocalVariableTable 仍保留时，可改用 `@Local(index = N)` 按槽位过滤。`INVOKE` / `INVOKE_ASSIGN` 注入仍按调用点参数协议传参。
如果需要写回局部变量，应使用
`@ModifyVariable`、`@ModifyExpressionValue`、`@Redirect`、`@WrapOperation` 或 `@WrapWithCondition`。

当目标方法内有多个相同调用、字符串实参调用点、字段读写点、局部变量读写点、对象创建点、类型转换点、类型判断点、跳转点、switch、常量、裸数组长度或抛异常点时，可以用 `Slice` 把普通 `INVOKE`、`INVOKE_ASSIGN`、`INVOKE_STRING`、`FIELD`、`FIELD_ASSIGN`、`LOAD`、`STORE`、`NEW`、`CAST`、`INSTANCEOF`、`JUMP`、`SWITCH`、`CONSTANT`、`ARRAY_LENGTH` 或 `THROW`
注入限制在一段边界内。
支持 `Slice` 的注解可使用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 与 `CONSTANT` 作为切片边界。
默认 `At()` 表示未声明边界；显式边界必须提供非空 `At.target`，字段边界必须包含字段名。
`from` 或 `to` 边界未命中时按空范围处理，边界指令本身不参与候选匹配，`ordinal` 会在切片内重新计数。

```kotlin
@AsmInject(
    target = InjectionPoint.INVOKE,
    at = At(
        value = InjectionPoint.INVOKE,
        target = "java/lang/String.trim()Ljava/lang/String;",
    ),
    slice = Slice(
        from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
        to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
    ),
    require = 1,
    allow = 1,
)
fun process(value: String) {
    println(value)
}
```

普通 `@AsmInject(INVOKE)` 的 `Shift.BEFORE` / `Shift.AFTER` handler 会先接收匹配调用参数前缀，
再接收目标方法参数前缀；引用或数组参数可用父类、接口、`Any` 或 `Object` 接收，基础类型仍需精确匹配。
省略 `method` 时，handler 名称必须与目标方法名一致，框架会按注入点和 handler 签名匹配唯一同名目标方法；多个兼容重载需要显式指定完整方法签名。

`from` 边界之后、`to` 边界之前的调用点、带直接字符串常量实参的调用点、字段读写指令、局部变量读写指令、对象创建、类型转换指令、跳转指令、switch 指令、常量加载、裸数组长度或抛异常指令才会参与匹配，边界本身不会被注入；
`ordinal` 会在切片内重新计数。

普通 `@AsmInject(JUMP)` 只在匹配跳转指令前后插入 handler，不接收也不改写跳转条件栈值或跳转目标；`At.target`
可省略以匹配所有跳转，也可写 `IFEQ`、`IF_ICMPGT` 或对应数字操作码来过滤具体跳转类型。需要改变控制流时应使用更专门的重定向或表达式改写能力。
普通 `@AsmInject(SWITCH)` 只在 `tableswitch` 或 `lookupswitch` 指令前后插入 handler，不接收也不改写 selector，且不支持 `At.target`。需要直接替换 switch selector 时可使用 `@Redirect(SWITCH)`；需要保留原指令并改写 selector 时可使用 `@ModifyExpressionValue(SWITCH)`；需要保留可调用原 selector 的操作句柄时可使用 `@WrapOperation(SWITCH)`；只需要按额外条件决定是否保留原 selector 时可使用 `@WrapWithCondition(SWITCH)`。
普通 `@AsmInject(CONSTANT)` 的 `BEFORE` / `AFTER` 只在匹配常量加载指令前后插入 handler，不接收也不替换常量值；`Shift.REPLACE`
会删除原常量加载，并把 handler 返回值作为新的常量表达式值。`At.target`
可省略以匹配所有常量，也可写字符串、数字、`null`、类名或方法描述符等常量文本来过滤。需要基于原常量值计算新值时，应使用 `@ModifyConstant`、`@Redirect(CONSTANT)`、`@ModifyExpressionValue(CONSTANT)` 或 `@WrapOperation(CONSTANT)`。
普通 `@AsmInject(ARRAY_LENGTH)` 只在裸 `ARRAYLENGTH` 指令前后插入 handler，不接收数组引用或长度值，不替换长度结果，也不使用 `At.target` 或 `At.args`；字段来源数组长度仍使用 `FIELD + args = ["array=length"]`。
普通指令点的 `Shift.REPLACE` 只有 `CONSTANT` 会删除并替换匹配指令；`FIELD`、`FIELD_ASSIGN`、`LOAD`、`STORE`、`NEW`、`CAST`、`INSTANCEOF`、`JUMP`、`SWITCH`、`ARRAY_LENGTH` 与 `THROW` 仍只按观察插入处理。
如果需要替换字段、局部变量、数组长度、类型判断、switch 或异常表达式，应改用 `@Redirect`、`@ModifyExpressionValue`、`@WrapOperation` 或 `@WrapWithCondition`。

### 场景 2: 修改参数与局部变量

```kotlin
@AsmMixin("com/example/Validator")
object ValidationMixin {
    @ModifyArg(method = "validate(Ljava/lang/String;Ljava/lang/String;)Z", index = 1)
    fun sanitizeInput(candidate: String, userId: String): String = "$userId:${candidate.trim().lowercase()}"

    @ModifyArg(index = 0)
    fun normalizeName(name: String): String = name.trim()

    @ModifyArg(
        method = "buildMessage(Ljava/lang/String;I)Ljava/lang/String;",
        index = 0,
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;",
        ),
        ordinal = 0,
    )
    fun rewriteConcatArgument(input: String, prefix: String, count: Int): String = "$prefix:${input.trim()}#$count"

    @ModifyArg(
        method = "buildMessage(Ljava/lang/String;I)Ljava/lang/String;",
        index = 0,
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;",
        ),
    )
    fun rewriteObjectArgument(input: Any): String = input.toString().trim()

    @ModifyArg(
        method = "buildMessage(Ljava/lang/String;I)Ljava/lang/String;",
        index = 0,
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;",
            args = ["ldc=unsafe"],
        ),
        require = 1,
        allow = 1,
    )
    fun rewriteLiteralConcatArgument(input: String): String = input.replace("unsafe", "safe")

    @ModifyArg(
        method = "buildMessage(Ljava/lang/String;I)Ljava/lang/String;",
        index = 0,
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;",
        ),
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    fun rewriteConcatArgumentInTrace(input: String): String = input.trim()

    @ModifyArgs(
        method = "join(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com/example/Text.combine(Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;",
            args = ["string=legacy"],
        ),
        require = 1,
        allow = 1,
    )
    fun rewriteLegacyJoinArguments(args: Args) {
        args.set(0, "modern")
        args.set(1, "normalized")
    }

    @ModifyArgs(
        method = "join(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com/example/Text.combine(Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;",
        ),
        ordinal = 0,
    )
    fun rewriteJoinArguments(args: Args, prefix: String, count: Int) {
        check(args.size == 3)
        val joined = args.joinToString(separator = "|")
        args.setAll("$prefix:${joined.substringBefore('|').trim()}", "normalized", count)
    }

    @ModifyArgs(
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com/example/Text.combine(Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;",
        ),
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    fun rewriteJoinArgumentsInTrace(args: Args) {
        args.set(1, "traced")
    }

    @ModifyReceiver(
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;",
        ),
    )
    fun rewriteConcatReceiver(receiver: String, prefix: String, count: Int): String = "$prefix$count"

    @ModifyReceiver(
        method = "decorate(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(value = InjectionPoint.INVOKE),
    )
    fun rewriteCompatibleReceiver(receiver: String): String = receiver.trim()

    @ModifyReceiver(
        method = "decorate(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;",
        ),
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    fun rewriteConcatReceiverInTrace(receiver: String): String = "traced-$receiver"

    @ModifyReceiver(
        method = "displayName(Ljava/lang/String;)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.name:Ljava/lang/String;",
        ),
    )
    fun rewriteNameReadReceiver(player: Any, fallback: String): Any =
        selectFallbackPlayer(player, fallback)

    @ModifyReceiver(
        method = "rename(Ljava/lang/String;Ljava/lang/String;)V",
        at = At(
            value = InjectionPoint.FIELD_ASSIGN,
            target = "com/example/Player.name:Ljava/lang/String;",
        ),
    )
    fun rewriteNameWriteReceiver(player: Any, name: String, source: String): Any =
        selectWritablePlayer(player, name, source)

    // FIELD / FIELD_ASSIGN 的显式 target 可写 owner.field:desc、field:desc 或 field，字段名必填。
    @WrapOperation(
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;",
        ),
    )
    fun decorate(
        receiver: String,
        value: String,
        operation: Operation<String>,
        prefix: String,
        count: Int,
    ): String = operation.call("$prefix$count", value)

    @WrapOperation(
        method = "decorate(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(value = InjectionPoint.INVOKE),
    )
    fun decorateCompatibleCall(
        receiver: String,
        value: String,
        operation: Operation<String>,
    ): String = operation.call(receiver, "compatible-$value")

    @WrapOperation(
        method = "decorate(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;",
        ),
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    fun wrapConcatInTrace(
        receiver: String,
        value: String,
        operation: Operation<String>,
    ): String = operation.call(receiver, "traced-$value")

    @WrapOperation(
        method = "displayName(Ljava/lang/String;)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.name:Ljava/lang/String;",
        ),
    )
    fun wrapNameRead(
        player: Any,
        operation: Operation<String>,
        fallback: String,
    ): String = operation.call(player).ifBlank { fallback }

    @WrapOperation(
        method = "rename(Ljava/lang/String;Ljava/lang/String;)V",
        at = At(
            value = InjectionPoint.FIELD_ASSIGN,
            target = "com/example/Player.name:Ljava/lang/String;",
        ),
    )
    fun wrapNameWrite(
        player: Any,
        value: String,
        operation: Operation<Unit>,
        name: String,
        source: String,
    ) {
        operation.call(player, "$source:$value")
        operation.call(player, name)
    }

    @WrapOperation(
        method = "routeName(I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.routes:[Ljava/lang/String;",
            args = ["array=get"],
        ),
    )
    fun wrapRouteRead(
        routes: Array<String>,
        index: Int,
        operation: Operation<String>,
    ): String = "route:${operation.call(routes, index)}"

    @WrapOperation(
        method = "routeCount()I",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.routes:[Ljava/lang/String;",
            args = ["array=length"],
        ),
    )
    fun wrapRouteCount(
        routes: Array<String>,
        operation: Operation<Int>,
    ): Int = operation.call(routes).coerceAtLeast(1)

    @WrapOperation(
        method = "localRouteCount(I)I",
        at = At(value = InjectionPoint.ARRAY_LENGTH),
    )
    fun wrapLocalRouteCount(
        routes: Any,
        operation: Operation<Int>,
        bonus: Int,
    ): Int = operation.call(routes) + bonus

    @WrapOperation(
        method = "setRoute(ILjava/lang/String;Z)V",
        at = At(
            value = InjectionPoint.FIELD_ASSIGN,
            target = "com/example/Player.routes:[Ljava/lang/String;",
            args = ["array=set"],
        ),
    )
    fun wrapRouteWrite(
        routes: Array<String>,
        index: Int,
        value: String,
        operation: Operation<Unit>,
        routeIndex: Int,
        route: String,
        writable: Boolean,
    ) {
        if (writable && index == routeIndex) {
            operation.call(routes, index, "checked:$route")
        }
    }

    @WrapOperation(
        method = "createRoute(Ljava/lang/String;)Ljava/lang/StringBuilder;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/StringBuilder.<init>(Ljava/lang/String;)V",
        ),
    )
    fun wrapRouteBuilder(
        value: String,
        operation: Operation<StringBuilder>,
        prefix: String,
    ): StringBuilder = operation.call("$prefix:$value")

    @WrapOperation(
        method = "createRouteByType(Ljava/lang/String;)Ljava/lang/StringBuilder;",
        at = At(value = InjectionPoint.NEW, target = "java/lang/StringBuilder"),
    )
    fun wrapRouteBuilderByNew(
        value: String,
        operation: Operation<StringBuilder>,
        prefix: String,
    ): StringBuilder = operation.call("new:$prefix:$value")

    @WrapOperation(
        method = "label()Ljava/lang/String;",
        at = At(value = InjectionPoint.CONSTANT, target = "vanilla"),
    )
    fun wrapLabelConstant(
        value: String,
        operation: Operation<String>,
    ): String = "wrapped-$value-${operation.call()}"

    @WrapOperation(
        method = "choose(IZ)Ljava/lang/String;",
        at = At(value = InjectionPoint.JUMP, target = "IFLE"),
    )
    fun wrapBranch(
        original: Boolean,
        operation: Operation<Boolean>,
        score: Int,
        forceFallback: Boolean,
    ): Boolean = forceFallback || operation.call(original)

    @WrapOperation(
        method = "chooseRoute(I)Ljava/lang/String;",
        at = At(value = InjectionPoint.SWITCH),
    )
    fun wrapSwitchSelector(
        selector: Int,
        operation: Operation<Int>,
        requested: Int,
    ): Int =
        if (requested < 0) 0 else operation.call(selector)

    @WrapOperation(
        method = "failRoute(Ljava/lang/String;)V",
        at = At(value = InjectionPoint.THROW, target = "java.lang.IllegalStateException"),
    )
    fun wrapRouteFailure(
        throwable: Throwable,
        operation: Operation<Throwable>,
        route: String,
    ): Throwable = IllegalArgumentException("$route:${operation.call(throwable).message}")

    @WrapMethod(method = "decorateWhole(Ljava/lang/String;I)Ljava/lang/String;")
    fun wrapDecorateWhole(
        prefix: String,
        count: Int,
        operation: Operation<String>,
    ): String = operation.call(prefix.trim(), count + 1).uppercase()

    @WrapWithCondition(
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com/example/Audit.emit(Ljava/lang/String;)V",
        ),
    )
    fun notify(message: String, prefix: String, count: Int): Boolean =
        count > 0 && message.startsWith(prefix)

    @WrapWithCondition(
        method = "notify(Ljava/lang/String;I)V",
        at = At(value = InjectionPoint.INVOKE),
    )
    fun shouldRunCompatibleVoidCall(message: String): Boolean =
        message.isNotBlank()

    @WrapWithCondition(
        method = "notify(Ljava/lang/String;I)V",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "com/example/Audit.emit(Ljava/lang/String;)V",
        ),
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    fun shouldEmitAuditInsideTrace(message: String, prefix: String, count: Int): Boolean =
        count > 0 && message.startsWith(prefix)

    @WrapWithCondition(
        method = "setEndpoint(Ljava/lang/String;Ljava/lang/String;)V",
        at = At(
            value = InjectionPoint.FIELD_ASSIGN,
            target = "com/example/Client.endpoint:Ljava/lang/String;",
        ),
    )
    fun shouldWriteEndpoint(client: Any, value: String, endpoint: String, profile: String): Boolean {
        client.hashCode()
        return value == endpoint && profile != "readonly"
    }

    @WrapWithCondition(
        method = "setRoute(ILjava/lang/String;Z)V",
        at = At(
            value = InjectionPoint.FIELD_ASSIGN,
            target = "com/example/Player.routes:[Ljava/lang/String;",
            args = ["array=set"],
        ),
    )
    fun shouldWriteRoute(
        routes: Array<String>,
        index: Int,
        value: String,
        routeIndex: Int,
        route: String,
        writable: Boolean,
    ): Boolean = index == routeIndex && value == route && writable

    @WrapWithCondition(
        method = "readRoute(I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.routes:[Ljava/lang/String;",
            args = ["array=get"],
        ),
    )
    fun shouldUseRoute(route: String, routeIndex: Int): Boolean =
        routeIndex >= 0 && route.isNotBlank()

    @WrapWithCondition(
        method = "routeCount()I",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.routes:[Ljava/lang/String;",
            args = ["array=length"],
        ),
    )
    fun shouldUseRouteCount(length: Int): Boolean =
        length <= 128

    @WrapWithCondition(
        method = "localRouteCount(I)I",
        at = At(value = InjectionPoint.ARRAY_LENGTH),
    )
    fun shouldUseLocalRouteCount(length: Int, bonus: Int): Boolean =
        length + bonus <= 128

    @WrapWithCondition(
        method = "buildName(Ljava/lang/String;)Ljava/lang/StringBuilder;",
        at = At(value = InjectionPoint.NEW, target = "java/lang/StringBuilder"),
    )
    fun shouldKeepBuilder(builder: StringBuilder, name: String): Boolean =
        name.isNotBlank() && builder.capacity() >= 0

    @WrapWithCondition(
        method = "castName(Ljava/lang/Object;)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.CAST,
            target = "java/lang/String",
        ),
    )
    fun shouldUseCastValue(value: String, raw: Any): Boolean =
        value.isNotBlank() && value === raw

    @ModifyExpressionValue(
        method = "format(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.trim()Ljava/lang/String;",
        ),
    )
    fun rewriteTrimResult(value: String, prefix: String, count: Int): String = "$prefix:${value.lowercase()}#$count"

    @ModifyExpressionValue(
        method = "format(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(value = InjectionPoint.INVOKE),
    )
    fun rewriteCompatibleStringCall(value: String, prefix: String, count: Int): String =
        "$prefix:${value.lowercase()}#$count"

    @ModifyExpressionValue(
        method = "format(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.trim()Ljava/lang/String;",
        ),
    )
    fun rewriteTrimResultFromAny(value: Any, prefix: String, count: Int): String =
        "$prefix:${value.toString().lowercase()}#$count"

    @ModifyExpressionValue(
        method = "format(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.trim()Ljava/lang/String;",
        ),
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    fun rewriteTrimResultInTrace(value: String, prefix: String, count: Int): String =
        "$prefix:${value.lowercase()}#$count"

    @ModifyExpressionValue(
        method = "concatLabel(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/invoke/StringConcatFactory.makeConcatWithConstants(Ljava/lang/String;I)Ljava/lang/String;",
        ),
    )
    fun rewriteStringConcatResult(value: String, prefix: String, count: Int): String =
        "$value:$prefix$count"

    @ModifyExpressionValue(
        method = "displayName(Ljava/lang/String;)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.name:Ljava/lang/String;",
        ),
    )
    fun rewriteFieldValue(value: String, fallback: String): String = value.ifBlank { fallback }

    @ModifyExpressionValue(
        method = "storeDisplayName(Ljava/lang/String;)V",
        at = At(
            value = InjectionPoint.FIELD_ASSIGN,
            target = "com/example/Player.name:Ljava/lang/String;",
        ),
    )
    fun rewriteAssignedFieldValue(value: String): String = value.trim()

    @ModifyExpressionValue(
        method = "routeName(I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.routes:[Ljava/lang/String;",
            args = ["array=get"],
        ),
    )
    fun rewriteRouteValue(value: String, index: Int): String = "$index:$value"

    @ModifyExpressionValue(
        method = "routeCount(Ljava/lang/String;)I",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.routes:[Ljava/lang/String;",
            args = ["array=length"],
        ),
    )
    fun rewriteRouteCount(value: Int, prefix: String): Int = value + prefix.length

    @ModifyExpressionValue(
        method = "localRouteCount(I)I",
        at = At(value = InjectionPoint.ARRAY_LENGTH),
    )
    fun rewriteLocalRouteCount(value: Int, bonus: Int): Int = value + bonus

    @ModifyExpressionValue(
        method = "writeName(ILjava/lang/String;)V",
        at = At(
            value = InjectionPoint.FIELD_ASSIGN,
            target = "com/example/Player.names:[Ljava/lang/String;",
            args = ["array=set"],
        ),
    )
    fun rewriteArrayWriteValue(value: String): String = value.trim()

    @ModifyExpressionValue(
        method = "newBuffer(Ljava/lang/String;)Ljava/lang/StringBuilder;",
        at = At(
            value = InjectionPoint.NEW,
            target = "java/lang/StringBuilder",
        ),
    )
    fun rewriteConstructedBuffer(value: StringBuilder, prefix: String): StringBuilder =
        StringBuilder("$prefix:${value.length}")

    @ModifyExpressionValue(
        method = "castName(Ljava/lang/Object;)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.CAST,
            target = "java/lang/String",
        ),
    )
    fun rewriteCastValue(value: String, raw: Any): String = "$raw:${value.trim()}"

    @ModifyExpressionValue(
        method = "isNamed(Ljava/lang/Object;Z)Z",
        at = At(
            value = InjectionPoint.INSTANCEOF,
            target = "java/lang/String",
        ),
    )
    fun rewriteInstanceofResult(value: Boolean, raw: Any, force: Boolean): Boolean =
        value || force

    @ModifyExpressionValue(
        method = "chooseRoute(I)Ljava/lang/String;",
        at = At(value = InjectionPoint.SWITCH),
    )
    fun rewriteSwitchSelector(value: Int, requested: Int): Int =
        if (requested < 0) 0 else value

    @ModifyExpressionValue(
        method = "fail(Ljava/lang/String;)V",
        at = At(value = InjectionPoint.THROW),
    )
    fun rewriteThrownException(value: Throwable, reason: String): IllegalArgumentException =
        IllegalArgumentException("$reason:${value.message}", value)

    @ModifyVariable(
        method = "validate(Ljava/lang/String;)Z",
        at = At(value = InjectionPoint.HEAD),
        index = 1,
    )
    fun rewriteInputAtHead(input: String): String = input.trim()

    @ModifyVariable(
        at = At(value = InjectionPoint.HEAD),
        index = 1,
    )
    fun validate(input: String): String = input.trim()

    @ModifyVariable(
        method = "validate(Ljava/lang/String;)Z",
        at = At(value = InjectionPoint.HEAD),
    )
    fun rewriteOnlyStringAtHead(input: String): String = input.trim()

    @ModifyVariable(
        method = "validate(Ljava/lang/String;)Z",
        at = At(value = InjectionPoint.HEAD),
        index = 1,
    )
    fun rewriteObjectInputAtHead(input: Any): String = input.toString().trim()

    @ModifyVariable(
        method = "merge(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
        at = At(value = InjectionPoint.HEAD),
        ordinal = 1,
    )
    fun rewriteSecondString(input: String): String = input.trim()

    @ModifyVariable(
        method = "normalize(Ljava/lang/String;)Ljava/lang/String;",
        at = At(value = InjectionPoint.STORE),
        ordinal = 0,
    )
    fun rewriteStoredLocal(value: String, rawInput: String): String = "$rawInput:${value.trim()}"

    @ModifyVariable(
        method = "normalize(Ljava/lang/String;)Ljava/lang/String;",
        at = At(value = InjectionPoint.LOAD),
        argsOnly = true,
        ordinal = 0,
    )
    fun rewriteLoadedArgumentOnly(value: String): String = value.trim()

    @ModifyVariable(
        method = "normalizeInTrace(Ljava/lang/String;)Ljava/lang/String;",
        at = At(value = InjectionPoint.STORE),
        ordinal = 0,
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    fun rewriteStoredLocalInTrace(value: String): String = value.trim()

    @ModifyVariable(
        method = "readNormalized()Ljava/lang/String;",
        at = At(value = InjectionPoint.LOAD),
        index = 1,
    )
    fun rewriteBeforeLoad(value: String): String = value.trim()

    @ModifyVariable(
        method = "readNormalized()Ljava/lang/String;",
        at = At(value = InjectionPoint.LOAD),
        index = 1,
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    fun rewriteBeforeLoadInTrace(value: String): String = value.trim()
}
```

`@ModifyArg` 默认使用目标方法入口参数索引；入口模式下 `index < 0` 时会按 handler 首参、返回类型和后续目标方法参数前缀推断唯一兼容参数，多个参数都兼容时需要显式写出 `index`。省略 `method` 时，入口参数模式会按 handler 名称、`index` 或推断出的目标参数、handler 首参、返回类型和后续目标方法参数前缀推断唯一同名目标方法，调用点模式会按实际兼容调用点推断唯一同名目标方法；若有多个兼容重载，应显式写出 `method`。当 `at.value = InjectionPoint.INVOKE` 时，会用 `at.target` 匹配目标方法调用、构造器调用或 `invokedynamic` 调用，并把 `index` 解释为目标调用的参数索引；调用点模式下 `index < 0` 时也会按 handler 首参、返回类型和目标方法参数前缀推断唯一兼容调用参数，多个调用参数都兼容时需要显式写出 `index`。省略 `at.target` 时，会按 `index` 指向或推断出的调用参数类型、handler 首参、返回类型和后续目标方法参数前缀筛选兼容调用点，不兼容候选不计入 `ordinal` 或命中数。`at.args` 可声明唯一的 `ldc=<string>` 或 `string=<string>`，只匹配调用参数直接来自该 `LDC String` 的候选；局部变量、字符串拼接、方法返回值和 receiver 来源不会命中，过滤后再计算 `ordinal` 与命中数。handler 第一个参数接收被修改的原参数并返回同类型的新值；对象或数组参数可声明为原值类型的父类、接口、`Any` 或 `Object` 接收，返回值对引用类型可为原参数类型的可赋值子类型，也可用 `Any` 或 `Object` 作为泛型引用返回类型，框架会在 handler 调用后转换回原参数类型，基础类型仍需精确匹配。构造器调用使用 `<init>` 目标，只能修改构造器描述符内的参数，不暴露未初始化 receiver；`invokedynamic` 调用没有 receiver，目标按 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配；后续参数可继续接收目标方法参数前缀；调用点模式可用 `ordinal` 只选择第 N 个匹配调用点，也可用 `Slice` 限制匹配范围。关键参数补丁可设置 `require` / `allow` 约束实际修改数量，目标字节码漂移时会在转换阶段失败；`expect` 适合调试期记录期望命中数，不一致时只输出警告。`@ModifyArgs` 用于同一个方法调用、构造器调用或 `invokedynamic` 调用需要同时改写多个参数的场景，handler 第一个参数为 `Args`，可通过 `args.get<T>(index)` 或 `args[index]` 读取调用参数，通过 `args.set(index, value)` 或 `args[index] = value` 写回兼容类型的新值，也可用 `args.setAll(...)` 在数量匹配时一次替换整组参数；`args.setAll(...)` 数量不匹配会抛出 `IllegalArgumentException` 且不会部分写入。`args.size` 与 `args.size()` 可读取参数数量，`Args` 实现了 `Iterable<Any?>`，因此支持 `for (value in args)`、`joinToString` 与 `map` 等标准集合扩展。省略 `method` 时会按 handler 名称、`at.target` 调用点、handler 签名和实际兼容调用点推断唯一同名目标方法，省略 `at.target` 时会扫描普通方法调用、构造器调用或 `invokedynamic` 调用，可用 `ordinal`、`Slice`、`require` / `allow`、直接字符串实参过滤或显式目标收窄。`ModifyArgs` 同样支持唯一的 `at.args = ["ldc=<string>"]` 或 `["string=<string>"]` 直接字符串实参过滤，不匹配 receiver、局部变量、拼接字符串或方法返回值。构造器调用使用 `<init>` 目标，`Args` 只包含构造器参数，不包含未初始化 receiver；`invokedynamic` 调用没有 receiver，按 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配；对象或数组参数可声明为原值类型的父类、接口、`Any` 或 `Object`；后续参数同样可接收目标方法参数前缀，也支持用 `Slice` 限制匹配范围。关键参数组补丁同样可设置 `require` / `allow` / `expect`，按实际改写的调用点数量校验命中契约。`from` 边界之后、`to` 边界之前的调用才会参与匹配，边界本身不会被修改，`ordinal` 会在切片内重新计数。`@ModifyReceiver` 用于只替换实例方法调用、实例字段读取或实例字段写入的 receiver，handler 第一个参数接收原 receiver；省略 `method` 时会按 handler 名称、receiver 操作点、handler 签名和实际兼容候选推断唯一同名目标方法，省略 `INVOKE`、`FIELD` 或 `FIELD_ASSIGN` 目标时也会按兼容候选参与推断。省略 `INVOKE` 调用目标时，会按 handler 首参与返回类型筛选兼容的实例调用 receiver，静态调用、构造器调用和不兼容实例调用不计入 `ordinal` 或命中数；`INVOKE` 可在 `At.args` 中声明唯一的 `ldc=<string>` 或 `string=<string>` 直接字符串实参过滤，只检查调用参数来源，不匹配 receiver，过滤后再计算 `ordinal` 与命中数；字段 receiver 模式不消费 `At.args`，携带会在转换阶段失败；省略 `FIELD` 字段目标时，会按 handler 首参与返回类型筛选兼容的实例字段读取 receiver，静态字段和不兼容字段读取不计入 `ordinal` 或命中数；省略 `FIELD_ASSIGN` 字段目标时，会按 handler 首参与返回类型筛选兼容的实例字段写入 receiver，静态字段和不兼容字段写入不计入 `ordinal` 或命中数。对象或数组 receiver 可声明为原 receiver 类型的父类、接口、`Any` 或 `Object`，并返回兼容的新 receiver，框架会在 handler 调用后把结果转换回原 receiver 类型。`INVOKE` 会保留原调用参数，`FIELD` 会继续读取新 receiver 上的字段，`FIELD_ASSIGN` 会把原待写入值写到新 receiver，三种模式都可用 `Slice` 限制 receiver 改写范围，后续参数可接收目标方法参数前缀。关键 receiver 补丁同样可设置 `require` / `allow` / `expect`，按实际改写的 receiver 数量校验命中契约；设置 `ordinal` 时最多命中对应序号的 1 个 receiver。静态方法、构造器调用和静态字段没有可改写 receiver，会在转换阶段失败。

`@WrapOperation` 用于把匹配方法调用、`invokedynamic` 调用、构造器调用、字段读取、字段写入、数组元素读写、数组长度读取、类型转换、类型判断、局部变量读取或待写入值、条件跳转、switch selector、常量读取或即将抛出的异常替换为 handler，并通过 `Operation`
保留执行原操作的能力。实例调用 handler 先接收 receiver 和调用参数，静态调用 handler 只接收调用参数；省略 `INVOKE` 调用目标时，
框架会按 handler 栈参数、`Operation` 位置与返回类型筛选兼容的普通调用、`invokedynamic` 调用或构造器调用，不兼容候选不计入 `ordinal` 或命中数；
调用模式可在 `At.args` 中声明唯一的 `ldc=<string>` 或 `string=<string>` 直接字符串实参过滤，过滤后再计算 `ordinal` 与命中数；
`invokedynamic` 调用没有 receiver，handler 先接收动态调用点描述符中的参数，再接收 `Operation<R>`，目标按 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配，`operation.call(...)` 只传动态调用点参数；构造器模式可通过 `INVOKE + <init>` 目标指定，也可通过 `NEW` 与类型目标指定；`NEW` 目标可写
`java/lang/StringBuilder` 或 `java.lang.StringBuilder`，handler 先接收构造器参数，不接收未初始化 receiver；
`GETFIELD` handler 先接收字段 owner，`GETSTATIC` handler 不接收字段 owner；省略 `FIELD` 字段目标时，
框架会按 handler 字段 owner 参数、`Operation` 位置与返回类型筛选兼容字段读取，不兼容字段读取不计入 `ordinal` 或命中数；`PUTFIELD` handler
先接收字段 owner 和待写入值，`PUTSTATIC` handler 先接收待写入值；省略 `FIELD_ASSIGN` 字段目标时，会按 handler 字段 owner 参数、待写入值、`Operation`
位置与返回类型筛选兼容字段写入，不兼容字段写入不计入 `ordinal` 或命中数；数组读取模式通过
`FIELD + args = ["array=get"]` 指定，handler 接收数组引用、`Int` 索引与 `Operation<R>`；数组写入模式
通过 `FIELD_ASSIGN + args = ["array=set"]` 指定，handler 接收数组引用、`Int` 索引、待写入元素值与
`Operation<Unit>`；字段来源数组长度模式通过 `FIELD + args = ["array=length"]` 指定，handler 接收数组引用与
`Operation<Int>`；非字段来源的裸 `ARRAYLENGTH` 使用 `ARRAY_LENGTH`，不使用 `At.target` 或 `At.args`，handler 接收 `Any` / `Object` 数组引用与 `Operation<Int>`，`operation.call(array)` 返回原长度；局部变量读取模式通过 `LOAD` 指定，不使用 `At.target`，可用 `args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤，handler 接收 `xLOAD` 读取出的栈顶表达式值与 `Operation<T>`，`operation.call(original)` 会返回传入的原读取值，handler 返回值只替换这一次读取结果，不写回槽位；局部变量写入模式通过 `STORE` 指定，不使用 `At.target`，可用同样的槽位或名称过滤，handler 接收 `xSTORE` 消费前的待写入栈顶值与 `Operation<T>`，`operation.call(original)` 会返回传入的待写入值，handler 返回值交给原 `xSTORE` 继续写入槽位；名称过滤依赖目标 class 保留调试变量表，缺失时不会命中，应改用槽位或 `ordinal`；类型转换模式通过 `CAST` 与类型目标指定，handler 接收待转换对象与 `Operation<T>`，
省略类型目标时会按 handler 返回类型筛选兼容的 `CHECKCAST`，不兼容目标不计入 `ordinal` 或命中数，
`operation.call(value)` 会执行原始 `CHECKCAST` 语义；类型判断模式通过 `INSTANCEOF` 与类型目标指定，
省略类型目标时会匹配切片内全部 `INSTANCEOF` 判断，handler 接收被判断对象与 `Operation<Boolean>`，
`operation.call(value)` 会执行原始 `INSTANCEOF` 语义。条件跳转模式通过 `JUMP` 与可选跳转操作码目标指定，handler 接收原始分支结果 `Boolean` 与 `Operation<Boolean>`，
`operation.call(original)` 会返回原始分支结果；handler 返回 `Boolean` 决定是否跳到原标签，`GOTO` 与 `JSR` 不支持包裹。switch 模式通过 `SWITCH` 指定，handler 接收原始 `Int` selector 与 `Operation<Int>`，
`operation.call(selector)` 会返回原始 selector；handler 返回 `Int` 决定原 `tableswitch` 或 `lookupswitch` 的分派，且不支持 `At.target`。常量模式通过 `CONSTANT` 与常量文本目标指定，handler 接收原始常量值与 `Operation<T>`，
`operation.call()` 会返回原始常量；省略常量目标时会按 handler 常量参数与返回类型筛选兼容常量，不兼容常量不计入 `ordinal` 或命中数。抛异常模式通过 `THROW` 与可选异常类型目标指定，handler 接收即将抛出的 `Throwable` 与 `Operation<Throwable>`，
`operation.call(throwable)` 会返回原异常对象；handler 可返回 `Throwable` 或具体异常子类，指定类型目标时只匹配直接构造后抛出的同类型异常。handler 可用 `operation.call(...)` 调用、跳过或多次执行原操作，后续可接收目标方法
参数前缀；handler 参数接收引用或数组栈值、目标方法参数时，可声明为原值类型的父类、接口、`Any` 或 `Object`；基础类型返回值需精确匹配，引用或数组返回值可为原返回类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型；构造器调用的 `operation.call(...)` 只传构造器参数，并返回原构造器 owner 类型兼容对象。`INVOKE`、`FIELD` 与
`FIELD_ASSIGN`、`ARRAY_LENGTH`、`NEW`、`CAST`、`INSTANCEOF`、`LOAD`、`STORE`、`JUMP`、`SWITCH`、`CONSTANT`、`THROW` 操作包裹可用 `Slice` 限制匹配范围；`from` 边界之后、`to` 边界之前的操作才会参与匹配，边界本身不会被包裹，
`ordinal` 会在切片内重新计数。关键操作包裹可设置 `require` / `allow` / `expect`，按实际替换为 handler 调用的操作点数量校验命中契约；设置 `ordinal` 时最多命中对应序号的 1 个操作点。
省略 `method` 时，handler 名称必须与目标方法名一致，框架会按操作点和 `Operation` handler 签名匹配唯一同名目标方法；多个兼容重载需要显式指定完整方法签名。

`@WrapMethod` 用于包裹整个目标方法，而不是某一个调用点或字段访问点。handler 先按目标方法声明顺序接收原方法参数；
对象/数组参数可用其父类、接口、`Any` 或 `Object` 接收，基础类型仍需精确匹配。下一参数必须是 `Operation<R>`，
返回类型必须兼容目标方法返回类型；目标方法为 `void` 时 handler 返回 `Unit` / `void`。
静态目标方法的 `operation.call(...)` 只传目标方法参数；实例目标方法的 `Operation` 已绑定当前 `this`，
handler 不接收 receiver，`operation.call(...)` 同样只传目标方法参数。`method` 为空时会先按 handler 名称与精确描述符推断目标方法，必要时再按参数/返回兼容规则匹配唯一同名目标；多个兼容重载需要显式指定 `method`。该注解会把原方法体迁移到 `private synthetic` 方法，
再用原方法名与原描述符生成 wrapper；wrapper 会保留原目标方法的 `static`、`final`、`synchronized`、`strictfp` 与 `varargs` 等 JVM 方法契约，因此不支持构造器、类初始化器、abstract 方法或 native 方法。
关键整方法包裹可设置 `require` / `allow` / `expect`，实际命中数按目标方法计数。

`@WrapWithCondition` 用于保留原普通调用、`invokedynamic` 调用、字段读取、字段写入、数组元素读取、
数组元素写入、数组长度读取、对象构造结果、局部变量读取或写入、类型转换、类型判断、常量加载、条件跳转、switch selector 或抛异常点，
但按条件跳过副作用，或在调用完成后按条件保留调用返回值、字段读取结果、数组读取结果、数组长度结果、构造表达式结果、局部状态读取/写入、类型转换结果、类型判断结果、分支跳转、switch 分派或原异常抛出的场景。
handler 返回 `true` 时继续执行原操作、保留表达式结果、沿用原跳转或继续原抛出；返回 `false` 时，调用前、写入、跳转或抛出类控制点会跳过原操作，
调用返回值、字段读取、数组读取、数组长度、构造结果、局部变量读取、类型转换、类型判断、常量与 switch selector 等表达式控制点会替换为对应默认值。调用模式下 handler 先接收原调用
receiver（仅实例调用）和调用参数，字段写入模式下 handler 先接收字段 owner（仅实例字段）和待写入值。
调用返回值模式通过 `INVOKE_ASSIGN` 指定，handler 先接收非 `void` 调用完成后的返回值，返回 `true` 时保留该返回值，返回 `false` 时用返回类型默认值替换本次返回表达式；该模式不会跳过原调用，适合必须保留调用副作用的场景。
字段读取模式通过 `FIELD` 与可选字段目标指定，handler 先接收 `GETFIELD` / `GETSTATIC` 读取出的字段值且不接收 receiver，
返回 `false` 时用字段类型默认值替换本次读取结果。数组读取模式通过 `FIELD + args = ["array=get"]` 指定，
handler 只接收已经读取出的元素值，不接收数组引用或索引，返回 `false` 时用元素类型默认值替换本次读取结果；
字段来源数组长度模式通过 `FIELD + args = ["array=length"]` 指定，handler 只接收 `Int` 长度值；
非字段来源的裸 `ARRAYLENGTH` 使用 `ARRAY_LENGTH`，不使用 `At.target` 或 `At.args`，handler 同样只接收 `Int` 长度值，
返回 `false` 时用 `0` 替换本次数组长度结果。数组写入模式通过 `FIELD_ASSIGN + args = ["array=set"]` 指定，
并让 handler 接收数组引用、`Int` 索引与待写入元素值，
局部变量读取模式通过 `LOAD` 与 `args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 过滤候选，handler 先接收 `xLOAD`
读取出的值，返回 `false` 时用该值类型默认值替换本次读取结果且不回写槽位；局部变量写入模式通过 `STORE` 与同样的槽位或名称过滤候选，handler 先接收 `xSTORE`
即将消费的待写入值，返回 `false` 时丢弃该值并跳过原局部变量写入，
对象构造模式通过 `NEW` 与可选类型目标指定，handler 先接收构造完成后的引用，
返回 `true` 时保留该对象，返回 `false` 时把本次构造表达式替换为 `null`。
类型转换模式通过 `CAST` 与可选类型目标指定，handler 先接收 `CHECKCAST` 完成后的引用，
返回 `true` 时保留该引用，返回 `false` 时把本次转换结果替换为 `null`。
类型判断模式通过 `INSTANCEOF` 与可选类型目标指定，handler 先接收原始判断结果 `Boolean`，
返回 `true` 时保留原判断结果，返回 `false` 时把本次判断替换为 `false`。
条件跳转模式通过 `JUMP` 与可选跳转操作码目标指定，handler 先接收原始分支结果 `Boolean`，
返回 `true` 时保留原分支结果，返回 `false` 时跳过原跳转，`GOTO` 与 `JSR` 不支持条件包裹。
switch 模式通过 `SWITCH` 指定，handler 先接收原始 `Int` selector，返回 `true` 时保留原 selector，返回 `false` 时把本次 selector 替换为 `0`；`SWITCH` 不支持 `At.target`。
`THROW` 模式匹配 `ATHROW` 前即将抛出的 `Throwable`，handler 先接收该异常对象，返回 `true` 时恢复原异常并继续原 `ATHROW`，
返回 `false` 时跳过该 `ATHROW` 并继续后续字节码；指定异常类型目标时，只匹配 `ATHROW` 前一条真实指令为同类型 `<init>` 的直接构造异常，不追踪局部变量或方法返回值来源。
`CONSTANT` 模式会保留原常量加载指令并在其后插入 `LOAD` 风格条件包裹；handler 首参接收原常量值，返回 `true` 时保留原值，返回 `false` 时压入同类型默认值替换本次常量表达式。显式 `At.target` 时按常量文本过滤，省略 `At.target` 时按 handler 签名筛选兼容常量。
后续都可接收目标方法参数前缀。省略 `INVOKE` 调用目标时，框架会按 handler 参数和 boolean 返回类型筛选兼容的 `void`
或非 `void` 普通调用、`invokedynamic` 调用；返回 `false` 跳过非 `void` 调用时会留下返回类型对应的默认值。构造器和 handler 不兼容的调用不计入 `ordinal` 或命中数。
省略 `INVOKE_ASSIGN` 调用目标时，框架会按 handler 首参与 `Boolean` 返回类型筛选兼容的非 `void` 调用返回值，`void` 或不兼容候选不计入 `ordinal` 或命中数。
省略 `FIELD` 字段目标时，框架会按 handler 首参与 `Boolean` 返回类型筛选兼容字段读取，
不兼容字段读取不计入 `ordinal` 或命中数。
省略 `FIELD_ASSIGN` 字段目标时，框架会按 handler 字段 owner 参数、待写入值和 boolean 返回类型筛选兼容字段写入，
不兼容字段写入不计入 `ordinal` 或命中数。
省略 `NEW` 类型目标时，框架会按 handler 首参与 `Boolean` 返回类型匹配切片内全部兼容构造点，
不兼容构造点不计入 `ordinal` 或命中数。
省略 `CAST` 类型目标时，框架会按 handler 首参与 `Boolean` 返回类型匹配切片内全部兼容类型转换，
不兼容类型转换不计入 `ordinal` 或命中数。
省略 `INSTANCEOF` 类型目标时，框架会按 handler 首参与 `Boolean` 返回类型匹配切片内全部兼容类型判断，
不兼容类型判断不计入 `ordinal` 或命中数。
构造器 `<init>` 会消费未初始化对象，不能用 `INVOKE` 条件包裹跳过；如需按构造完成后的对象决定是否保留表达式，应使用 `NEW`；如需替换或多次调用构造过程，应改用
`@Redirect` 或 `@WrapOperation`。`INVOKE`、`INVOKE_ASSIGN`、`FIELD`、`FIELD_ASSIGN`、`ARRAY_LENGTH`、`array=get`、`array=length`、`array=set`、
`LOAD`、`STORE`、`NEW`、`CAST`、`INSTANCEOF`、`CONSTANT`、`JUMP`、`SWITCH` 与 `THROW` 条件包裹可用 `Slice` 限制匹配范围；`from` 边界之后、
`to` 边界之前的调用、字段读取、字段写入、数组元素读取、数组元素写入、数组长度读取、裸 `ARRAYLENGTH`、局部变量读取、
局部变量写入、对象构造、类型转换、类型判断、常量加载、条件跳转、switch 或抛异常点才会参与匹配，边界本身不会被包裹，`ordinal` 会在切片内重新计数。
关键条件包裹可设置 `require` / `allow` / `expect`，按实际插入条件判断的操作点数量校验命中契约；
设置 `ordinal` 时最多命中对应序号的 1 个操作点。
省略 `method` 时，handler 名称必须与目标方法名一致，框架会按条件包裹操作点和 handler 签名匹配唯一同名目标方法；多个兼容重载需要显式指定完整方法签名。
`@ModifyExpressionValue` 用于保留原调用、字段读取、字段写入、数组读取、数组写入、字段数组长度、裸 `ARRAYLENGTH`、对象构造、类型转换、类型判断、局部变量读取、局部变量写入、条件跳转、switch、常量加载或抛异常指令但
改写表达式结果的场景，handler 第一个参数接收匹配普通调用或 `invokedynamic` 调用返回值、字段读取值、字段待写入值、数组元素读取值、数组元素待写入值、数组长度 `Int` 值、已初始化对象、转换后的对象、`INSTANCEOF` 判断结果、局部变量读取表达式值、局部变量待写入表达式值、条件跳转分支结果、`tableswitch` / `lookupswitch` 的 `Int` selector、常量表达式值或即将抛出的 `Throwable` 并
返回同类型新值，后续参数可接收目标方法参数前缀；primitive 表达式的返回类型必须与表达式类型一致，引用类型表达式可返回表达式类型的子类型，也可用 `Any` 或 `Object` 作为泛型引用返回类型，框架会在 handler 调用后转换回表达式类型；`THROW` 模式可返回 `Throwable` 或具体异常子类；对象或数组表达式的首参可声明为原值类型的父类、接口、`Any` 或 `Object`，
它不会接收原调用参数、`GETFIELD` receiver、数组引用或
数组索引；`INVOKE` / `INVOKE_ASSIGN` 省略调用目标时，会按 handler 首参与返回类型筛选兼容的非 `void` 调用返回；
`INVOKE` / `INVOKE_ASSIGN` 可在 `At.args` 中声明唯一的 `ldc=<string>` 或 `string=<string>` 直接字符串实参过滤，过滤后再计算 `ordinal` 与命中数；
字段读取省略目标时，会按 handler 首参与返回类型筛选兼容的 `GETFIELD` / `GETSTATIC` 字段读取值；字段写入模式通过 `FIELD_ASSIGN` 指定，handler 接收 `PUTFIELD` / `PUTSTATIC` 消费前的待写入值，返回的新值交给原字段写入继续执行；省略字段目标时，会按 handler 首参与返回类型筛选兼容的字段写入候选；
`NEW` 模式会在对应 `<init>` 完成后改写对象表达式，省略类型目标时按 handler 首参与返回类型筛选兼容 `NEW`；
`CAST` 模式会在 `CHECKCAST` 后改写类型转换结果，省略类型目标时按 handler 首参与返回类型筛选兼容 `CHECKCAST`；`CONSTANT` 模式会在常量加载后改写常量表达式值，省略常量目标时按 handler 首参与返回类型筛选兼容常量；`LOAD` 模式不使用 `At.target`，可用 `at.args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤，handler 接收 `xLOAD` 读取出的栈顶表达式值，返回值只替换这一次读取结果，不写回原槽位；`STORE` 模式同样不使用 `At.target`，可用槽位或名称过滤，handler 接收 `xSTORE` 消费前的待写入栈顶值，返回值交给原 `xSTORE` 继续写入槽位；名称过滤依赖目标 class 保留调试变量表，缺失时不会命中，应改用槽位或 `ordinal`；不兼容的调用返回、字段读取、字段写入、数组写入、`NEW`、`CHECKCAST`、`LOAD`、`STORE` 或常量候选不计入 `ordinal` 或命中数。数组读取模式通过 `args = ["array=get"]`
指定，数组写入值模式通过 `FIELD_ASSIGN + args = ["array=set"]` 指定，handler 接收 `xASTORE` 消费前的待写入元素值，不接收数组引用或索引，返回的新值交给原数组写入继续执行；字段数组长度模式通过 `FIELD + args = ["array=length"]` 指定并接收 `Int` 长度；非字段来源的数组长度使用 `At(value = InjectionPoint.ARRAY_LENGTH)`，直接匹配任意裸 `ARRAYLENGTH` 指令，不使用 `At.target`，handler 同样接收 `Int` 长度。`INSTANCEOF` 模式接收 `Boolean` 判断结果，`JUMP` 模式接收条件跳转原始分支结果并返回新的 `Boolean` 分支结果，`GOTO` 与 `JSR` 不支持表达式改写，`SWITCH` 模式不支持 `At.target`，接收并返回 `Int` selector，可同时改写 `tableswitch` 与 `lookupswitch` 分派，`THROW` 模式接收即将抛出的 `Throwable`，且后续参数仍可接收目标方法参数前缀；`THROW` 指定类型目标时，只匹配 `ATHROW` 前一条真实指令为同类型 `<init>` 的直接构造异常，不追踪局部变量或方法返回值来源。
`invokedynamic` 调用目标按 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配；字符串拼接可匹配
`java/lang/invoke/StringConcatFactory.makeConcatWithConstants(...)`。
省略 `method` 时，handler 名称必须与目标方法名一致，框架会按表达式定位、表达式值类型、返回类型和追加目标参数匹配唯一同名目标方法；多个兼容重载需要显式指定完整方法签名。
`INVOKE` / `INVOKE_ASSIGN` 调用返回、字段读取、字段写入值、数组元素读取、数组元素写入值、字段数组长度、裸 `ARRAYLENGTH`、`NEW`、`CAST`、`INSTANCEOF`、`LOAD`、`STORE`、`JUMP`、`SWITCH`、`CONSTANT` 与 `THROW` 表达式值修改可用
`Slice` 限制匹配范围；`from` 边界之后、`to` 边界之前的调用、字段读取、字段写入、数组读取、数组写入、数组长度、对象构造、类型转换、类型判断、局部变量读取、局部变量写入、条件跳转、switch 或抛异常候选点才会参与匹配，
边界本身不会被改写，`THROW` 只会改写边界内的 `ATHROW` 候选，`ordinal` 会在切片内重新计数。
关键表达式值补丁可设置 `require` / `allow` / `expect`，命中数按实际改写的表达式值数量计数。

`@ModifyVariable` 支持 `HEAD` 入口参数改写、`LOAD` 局部变量读取前改写和 `STORE` 局部变量写入后改写。`HEAD` 适合在方法体执行前重写参数值；`LOAD` 会在匹配的 `xLOAD` 指令前读取当前局部变量，调用 handler，并写回同一槽位；`STORE` 会在匹配的 `xSTORE` 指令后读取刚写入的局部变量，调用 handler，并写回同一槽位。`LOAD` / `STORE` 模式可用 `Slice` 限制读取点或写入点匹配范围；`from` 边界之后、`to` 边界之前的读取或写入才会参与匹配，边界本身不会被修改，`ordinal` 会在切片内重新计数。`@ModifyVariable` handler 第一个参数接收原变量值并返回同类型的新值；显式指定 `index` 时，对象或数组变量可声明为原值类型的父类、接口、`Any` 或 `Object` 接收，框架会尽量保留真实槽位类型再写回，避免局部变量栈图退化为 `Object`。返回值对引用类型可为原变量类型的可赋值子类型，也可用 `Any` 或 `Object` 作为泛型引用返回类型，框架会在 handler 调用后转换回原变量类型，基础类型仍需精确匹配。后续参数可继续接收目标方法参数前缀；对象或数组目标方法参数同样可声明为原值类型的父类、接口、`Any` 或 `Object`。`@ModifyVariable.index` 使用 JVM 局部变量槽位索引，实例方法槽位 0 是 `this`，第一个参数从槽位 1 开始；静态方法第一个参数从槽位 0 开始。`argsOnly = true` 会把候选限制为目标方法参数槽位，适合只想改参数但方法体内部有同类型临时变量的场景；显式 `index` 指向非参数槽位时不会命中，并会按 `require` / 默认命中数契约失败。`@ModifyVariable.name` 可按 LocalVariableTable 中的变量名继续过滤候选，能与 `index`、`argsOnly`、类型和 `ordinal` 组合使用；目标 class 缺少调试变量表时，名称筛选不会命中，应改用槽位、`argsOnly` 或序号。未指定 `index` 时，会按 handler 第一个参数类型筛选入口参数、读取点或写入点；`HEAD` 模式同类型入口参数唯一时可自动推断，存在多个同类型入口参数或在 `LOAD` / `STORE` 模式选择同类型读写点时，用 `ordinal` 选择第 N 个同类型匹配项，因此应使用实际变量类型参与自动匹配。省略 `method` 时，handler 名称必须与目标方法名一致，框架会按变量类型、返回类型、`index` / `name` / `argsOnly` / `ordinal`、`slice` 限定后的实际读写候选和追加目标参数匹配唯一同名目标方法；`LOAD` / `STORE` 会用真实 `xLOAD` / `xSTORE` 候选参与重载推断，`name` 可用于区分保留 LocalVariableTable 的重载方法，多个兼容重载仍需要显式指定完整方法签名。关键变量补丁可设置 `require` / `allow` / `expect`，`HEAD` 按入口改写计 1 次，`LOAD` / `STORE` 按实际改写的读写点数量计数。`HEAD` 当前不使用 `slice`。

`@ModifyVariable.name` 中的名称会先去除首尾空白，空白名称会在转换阶段失败，不会退化为无变量名过滤。

普通 `@AsmInject` 也可以使用 `InjectionPoint.LOAD` 或 `InjectionPoint.STORE` 在局部变量读取前或写入后插入
无参 handler，适合记录日志、打点或触发旁路逻辑。普通注入不会自动把局部变量值传给 handler，也不会写回变量；
只读观察同作用域局部变量时可显式使用 `@Local`；
可以用 `Slice` 把候选读写指令限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界内，也可以用
`at.args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 只匹配指定 JVM 局部变量槽位或 LocalVariableTable 变量名。需要直接替换本次读取表达式值时可使用 `@Redirect(LOAD)` 或 `@ModifyExpressionValue(LOAD)`；需要改写本次写入前栈值并让原 `xSTORE` 继续写入时可使用 `@Redirect(STORE)` 或 `@ModifyExpressionValue(STORE)`；需要保留可调用原读取值的操作句柄时可使用 `@WrapOperation(LOAD)`；需要保留可调用待写入值的操作句柄并让原 `xSTORE` 继续写入 handler 返回值时可使用 `@WrapOperation(STORE)`；需要基于变量值计算新值并写回槽位时，
应使用 `@ModifyVariable`。

普通 `@AsmInject` 也可以使用 `InjectionPoint.ARRAY_LENGTH` 观察裸 `ARRAYLENGTH` 指令。该模式适合记录数组长度位置附近的目标方法参数或显式 `@Local` 捕获的局部状态，不接收数组引用或长度值，不改写长度结果，且不使用 `At.target` / `At.args`；字段来源数组长度仍使用 `FIELD + args = ["array=length"]`，需要读取或改写长度时使用 `@Redirect`、`@ModifyExpressionValue`、`@WrapOperation` 或 `@WrapWithCondition`。

### 场景 3: 修改返回值

```kotlin
@AsmMixin("com/example/Cache")
object CacheMixin {
    @ModifyReturnValue(method = "get(Ljava/lang/String;)Ljava/lang/Object;", ordinal = 0)
    fun wrapResult(original: Any?): Any? = original ?: createDefault()

    @ModifyReturnValue(method = "lookup(Ljava/lang/String;)Ljava/lang/String;", ordinal = 0)
    fun wrapStringResult(original: Any): String = original.toString().ifBlank { "default" }
}
```

`@ModifyReturnValue` 默认会修改目标方法的全部非 void 返回点；`Slice` 可把候选返回点限制在 `from` 边界之后、`to` 边界之前，边界本身不会参与匹配；`ordinal` 可限定只修改第 N 个返回点，并会在切片内重新计数。`at` 参数当前仅预留，不能把修改位置改到其他表达式。
handler 返回类型对 primitive 必须与目标方法返回类型一致；对象或数组返回值可为目标类型的子类型，也可用 `Any` 或 `Object` 作为泛型引用返回类型，框架会在 handler 调用后转换回目标返回类型。handler 可以不声明参数并直接返回新值；对象或数组返回值可用原值类型的父类、接口、`Any` 或 `Object` 接收原返回值，后续也可接收目标方法参数前缀。省略 `method` 时会按 handler 名称、签名兼容性、`slice` 限定后的真实返回点和 `ordinal` 推断唯一同名目标方法；多个兼容重载或都拥有对应返回点时需要显式写出目标签名。
关键返回值补丁可设置 `require` / `allow` / `expect`，命中数按实际改写的非 void 返回点数量计数。

### 场景 4: 修改常量

```kotlin
@AsmMixin("com/example/Rules")
object RulesMixin {
    @ModifyConstant(method = "maxPlayers()I", constant = "20", ordinal = 0)
    @JvmStatic
    fun expandLimit(original: Int): Int = original * 2

    @ModifyConstant(constant = "prefix-")
    @JvmStatic
    fun message(original: String): String = "modern-$original"

    @ModifyConstant(method = "message(Ljava/lang/String;)Ljava/lang/String;", constant = "prefix-")
    @JvmStatic
    fun rewritePrefix(original: String, name: String): String = "$original$name"

    @ModifyConstant(method = "isEnabled()Z", constant = "true")
    @JvmStatic
    fun disableDefault(original: Boolean): Boolean = false

    @ModifyConstant(method = "ruleType()Ljava/lang/Class;", constant = "com.example.LegacyRule")
    @JvmStatic
    fun rewriteRuleType(original: Class<*>): Class<*> = com.example.ModernRule::class.java

    @ModifyConstant(method = "signature()Ljava/lang/invoke/MethodType;", constant = "(Ljava/lang/String;)Ljava/lang/String;")
    @JvmStatic
    fun rewriteSignature(original: java.lang.invoke.MethodType): java.lang.invoke.MethodType =
        java.lang.invoke.MethodType.methodType(StringBuilder::class.java, String::class.java)

    @ModifyConstant(
        method = "parser()Ljava/lang/invoke/MethodHandle;",
        constant = "java/lang/String.valueOf(I)Ljava/lang/String;",
    )
    @JvmStatic
    fun rewriteParser(original: java.lang.invoke.MethodHandle): java.lang.invoke.MethodHandle =
        java.lang.invoke.MethodHandles.publicLookup().findStatic(
            Integer::class.java,
            "toHexString",
            java.lang.invoke.MethodType.methodType(String::class.java, Int::class.javaPrimitiveType),
        )

    @ModifyConstant(method = "dynamicLabel()Ljava/lang/String;", constant = "label:Ljava/lang/String;")
    @JvmStatic
    fun rewriteDynamicLabel(original: String): String = "modern:$original"

    @ModifyConstant(
        method = "messageInTrace(Ljava/lang/String;)Ljava/lang/String;",
        constant = "prefix-",
        require = 1,
        allow = 1,
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    @JvmStatic
    fun rewritePrefixInTrace(original: String): String = "trace-$original"
}
```

`@ModifyConstant` 会把匹配到的常量值作为 handler 的第一个参数，并用 handler 返回值替换原常量。handler 后续参数可按顺序接收目标方法参数前缀，例如上面的 `name`。`ordinal` 可限定只修改第 N 个匹配常量，默认 `-1` 会修改全部匹配项。它支持 `LDC` 字符串、数字、类字面量、方法类型字面量、方法句柄字面量、动态常量，以及 JVM 短常量指令，包括 `ACONST_NULL`、`ICONST_*`、`LCONST_*`、`FCONST_*`、`DCONST_*`、`BIPUSH` 与 `SIPUSH`。Java `.class` 或 Kotlin `SomeType::class.java` 生成的类字面量由 `Class<*>` / `java.lang.Class` handler 接收，`constant` 可写 `com.example.Type` 或 `com/example/Type`；方法类型字面量由 `java.lang.invoke.MethodType` handler 接收，`constant` 使用 JVM 方法描述符；方法句柄字面量由 `java.lang.invoke.MethodHandle` handler 接收，`constant` 使用 `owner.name(desc)`，例如 `java/lang/String.valueOf(I)Ljava/lang/String;`；动态常量按 `ConstantDynamic` 描述符推导 handler 类型，`constant` 可写常量名或 `name:descriptor`，例如 `label:Ljava/lang/String;`。显式写 `constant = "true"` 或 `"false"` 时，`ICONST_1` / `ICONST_0` 会按 boolean 常量交给 `Boolean` handler；数字 `"1"` / `"0"` 仍按 int 常量匹配。文本匹配后还会按 handler 返回类型筛选候选，因此 `constant = "1"` 配合 `Int` handler 不会把同文本的 `long 1` 计入 `ordinal` 或命中数。匹配 `ACONST_NULL` 时，handler 第一个参数可以直接声明为 `String?`、`Any?` 这类引用类型接收原始 `null`，框架会按该首参类型确定替换后的引用栈类型。引用类型的原始常量参数与后续目标方法参数可声明为原值类型的父类、接口、`Any` 或 `Object`，基础类型仍需精确匹配。基础类型返回值仍需精确匹配；引用或数组常量可返回原常量类型的可赋值子类型，也可用 `Any` 或 `Object` 作为泛型引用返回类型。省略 `method` 时，handler 名称必须与目标方法名一致，框架会按常量过滤、常量类型、返回类型和追加目标参数匹配唯一同名目标方法；多个兼容重载需要显式指定完整方法签名。当目标方法中有多个相同常量时，可用 `Slice` 限制常量匹配范围；`@ModifyConstant` 与通用注解共享 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 作为 `from` / `to` 边界，字段边界按字段签名匹配且必须包含字段名（owner 与 descriptor 可省略），常量边界按常量文本匹配。默认 `At()` 表示未声明边界；显式声明这些边界时 `At.target` 必须非空，空目标会在转换阶段作为配置错误报出。边界指令本身不会被修改，`from` 之后、`to` 之前的常量才会参与匹配，`ordinal` 会在切片内重新计数。关键常量补丁可同时设置 `require` / `allow` 约束实际替换数量，目标字节码漂移时会在转换阶段失败；`expect` 适合调试期记录期望命中数，不一致时只输出警告。

### 场景 5: 完全替换方法

```kotlin
@AsmMixin("com/example/LegacyClass")
object ModernizeMixin {
    @Overwrite
    @JvmStatic
    fun oldMethod() = println("Modern implementation")

    @Overwrite(method = "displayName()Ljava/lang/String;")
    @JvmStatic
    fun displayName(): String = normalizeName()

    @Copy("normalizeName()Ljava/lang/String;")
    @Unique
    @JvmStatic
    fun normalizeName(): String = "modern"
}
```

`@Overwrite` 会把 handler 方法体复制到目标方法中，目标方法不存在或签名无法适配时会在转换阶段失败。
省略 `method` 时，框架会按 handler 方法名与 JVM 描述符匹配目标方法；若需要覆盖不同签名或不同名称的方法，应显式指定完整方法签名。
如果需要先为整类建立默认实现，再保留少量关键方法，可以把 `@ReplaceAllMethods` 放在同一个 Mixin 类上，
再用 `@Overwrite` 覆盖指定方法：

```kotlin
@ReplaceAllMethods
@AsmMixin("com/example/LegacyClass")
object SafeDefaultMixin {
    @Overwrite(method = "healthCheck()Ljava/lang/String;")
    @JvmStatic
    fun healthCheck(): String = "ok"
}
```

`@ReplaceAllMethods` 只处理普通方法，不会改写构造器 `<init>` 或类初始化器 `<clinit>`；静态字段初始化和构造器访问级别会保持原样。

`@Copy` 可把 Mixin 中的辅助方法复制到目标类中，供 `@Overwrite` 或其他被复制方法调用。默认情况下，
普通复制方法会以 `public` 方法写入目标类，并保留源 ASM 方法的 `static`、`synchronized`、`strictfp` 与
`varargs` JVM 调用契约。目标类已存在同名同描述符方法时 `@Copy` 会跳过，避免覆盖目标类逻辑；
如果该辅助方法只服务于当前 Mixin，
可以同时标记 `@Unique`。当发生同签名冲突时，框架会把该辅助方法复制为私有 synthetic 唯一方法，
也就是 `private synthetic` 方法，并改写同一个 Mixin 内 `@Overwrite` / `@Copy` / inline `@AsmInject`
方法体中对该辅助方法的调用。
`@Unique @Copy` 仍会保留 `static`、`synchronized` 与 `varargs` 等 JVM 调用契约。当前 `@Unique` 支持的是
`@Copy` 方法冲突重命名，不会处理字段唯一化。

### 场景 6: 访问私有字段

只在 handler 中观察字段时，当前开发版可直接用 `@FieldValue`，减少 Shadow 占位字段和 inline 配置：

```kotlin
@AsmMixin("com/example/PrivateClass")
object AccessLogMixin {
    @JvmStatic
    @AsmInject(method = "method()V")
    fun inject(@FieldValue("privateField") value: String?) {
        println("Field value: $value")
    }
}
```

Java 对应 `public static void inject(@FieldValue("privateField") String value)`。
目标 Kotlin 属性需要真实 backing field，按 JVM 字段名绑定；目标字段无需 `@JvmField`，绑定也不会调用 getter。
`@JvmStatic` 仅用于选择上例 object 的静态 handler；使用普通实例 handler 时可以省略。
完整约束见 [FieldValue API](API.md#fieldvalue)。

下面的旧写法继续支持，适合需要直接读写字段、调用 Shadow 方法或向目标暴露 Accessor 的场景：

```kotlin
@AsmMixin("com/example/PrivateClass")
class AccessMixin {
    @JvmField
    @Shadow
    var privateField: String? = null

    @JvmField
    @Shadow("actualSecret")
    var secretAlias: String? = null
    
    @Accessor("privateField")
    fun getPrivateField(): String = throw UnsupportedOperationException()
    
    @AsmInject(method = "method()V", target = InjectionPoint.HEAD, inline = true)
    fun inject() {
        println("Field value: $privateField")
    }
}
```

本例用 `@JvmField` 产生直接字段指令，并把 handler 内联到目标方法中，字段访问才能映射到目标实例。普通非内联 handler 仍在 Mixin 上执行，读取的是占位状态；`@Accessor` 生成的 getter 也应从转换后的目标实例调用。

迁移仅观察字段的 handler 时，把直接字段读取替换为 `@FieldValue("privateField")` 参数，并移除该 handler 的
`inline = true`；只有不存在其他使用者时才删除 Shadow 占位字段。已经供外部调用的 Accessor 继续保留。
两种写法的观察结果由 `FieldValueBindingTest.preservesTheObservationWhenMigratingFromShadowAndInline` 对照验证。
`@FieldValue` 不写回字段、不搜索继承字段；需要这些能力时保留旧写法。一次转换中只要其他 Mixin
删除了绑定字段，转换就会提前失败，不会把问题留到运行时的 `NoSuchFieldError`。
迁移为非 inline 后，目标运行时必须能加载 handler 类及其依赖；原来完全离线内联的部署需要一并提供它们。

`@Shadow()` 默认按声明名匹配目标字段或方法；如果 ASM 侧需要使用别名，可直接写目标名，例如
`@JvmField @Shadow("actualSecret") var secretAlias: String? = null`。兼容 Mixin 风格的 `shadow_` 前缀：
`@Shadow("shadow_privateField")` 会匹配目标成员 `privateField`。
Shadow 字段/方法会沿可从来源读取 classfile 的父类查找可继承成员；字段还会查找可从来源读取 classfile 的接口中的 `public static` 字段，
方法还会查找可从来源读取 classfile 的接口中的默认方法。无论用于 Shadow 字段还是 Accessor setter，`@Mutable`
都只会改写目标类自身字段的 `final` 标志。`@Final` 与 `@Shadow` 同用时也会按 Shadow 解析后的真实目标字段名添加
`final`，因此 ASM 侧字段可使用别名而不影响目标字段修饰符变更。

`@Accessor` 可按方法形态生成 getter 或 setter。getter 必须无参数并返回字段类型，
setter 必须接收一个字段类型参数并返回 `void`。
省略 `value` 时会按 `getXxx`、`setXxx` 或 `isXxx` 推断字段名；若后缀前两个字符均为大写，
会保留原后缀，例如 `getURL` 会推断为 `URL`，而不是 `uRL`。
访问静态字段时，访问器方法也必须是静态方法；Kotlin `object` 中通常需要添加 `@JvmStatic`。
目标类自身没有字段时，访问器会沿可从来源读取 classfile 的父类查找可继承字段，再查找可从来源读取 classfile 的接口中的 `public static` 字段；
继承字段和接口字段的访问指令会使用字段实际 owner。接口字段按 JVM 规则作为静态字段读取，
当前只支持 getter；setter 会在转换阶段失败。写入 final 字段的 setter 必须标记 `@Mutable`，
否则会在转换阶段失败。

### 场景 7: 调用私有方法或构造器

```kotlin
@AsmMixin("com/example/PrivateClass")
class InvokerMixin {
    @Invoker("privateMethod")
    fun invokePrivateMethod(param: String): String = throw UnsupportedOperationException()
}

@AsmMixin("com/example/PrivateClass")
object ConstructorMixin {
    @Invoker("<init>")
    @JvmStatic
    fun create(param: String): Any = throw UnsupportedOperationException()
}
```

注册上述两个 Mixin 后，桥接方法生成在转换后的目标类中。不要直接调用 Mixin 的占位方法；下面的 `targetClass` 必须是由转换后字节定义的 `com.example.PrivateClass`：

```kotlin
fun callGeneratedBridge(targetClass: Class<*>): String {
    val instance = targetClass.getMethod("create", String::class.java).invoke(null, "initial")
    return targetClass.getMethod("invokePrivateMethod", String::class.java)
        .invoke(instance, "test") as String
}
```

普通 `@Invoker` 会先查找目标类自身方法，找不到时沿可从来源读取 classfile 的父类查找非 `private` 继承方法，
再查找可从来源读取 classfile 的接口中的默认方法；参数和返回值必须与目标方法一致，静态性也必须一致。
省略 `value` 时会按 `callXxx` 或 `invokeXxx` 推断目标方法名；若后缀前两个字符均为大写，
会保留原后缀，例如 `callURL` 会推断为 `URL`。
如果目标是接口私有方法，框架会使用 `INVOKESPECIAL` 生成桥接调用；接口默认方法使用 `INVOKEINTERFACE`。
接口 `private` 或 `static` 方法不会作为继承默认方法匹配。
`@Invoker("<init>")` 会生成静态工厂方法，参数用于匹配目标构造器，返回类型使用目标类或
`Any` / `java.lang.Object`，也可以使用目标类声明父类型继承链中可从来源读取 classfile 的父类或接口。

### 场景 8: 重定向方法调用与字段访问

```kotlin
@AsmMixin("com/example/NetworkClient")
object RedirectMixin {
    @Redirect(
        method = "connect(Ljava/lang/String;)V",
        target = "java/net/Socket.connect(Ljava/net/SocketAddress;I)V",
        ordinal = 0,
        require = 1,
        allow = 1,
    )
    fun redirectConnect(socket: Socket, address: SocketAddress, timeout: Int, profile: String) {
        println("Custom connection logic")
    }

    @Redirect(
        method = "normalize(Ljava/lang/String;)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/String.trim()Ljava/lang/String;",
        ),
        slice = Slice(
            from = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.begin()V"),
            to = At(value = InjectionPoint.INVOKE, target = "com/example/Trace.end()V"),
        ),
    )
    fun redirectTrimInTrace(value: String): String = value.lowercase()

    @Redirect(
        method = "openBuilder(Ljava/lang/String;)Ljava/lang/StringBuilder;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/StringBuilder.<init>(Ljava/lang/String;)V",
        ),
    )
    fun redirectBuilder(value: String, profile: String): StringBuilder =
        StringBuilder("$profile:$value")

    @Redirect(
        method = "openBuilderByType(Ljava/lang/String;)Ljava/lang/StringBuilder;",
        at = At(value = InjectionPoint.NEW, target = "java/lang/StringBuilder"),
    )
    fun redirectBuilderByNew(value: String, profile: String): StringBuilder =
        StringBuilder("new:$profile:$value")

    @Redirect(
        method = "format(Ljava/lang/String;I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.INVOKE,
            target = "java/lang/invoke/StringConcatFactory.makeConcatWithConstants(Ljava/lang/String;I)Ljava/lang/String;",
        ),
    )
    fun redirectDynamicConcat(prefix: String, count: Int, profile: String): String =
        "$profile:${prefix.uppercase()}-${count + 1}"

    @Redirect(
        method = "getEndpoint(Ljava/lang/String;)Ljava/lang/String;",
        at = At(value = InjectionPoint.FIELD, target = "endpoint"),
    )
    fun redirectEndpoint(client: Any, profile: String): String = "local-$profile"

    @Redirect(
        method = "setEndpoint(Ljava/lang/String;Ljava/lang/String;)V",
        at = At(value = InjectionPoint.FIELD_ASSIGN, target = "endpoint"),
    )
    fun redirectEndpointWrite(client: Any, value: String, endpoint: String, profile: String) {
        println("blocked endpoint update: $value")
    }

    @Redirect(
        method = "getRoute(I)Ljava/lang/String;",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/NetworkClient.routes:[Ljava/lang/String;",
            args = ["array=get"],
        ),
    )
    fun redirectRouteRead(routes: Array<String>, index: Int): String = routes[index]

    @Redirect(
        method = "routeCount(Ljava/lang/String;)I",
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/NetworkClient.routes:[Ljava/lang/String;",
            args = ["array=length"],
        ),
    )
    fun redirectRouteCount(routes: Array<String>, profile: String): Int =
        routes.size + profile.length

    @Redirect(
        method = "setRoute(ILjava/lang/String;)V",
        at = At(
            value = InjectionPoint.FIELD_ASSIGN,
            target = "com/example/NetworkClient.routes:[Ljava/lang/String;",
            args = ["array=set"],
        ),
    )
    fun redirectRouteWrite(routes: Array<String>, index: Int, value: String) {
        routes[index] = value.trim()
    }

    @Redirect(
        method = "readCachedRoute(Ljava/lang/String;)Ljava/lang/String;",
        at = At(value = InjectionPoint.LOAD, args = ["index=2"]),
        ordinal = 0,
    )
    fun redirectRouteLoad(original: String, profile: String): String =
        "$profile:$original"

    @Redirect(
        method = "storeRoute(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
        at = At(value = InjectionPoint.STORE, args = ["index=3"]),
        ordinal = 0,
    )
    fun redirectRouteStore(original: String, profile: String, route: String): String =
        "$profile:$route:$original"

    @Redirect(
        method = "asName(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
        at = At(value = InjectionPoint.CAST, target = "java/lang/String"),
    )
    fun redirectCast(value: Any, raw: Any, fallback: String): String =
        (value as? CharSequence)?.toString() ?: fallback

    @Redirect(
        method = "isLocal(Ljava/lang/Object;Z)Z",
        at = At(value = InjectionPoint.INSTANCEOF, target = "java/lang/String"),
    )
    fun redirectTypeCheck(value: Any, raw: Any, force: Boolean): Boolean =
        value is CharSequence || force

    @Redirect(
        method = "chooseRoute(IZ)Ljava/lang/String;",
        at = At(value = InjectionPoint.JUMP, target = "IFLE"),
    )
    fun redirectBranch(original: Boolean, value: Int, forceFallback: Boolean): Boolean =
        forceFallback || (original && value != 0)

    @Redirect(
        method = "selectRoute(IZ)Ljava/lang/String;",
        at = At(value = InjectionPoint.SWITCH),
    )
    fun redirectSwitch(selector: Int, value: Int, forceFallback: Boolean): Int =
        if (forceFallback) 2 else selector

    @Redirect(
        method = "routeLabel()Ljava/lang/String;",
        at = At(value = InjectionPoint.CONSTANT, target = "vanilla"),
    )
    fun redirectConstant(original: String): String = "patched-$original"

    @Redirect(
        method = "failRoute(Ljava/lang/String;)V",
        at = At(value = InjectionPoint.THROW, target = "java.lang.IllegalStateException"),
    )
    fun redirectThrow(throwable: Throwable, route: String): Throwable =
        IllegalArgumentException("$route:${throwable.message}", throwable)
}
```

方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、简单数组元素访问、字段来源或裸 `ARRAYLENGTH` 数组长度、局部变量读取、局部变量待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向都可用 `ordinal` 只替换第 N 个匹配点，默认 `-1` 会替换全部匹配点。handler 都可以是静态方法、`@JvmStatic` 方法，或 Kotlin `object` 中的实例方法。handler 先接收原调用、动态调用、构造器、字段访问、数组元素访问、数组长度、局部变量读取值、局部变量待写入值、类型转换、类型判断、原条件跳转分支结果、原 switch selector、原常量值或即将抛出的异常对象需要的栈参数，后续可按顺序接收目标方法参数前缀。`invokedynamic` 目标按 bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配；handler 不接收 receiver。省略 `INVOKE` 调用目标时，会按 handler 栈参数、返回类型和可选目标方法参数前缀筛选兼容的普通方法调用、构造器调用或 `invokedynamic` 调用，不兼容候选不参与 `ordinal` 计数。`INVOKE` 路径可在 `At.args` 中声明唯一的 `ldc=<string>` 或 `string=<string>` 直接字符串实参过滤，过滤后再计算 `ordinal` 与命中数。基础类型返回值需精确匹配，引用或数组返回值可为原返回类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型。构造器重定向可使用 `INVOKE + <init>` 精确匹配构造器，也可使用 `NEW` 与类型目标直接匹配构造表达式；handler 接收构造器参数，不接收未初始化 receiver，并返回构造器 owner 类型兼容对象，对象或数组返回值可为原 owner 类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型。handler 参数接收引用或数组栈值时，可声明为原值类型的父类、接口、`Any` 或 `Object`；基础类型仍需精确匹配。字段写入的原写入值已经作为字段访问参数传入；如果还追加目标方法参数前缀，目标方法的第一个参数会再次出现，例如上面的 `endpoint`。数组元素读取使用 `args = ["array=get"]`，handler 先接收数组引用与 `Int` 索引并返回元素值；数组元素写入使用 `args = ["array=set"]`，handler 先接收数组引用、`Int` 索引与原元素值，并返回 `Unit`；字段来源数组长度读取使用 `args = ["array=length"]`，handler 接收数组引用并返回 `Int`；裸 `ARRAYLENGTH` 使用 `at.value = InjectionPoint.ARRAY_LENGTH`，不使用 `At.target` 或 `At.args`，handler 按 `Any` / `Object` 接收数组引用并返回 `Int`；局部变量读取使用 `at.value = InjectionPoint.LOAD`，不使用 `At.target`，可用 `args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤，handler 接收 `xLOAD` 读取出的栈顶表达式值并返回替换值，只影响这一次读取结果，不写回槽位；局部变量写入使用 `at.value = InjectionPoint.STORE`，不使用 `At.target`，可用同样的槽位或名称过滤，handler 接收 `xSTORE` 消费前的待写入栈顶值并返回替换值，返回值交给原 `xSTORE` 继续写入槽位；名称过滤依赖目标 class 保留调试变量表，缺失时不会命中。类型转换使用 `at.value = InjectionPoint.CAST`，handler 接收原待转换对象并返回目标类型兼容对象，省略 `at.target` 时按 handler 返回类型筛选兼容的 `CHECKCAST`；类型判断使用 `at.value = InjectionPoint.INSTANCEOF`，handler 接收原被判断对象并返回 `Boolean`，省略 `at.target` 时匹配切片内全部 `INSTANCEOF` 判断；条件跳转使用 `at.value = InjectionPoint.JUMP`，handler 接收原始分支结果 `Boolean` 并返回新的分支结果，省略 `at.target` 时匹配切片内全部条件跳转，`GOTO` 与 `JSR` 不支持重定向；switch selector 使用 `at.value = InjectionPoint.SWITCH`，handler 接收原始 `Int` selector 并返回新的 `Int` selector，不支持 `At.target`；常量加载使用 `at.value = InjectionPoint.CONSTANT`，`At.target` 为常量文本，handler 接收原常量值并返回替换值，省略 `at.target` 时按 handler 首参与返回类型筛选兼容常量，不兼容候选不参与 `ordinal` 计数；抛异常点使用 `at.value = InjectionPoint.THROW`，handler 接收即将抛出的 `Throwable` 并返回替换后的 `Throwable`，原 `ATHROW` 仍会继续抛出返回值，如需跳过抛出应使用 `@WrapWithCondition(THROW)`。
方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、数组长度、裸 `ARRAYLENGTH`、局部变量读取、局部变量写入、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向都可用 `Slice` 限制匹配范围；`from` 边界之后、`to` 边界之前的目标调用、动态调用、NEW 构造表达式、字段访问、数组访问、数组长度、裸 `ARRAYLENGTH`、局部变量读写、类型转换、类型判断、条件跳转、switch 指令、常量加载或抛异常点才会参与匹配，边界本身不会被重定向，`ordinal` 会在切片内重新计数。关键重定向可同时设置 `require` / `allow` 约束实际替换数量，目标字节码漂移时会在转换阶段失败；`expect` 适合调试期记录期望命中数，不一致时只输出警告。

### 场景 9: 条件取消执行

```kotlin
@AsmMixin("com/example/Service")
object ConditionalMixin {
    @AsmInject(method = "process(Ljava/lang/String;)V", target = InjectionPoint.HEAD, cancellable = true)
    fun conditionalProcess(callback: CallbackInfo, input: String) {
        if (input.isEmpty() || input == "skip") {
            callback.cancel()
        }
    }
}
```

`CallbackInfo.cancel()` 需要 `@AsmInject(cancellable = true)`；漏写时会在 handler 调用期间抛出异常，避免补丁静默失效。需要兼容可取消与不可取消 handler 时，可先检查 `callback.isCancellable()`。
非 `void` 目标方法可直接在可取消 HEAD、TAIL 或普通 `INVOKE` / `INVOKE_ASSIGN` 的 `BEFORE` / `AFTER`
注入中调用 `callback.setReturnValue(value)`，该调用会同时取消后续目标方法逻辑。

`@WrapWithCondition` 可用于按条件跳过普通调用、`invokedynamic` 调用，也可在调用完成后按条件保留返回值，并支持字段读取、字段写入、数组元素读取、数组元素写入、数组长度读取、局部变量读取或写入、对象构造结果、类型转换、类型判断、常量加载、条件跳转、switch selector 或即将抛出的异常。调用返回值模式使用
`At(value = InjectionPoint.INVOKE_ASSIGN, target = "...")` 精确匹配非 `void` 调用；handler 首参接收调用返回值，返回 `false` 时用返回类型默认值替换本次返回表达式，且不会跳过原调用。
字段读取模式使用
`At(value = InjectionPoint.FIELD, target = "...")` 精确匹配字段，也可省略字段目标按 handler 首参与 `Boolean` 返回类型筛选兼容读取；handler 首参接收 `GETFIELD` / `GETSTATIC`
读取出的字段值，不接收 receiver，返回 `false` 时用字段类型默认值替换本次读取结果，不兼容字段读取不会参与 `ordinal` 或命中数。字段写入模式使用
`At(value = InjectionPoint.FIELD_ASSIGN, target = "...")` 精确匹配字段，也可省略字段目标按 handler 签名筛选兼容写入；`PUTFIELD` handler 参数为字段 owner 与待写入值，
`PUTSTATIC` handler 参数只包含待写入值，后续仍可追加目标方法参数前缀。数组元素读取使用
显式字段 selector 可写 `owner.field:desc`、`field:desc` 或 `field`，字段名必填；只有省略整个 `At.target` 才进入按 handler 签名筛选的字段候选推断。
`At(value = InjectionPoint.FIELD, target = "...", args = ["array=get"])`，handler 参数为已经读取出的元素值，
不接收数组引用或索引，返回 `false` 时用元素类型默认值替换本次读取结果。数组长度读取使用
`At(value = InjectionPoint.FIELD, target = "...", args = ["array=length"])`，handler 参数为 `Int` 长度值，
不接收数组引用，返回 `false` 时用 `0` 替换本次数组长度结果；非字段来源的裸 `ARRAYLENGTH` 使用
`At(value = InjectionPoint.ARRAY_LENGTH)`，不使用 `At.target` 或 `At.args`，handler 同样接收 `Int` 长度值。数组元素写入使用
`At(value = InjectionPoint.FIELD_ASSIGN, target = "...", args = ["array=set"])`，handler 参数为数组引用、
`Int` 索引与待写入元素值，返回 `false` 时跳过原 `xASTORE`。
局部变量读取使用 `At(value = InjectionPoint.LOAD, args = ["index=N"])`、`["var=N"]` 或 `["name=localName"]`
过滤候选，handler 先接收 `xLOAD` 读取值，返回 `false` 时用默认值替换本次读取结果且不回写槽位；局部变量写入使用
`At(value = InjectionPoint.STORE, args = ["index=N"])`、`["var=N"]` 或 `["name=localName"]` 过滤候选，handler 先接收 `xSTORE` 待写入值，返回 `false` 时跳过原 `xSTORE`。
对象构造模式使用 `At(value = InjectionPoint.NEW, target = "...")` 精确匹配构造类型，也可省略类型目标匹配切片内全部兼容构造点；handler 先接收构造完成后的引用，返回 `true` 时保留该对象，返回 `false` 时把本次构造表达式替换为 `null`。
类型转换模式使用 `At(value = InjectionPoint.CAST, target = "...")` 精确匹配类型，也可省略类型目标匹配切片内全部兼容类型转换；handler 先接收 `CHECKCAST` 完成后的引用，返回 `true` 时保留转换结果，返回 `false` 时把本次转换结果替换为 `null`。
类型判断模式使用 `At(value = InjectionPoint.INSTANCEOF, target = "...")` 精确匹配类型，也可省略类型目标匹配切片内全部兼容类型判断；handler 先接收原始判断结果 `Boolean`，返回 `true` 时保留原判断结果，返回 `false` 时把本次判断替换为 `false`。
条件跳转模式使用 `At(value = InjectionPoint.JUMP, target = "...")` 精确匹配条件跳转，也可省略跳转目标匹配切片内全部条件跳转；handler 先接收原始分支结果 `Boolean`，返回 `true` 时保留原分支结果，返回 `false` 时跳过原跳转，`GOTO` 与 `JSR` 不支持条件包裹。
switch 模式使用 `At(value = InjectionPoint.SWITCH)` 匹配 `tableswitch` / `lookupswitch`；handler 先接收原始 `Int` selector，返回 `true` 时保留原 selector，返回 `false` 时使用 `0` 继续分派，且不支持 `At.target`。
抛异常模式使用 `At(value = InjectionPoint.THROW, target = "...")` 精确匹配直接构造后抛出的异常类型，也可省略异常类型按 handler 签名筛选兼容抛异常点；handler 先接收即将抛出的 `Throwable`，返回 `true` 时保留原 `ATHROW`，返回 `false` 时跳过原抛出。
常量加载模式使用 `At(value = InjectionPoint.CONSTANT, target = "...")` 按常量文本过滤，也可省略 `target` 按 handler 首参筛选兼容常量；handler 首参接收原常量值，返回 `true` 时保留原值，返回 `false` 时用同类型默认值替换本次常量表达式。
动态调用没有 receiver，handler 先接收动态调用点描述符中的参数，再按需接收目标方法参数前缀。省略调用目标时按 handler 参数筛选兼容的普通调用或 `invokedynamic` 调用，返回 `false` 跳过非 `void` 调用时会留下返回类型对应的默认值，不兼容调用不会参与 `ordinal` 计数；省略 `INVOKE_ASSIGN` 目标时按 handler 首参筛选兼容的非 `void` 调用返回值，`void` 或不兼容候选不会参与 `ordinal` 计数。`INVOKE` 与 `INVOKE_ASSIGN` 可在 `At.args` 中声明唯一的 `ldc=<string>` 或 `string=<string>` 直接字符串实参过滤，过滤后再计算 `ordinal` 与命中数。构造器 `<init>` 不支持 `INVOKE` 条件包裹；命中构造器目标会在转换阶段失败。如需按构造完成后的对象决定是否保留表达式，应使用 `NEW`；如需替换或多次调用构造过程，应使用 `@Redirect` 或 `@WrapOperation`。引用类型参数可使用精确类型、父类型或 `Any` / `Object`；原始类型参数仍按 JVM 栈类型匹配。`INVOKE`、`INVOKE_ASSIGN`、`FIELD`、`FIELD_ASSIGN`、`LOAD`、`STORE`、`NEW`、`CAST`、`INSTANCEOF`、`CONSTANT`、`JUMP`、`SWITCH`、`ARRAY_LENGTH` 与 `THROW` 都可用 `Slice` 把候选点限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界内；数组 `array=get`、`array=length` 跟随 `FIELD`，`array=set` 跟随 `FIELD_ASSIGN`，裸数组长度使用 `ARRAY_LENGTH`。

### 场景 10: 修改返回值

```kotlin
@AsmMixin("com/example/Calculator")
object CalculatorMixin {
    @AsmInject(method = "calculate(I)I", target = InjectionPoint.RETURN)
    fun modifyResult(callback: CallbackInfoReturnable<Int>) {
        callback.value = callback.getReturnValueI() * 2
    }
}
```

### 场景 11: 多个注入点

```kotlin
@AsmMixin("com/example/Service")
object MultiInjectMixin {
    @AsmInject(method = "process()V", target = InjectionPoint.HEAD)
    fun injectHead(callback: CallbackInfo) = println("Before process")
    
    @AsmInject(method = "process()V", target = InjectionPoint.TAIL)
    fun injectTail(callback: CallbackInfo) = println("After process")
}
```

在 `RETURN` 注入中，`setReturnValue` 只修改当前返回点；在 `cancellable = true` 的 `HEAD`、`TAIL`
或普通 `INVOKE` / `INVOKE_ASSIGN` 的 `BEFORE` / `AFTER` 注入中，`setReturnValue` 会同时取消后续目标方法逻辑并作为提前返回值。
引用类型返回值可以被设置为 `null`，并会作为明确的新返回值写回。

### 场景 12: 指令点注入

`FIELD`、`FIELD_ASSIGN`、`CAST`、`INSTANCEOF`、`THROW` 可以把 handler 插入到具体字节码指令前后，`NEW` 可以插入到对象创建指令之前，适合观察字段访问、字段写入、类型转换、类型判断、对象创建或异常抛出位置。

```kotlin
@AsmMixin("com/example/Player")
object FieldPointMixin {
    @AsmInject(
        method = "getName()Ljava/lang/String;",
        target = InjectionPoint.FIELD,
        at = At(
            value = InjectionPoint.FIELD,
            target = "com/example/Player.name:Ljava/lang/String;",
            shift = Shift.BEFORE,
        ),
    )
    @JvmStatic
    fun beforeNameRead() {
        println("name field will be read")
    }

    @AsmInject(
        method = "createBuffer()Ljava/lang/StringBuilder;",
        target = InjectionPoint.NEW,
        at = At(value = InjectionPoint.NEW, target = "java/lang/StringBuilder"),
    )
    @JvmStatic
    fun beforeNewStringBuilder() {
        println("StringBuilder will be created")
    }

    @AsmInject(
        method = "castName(Ljava/lang/Object;)Ljava/lang/String;",
        target = InjectionPoint.CAST,
        at = At(value = InjectionPoint.CAST, target = "java/lang/String"),
    )
    @JvmStatic
    fun beforeStringCast() {
        println("value will be cast to String")
    }

    @AsmInject(
        method = "isString(Ljava/lang/Object;)Z",
        target = InjectionPoint.INSTANCEOF,
        at = At(value = InjectionPoint.INSTANCEOF, target = "java/lang/String"),
    )
    @JvmStatic
    fun beforeInstanceof() {
        println("value will be tested as String")
    }
}
```

指令点注入默认不会替换原始指令，也不会自动把栈顶字段值、待写入值、局部变量值、new 出来的对象、类型转换对象、类型判断结果、跳转条件栈值、switch selector、常量值、数组长度或异常对象传给 handler；只读观察同作用域局部变量时可显式使用 `@Local`。普通 `FIELD` / `FIELD_ASSIGN` / `LOAD` / `STORE` / `NEW` / `CAST` / `INSTANCEOF` / `JUMP` / `SWITCH` / `CONSTANT` / `ARRAY_LENGTH` / `THROW` 可用 `Slice` 缩小候选指令范围；除 `NEW` 外也可用 `At.by` 按真实字节码指令数移动插入锚点，偏移会跳过 label、frame 与 line number 等伪指令；普通 `LOAD` / `STORE` 还可用 `at.args = ["index=N"]` 或 `["var=N"]` 按 JVM 局部变量槽位过滤，也可用 `["name=localName"]` 按 LocalVariableTable 变量名过滤；目标 class 缺少调试变量表时名称过滤不会命中，应改用槽位或 `ordinal`。普通 `JUMP` 可用跳转操作码名或数字操作码过滤；普通 `SWITCH` 不支持 `At.target`，匹配 `tableswitch` 与 `lookupswitch`；普通 `CONSTANT` 可用常量文本过滤，`Shift.REPLACE` 会用 handler 返回值替换原常量加载；普通 `ARRAY_LENGTH` 只观察裸 `ARRAYLENGTH` 指令，不使用 `At.target` 或 `At.args`，也不会把数组引用或长度值传给 handler；普通 `THROW` 可用 `At.target` 的类型 internal name 或 binary name 只匹配 `ATHROW` 前直接构造出的同类型异常，但不会追踪局部变量或方法返回值来源。`NEW` 不支持 `Shift.AFTER` 和 `At.by`，`Shift.REPLACE` 仍按匹配前观察插入处理，因为此时未初始化对象仍在栈上，插入普通 handler 可能生成无法通过 JVM 校验的字节码。普通 `LOAD` / `STORE` 只能观察局部变量读写位置；如果需要只替换本次读取表达式值且不写回槽位，可使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.LOAD, args = ["index=N"]))`，也可在目标 class 保留调试变量表时把参数换成 `["name=localName"]`；如果需要改写本次写入前栈值并让原 `xSTORE` 继续写入槽位，可使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.STORE, args = ["index=N"]))` 或同样的名称过滤；如果需要保留可调用原读取值的操作句柄，可使用 `@WrapOperation(at = At(value = InjectionPoint.LOAD, args = ["name=localName"]))`；如果需要保留可调用待写入值的操作句柄并让原 `xSTORE` 继续写入 handler 返回值，可使用 `@WrapOperation(at = At(value = InjectionPoint.STORE, args = ["name=localName"]))`；如果需要读取并写回同一槽位，可使用 `@ModifyVariable(at = At(value = InjectionPoint.LOAD), index = N)`。普通 `CAST` 只能观察类型转换位置，不接收也不替换待转换对象；如果需要完全替换 `CHECKCAST`，可使用 `@Redirect(at = At(value = InjectionPoint.CAST, target = "..."))`；如果需要在 handler 中按需调用原类型转换，可使用 `@WrapOperation(at = At(value = InjectionPoint.CAST, target = "..."))`；如果只需要改写类型转换后的表达式值，可使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.CAST, target = "..."))`。普通 `INSTANCEOF` 只能观察类型判断位置，不接收也不改写 boolean 结果；如果需要完全替换类型判断，可使用 `@Redirect(at = At(value = InjectionPoint.INSTANCEOF, target = "..."))`；如果需要在 handler 中按需调用原类型判断，可使用 `@WrapOperation(at = At(value = InjectionPoint.INSTANCEOF, target = "..."))`；如果只需要改写类型判断结果，可使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.INSTANCEOF, target = "..."))`。普通 `JUMP` 只能观察跳转位置；如果需要直接替换条件跳转分支结果，可使用 `@Redirect(at = At(value = InjectionPoint.JUMP, target = "..."))`；如果需要保留原条件结果并改写新结果，可使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.JUMP, target = "..."))`；如果需要保留可调用原分支结果的操作句柄，可使用 `@WrapOperation(at = At(value = InjectionPoint.JUMP, target = "..."))`；如果只需要按额外条件决定是否保留原跳转，可使用 `@WrapWithCondition(at = At(value = InjectionPoint.JUMP, target = "..."))`。普通 `SWITCH` 只能观察 switch 指令位置；如果需要直接替换 selector，可使用 `@Redirect(at = At(value = InjectionPoint.SWITCH))`；如果需要保留原 switch 指令并改写 selector，可使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.SWITCH))`；需要保留可调用原 selector 的操作句柄时可使用 `@WrapOperation(at = At(value = InjectionPoint.SWITCH))`。普通 `THROW` 只能观察抛异常位置，不接收异常对象；如果需要直接替换异常对象，可使用 `@Redirect(at = At(value = InjectionPoint.THROW, target = "..."))`；如果需要保留原 `ATHROW` 并改写异常对象，可使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.THROW, target = "..."))`；如果需要可调用原异常对象的操作句柄，可使用 `@WrapOperation(at = At(value = InjectionPoint.THROW, target = "..."))`；如果只需要按条件决定是否保留原抛出，可使用 `@WrapWithCondition(at = At(value = InjectionPoint.THROW, target = "..."))`。如果常量替换需要读取原常量值，可使用 `@ModifyConstant`、`@Redirect(at = At(value = InjectionPoint.CONSTANT, target = "..."))`、`@ModifyExpressionValue(at = At(value = InjectionPoint.CONSTANT, target = "..."))` 或 `@WrapOperation(at = At(value = InjectionPoint.CONSTANT, target = "..."))`；如果需要按条件保留原常量或在条件不满足时把本次常量表达式替换为同类型默认值，也可使用 `@WrapWithCondition(at = At(value = InjectionPoint.CONSTANT, target = "..."))`。如果需要替换方法调用本身，应使用 `@Redirect` 或 `@WrapOperation`；如果只需要改写单个调用参数，应使用 `@ModifyArg`；如果需要一次改写多个调用参数，应使用 `@ModifyArgs`；如果需要替换实例方法调用或实例字段访问 receiver，应使用 `@ModifyReceiver`。如果需要改写构造完成后的对象表达式、字段待写入值、局部变量读取或待写入表达式值、类型转换结果、类型判断结果、条件跳转结果、switch selector、数组长度或异常对象，可根据场景使用 `@Redirect`、`@WrapOperation`、`@ModifyExpressionValue` 或 `@WrapWithCondition`。

原调用必须执行但返回表达式只在条件满足时采纳时，使用 `@WrapWithCondition(at = At(value = InjectionPoint.INVOKE_ASSIGN, target = "..."))`；handler 首参接收非 `void` 调用完成后的返回值，返回 `false` 会把本次返回表达式替换为返回类型默认值。

只需要按额外条件决定是否保留构造完成后的对象时，使用 `@WrapWithCondition(at = At(value = InjectionPoint.NEW, target = "..."))`；handler 首参接收构造完成后的引用，返回 `false` 会把本次构造表达式替换为 `null`。

只需要按额外条件决定是否保留原 `CHECKCAST` 转换结果时，使用 `@WrapWithCondition(at = At(value = InjectionPoint.CAST, target = "..."))`；handler 首参接收转换完成后的引用，返回 `false` 会把本次转换结果替换为 `null`。

只需要按额外条件决定是否保留原 `INSTANCEOF` 判断结果时，使用 `@WrapWithCondition(at = At(value = InjectionPoint.INSTANCEOF, target = "..."))`；handler 首参接收原始 `Boolean` 判断结果，返回 `false` 会把本次判断替换为 `false`。

普通 `INVOKE_STRING` 同样属于观察型指令点，可用 `Slice` 缩小候选调用范围，也可用 `At.by` 调整插入锚点。它必须通过 `At.target = "owner.name(desc)"` 或 `At.target = "owner/name(desc)"` 匹配普通方法调用，并通过唯一一个 `ldc=<string>` 或 `string=<string>` 过滤调用实参中的直接 `LDC String`；过滤值按 `=` 后的完整文本匹配，前后空格不会被修剪；handler 不接收字符串实参，也不会替换该字符串。局部变量、字符串拼接、方法返回值和 `invokedynamic` 字符串来源不会被匹配。需要在同一类调用点上替换调用、包裹操作、条件保留、改写返回值或替换 receiver 时，使用 `@Redirect(INVOKE)`、`@WrapOperation(INVOKE)`、`@WrapWithCondition(INVOKE/INVOKE_ASSIGN)`、`@ModifyExpressionValue(INVOKE/INVOKE_ASSIGN)` 或 `@ModifyReceiver(INVOKE)` 并声明同样的直接字符串实参过滤；`@ModifyReceiver(INVOKE)` 的过滤只检查调用参数来源，不匹配 receiver。

## Handler 参数顺序

普通 `@AsmInject`（`HEAD` / `TAIL` / `RETURN` 与多数指令点观察注入）的 handler 参数按声明顺序映射。
把 `CallbackInfo` 放错位置时，框架不会自动纠正，多余参数会映射失败或拿到错误值。

### 标准顺序

1. **`CallbackInfo` / `CallbackInfoReturnable<T>`**（可选；需要取消或改返回值时放在第一位）
2. **目标类的 `this`**（可选；仅实例目标方法，类型需兼容目标类，可用父类 / 接口 / `Any` / `Object`）
3. **目标方法参数前缀**（按原方法声明顺序；可不声明后面不需要的参数）
4. **`@Local` 局部变量**（可选；只读捕获当前注入锚点可见的局部变量）

### 正确示例

```kotlin
@AsmInject(
    method = "a(Lcom/example/Unit;FZ)V",
    target = InjectionPoint.HEAD,
    cancellable = true,
)
private fun optimizeEarlyExit(
    ci: CallbackInfo,          // 1. CallbackInfo
    self: TargetClass,         // 2. 目标 this
    unit: Unit,                // 3. 原方法参数
    radius: Float,
    firstPass: Boolean,
) {
    if (radius <= 0f) {
        ci.cancel()
    }
}
```

### 常见错误

```kotlin
// ❌ CallbackInfo 放在最后：会被当成“多出来的目标参数”，映射失败或拿到 null
private fun wrongOrder(
    self: TargetClass,
    unit: Unit,
    radius: Float,
    firstPass: Boolean,
    ci: CallbackInfo,
)
```

### 可省略的参数

- 不需要取消 / 改返回值时，可省略 `CallbackInfo`（保持 `cancellable = false`）
- 不需要访问目标实例时，可省略 `this`
- 不需要全部原方法参数时，只声明需要的前缀即可
- `INVOKE` 的 `BEFORE` / `AFTER` 与 `INVOKE_ASSIGN` 会先接收匹配调用点的方法参数前缀，再追加目标方法参数前缀；实例调用的 receiver 不会作为普通 handler 参数传入

更多真实示例见 `src/test/kotlin/kim/der/relaycn/asm/mixin/ThisAccessMixin.kt`。

### 减少变量名和签名硬编码

在支持局部捕获的 RETURN / TAIL / 普通指令点，`@Local` 可按唯一精确 JVM 类型捕获；
`@Origin` 可直接取得外围目标方法签名。两者都不占用未标注参数的位置，当前开发版可这样写：

```kotlin
@AsmMixin("example/Calculator")
object CalculatorTrace {
    @JvmStatic
    @AsmInject(method = "calculate(I)Ljava/lang/String;", target = InjectionPoint.RETURN, require = 1)
    fun finished(@Origin signature: String, @Local number: Long, input: Int) {
        println("$signature input=$input number=$number")
    }
}
```

这里假设 `calculate(int)` 返回前只有一个仍在作用域中的 `long` 变量。`@Local` 依赖目标的
LocalVariableTable；`@Origin` 不依赖调试信息，返回如 `example.Calculator.calculate(I)Ljava/lang/String;`。
Java 参数分别写成 `@Origin String signature`、`@Local long number`；Kotlin 无需其他专用标记。

多个同类型变量用 `@Local(ordinal = N)` 选择，按槽位升序从 0 计数，包含目标形参、排除实例槽位 0。
例如 String 参数 `input` 和 String 局部变量 `first`、`second` 依次占槽位 1、2、3，
`@Local(ordinal = 2)` 取得 `second`。它不能与名称或 index 混用，也不影响 `@AsmInject.ordinal`。
Kotlin `Long` 和 `Long?` 的 JVM 类型不同，自动捕获需要精确类型；引用父类型接收仍可用显式 name/index。
完整边界见 [Local API](API.md#local) 和 [Origin API](API.md#origin)，可运行示例见
[LocalInferenceTest](../src/test/kotlin/kim/der/relaycn/asm/LocalInferenceTest.kt) 与
[OriginBindingTest](../src/test/kotlin/kim/der/relaycn/asm/OriginBindingTest.kt)。

## 最佳实践

### 1. 组织 Mixin 类

按功能模块组织：

```
com.example.mixins/
├── logging/LoggingMixin.kt
├── validation/ValidationMixin.kt
└── enhancement/CacheMixin.kt
```

### 2. 使用包扫描

```kotlin
AsmScanner.scanPackage("com.example.mixins")
```

### 3. 约束注入命中数

对关键补丁显式声明命中数，能在目标字节码变动时更早失败：

```kotlin
@AsmInject(
    method = "value(Z)Ljava/lang/String;",
    target = InjectionPoint.RETURN,
    require = 2,
    allow = 2,
)
fun onEveryReturn() {
}
```

同样的契约也适用于关键参数修改、关键参数组修改、关键 receiver 修改、关键操作包裹、关键条件包裹、关键变量修改、关键返回值修改、关键表达式值修改、关键常量修改和关键重定向：

```kotlin
@ModifyArg(
    method = "buildMessage(Ljava/lang/String;)Ljava/lang/String;",
    index = 0,
    at = At(value = InjectionPoint.INVOKE, target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;"),
    require = 1,
    allow = 1,
)
fun normalizeArgument(original: String): String = original.trim()

@ModifyArgs(
    method = "join(Ljava/lang/String;I)Ljava/lang/String;",
    at = At(value = InjectionPoint.INVOKE, target = "com/example/Text.combine(Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;"),
    require = 1,
    allow = 1,
)
fun normalizeArguments(args: Args) {
    args.setAll(args.get<String>(0), args.get<String>(1).trim())
}

@ModifyReceiver(
    method = "render(Ljava/lang/String;)Ljava/lang/String;",
    at = At(value = InjectionPoint.INVOKE, target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;"),
    require = 1,
    allow = 1,
)
fun replaceReceiver(original: String): String = original.trim()

@WrapOperation(
    at = At(value = InjectionPoint.INVOKE, target = "java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;"),
    require = 1,
    allow = 1,
)
fun render(
    receiver: String,
    value: String,
    operation: Operation<String>,
): String = operation.call(receiver.trim(), value)

@WrapWithCondition(
    at = At(value = InjectionPoint.INVOKE, target = "com/example/Audit.emit(Ljava/lang/String;)V"),
    require = 1,
    allow = 1,
)
fun notify(message: String): Boolean = message.isNotBlank()

@ModifyVariable(
    method = "normalize(Ljava/lang/String;)Ljava/lang/String;",
    at = At(value = InjectionPoint.STORE),
    ordinal = 0,
    require = 1,
    allow = 1,
)
fun normalizeStoredLocal(value: String): String = value.trim()

@ModifyReturnValue(
    method = "lookup(Ljava/lang/String;)Ljava/lang/String;",
    ordinal = 0,
    require = 1,
    allow = 1,
)
fun fallbackLookupResult(original: String?): String = original ?: "default"

@ModifyExpressionValue(
    at = At(value = InjectionPoint.INVOKE, target = "java/lang/String.trim()Ljava/lang/String;"),
    require = 1,
    allow = 1,
)
fun format(original: String): String = original.lowercase()

@ModifyExpressionValue(
    at = At(value = InjectionPoint.CONSTANT, target = "vanilla"),
    require = 1,
    allow = 1,
)
fun rewriteLabel(original: String): String = "relay-$original"

@ModifyExpressionValue(
    at = At(value = InjectionPoint.JUMP, target = "IFEQ"),
    require = 1,
    allow = 1,
)
fun keepBranch(original: Boolean): Boolean = original

@ModifyConstant(method = "maxPlayers()I", constant = "20", require = 1, allow = 1)
fun expandLimit(original: Int): Int = original * 2

@Redirect(
    target = "java/net/Socket.connect(Ljava/net/SocketAddress;I)V",
    require = 1,
    allow = 1,
)
fun connect(socket: Socket, address: SocketAddress, timeout: Int) {
    socket.connect(address, timeout)
}
```

`@Redirect(INVOKE)` 可匹配普通方法调用、构造器 `<init>` 调用和 `invokedynamic` 调用。动态调用没有 receiver，
handler 先接收调用点描述符中的参数，再按需接收目标方法参数前缀；目标按 bootstrap owner、动态调用名或 bootstrap 方法名，以及调用点描述符匹配。
省略调用目标时，框架会按 handler 签名筛选兼容的普通调用、构造器调用或动态调用，非兼容调用不会参与 `ordinal` 和命中数统计。
若只想替换带固定直接字符串实参的调用点，可在 `At.args` 中声明唯一的 `ldc=<string>` 或 `string=<string>`，
该过滤只检查调用参数来源，不匹配 receiver、局部变量、拼接字符串、方法返回值或 bootstrap 常量。
只替换带固定直接字符串实参调用点的 receiver 时，`@ModifyReceiver(INVOKE)` 可使用同样的 `At.args` 过滤；
过滤后再计算 `ordinal` 与命中数，字段 receiver 模式不使用该字符串过滤，携带 `At.args` 会在转换阶段失败。
省略 `method` 时，handler 名称必须与目标方法名一致，框架会按重定向点和 handler 签名匹配唯一同名目标方法；多个兼容重载需要显式指定完整方法签名。

`require` 限制最少命中数，`allow` 限制最多命中数；违反时转换失败。`expect` 可用于调试期望值，设置为非默认值时不一致只输出警告。

多版本目标字节码适配时，可以用 `@Group` 把多个候选处理器合并为一个总命中数契约。组内单个候选默认允许 0 命中，
这表示方法内候选操作可以不命中，不普遍表示目标方法可以不存在；例如下方 `@ModifyConstant` 的 `name()` 必须存在。
`@WrapMethod` 另有显式缺失目标按 0 命中累计的支持；整个组始终必须满足 `min` / `max`。
未分组处理器仍保持默认必须命中的旧契约：

```kotlin
@AsmMixin("com/example/Config")
object VersionedConfigMixin {
    @Group(name = "configName", min = 1, max = 1)
    @ModifyConstant(method = "name()Ljava/lang/String;", constant = "modern-config")
    fun modernName(original: String): String = "patched-config"

    @Group(name = "configName", min = 1, max = 1)
    @ModifyConstant(method = "name()Ljava/lang/String;", constant = "legacy-config")
    fun legacyName(original: String): String = "patched-config"
}
```

`@Group` 不改变 Mixin 应用顺序；如果需要调整不同 Mixin 的先后顺序，仍应使用 `@AsmMixin(priority = ...)`
或调整注册方式。同组处理器显式声明自身 `require` / `allow` / 非默认 `expect` 时，会先校验单处理器契约，再参与组级累计。
同一组内的 `min` / `max` / `expect` 必须一致；`name` 空白、`min` / `max` 为负数、`min > max` 或 `expect < -1` 会在转换阶段失败。
`@WrapMethod(method = "...")` 也遵循该规则：带组的旧版本整方法候选缺失按 0 命中累计，未分组候选仍直接失败。

当需要把同一组重定向规则应用到目标类的所有普通方法时，使用 `@RedirectAllMethods`。它不会用 `@Redirect.method` 筛选目标方法，会跳过构造器 `<init>` 和类初始化方法 `<clinit>`，并按整个目标类的总命中数校验 `require` / `allow` / `expect`；`ordinal` 和 `slice` 仍然只在单个目标方法内生效。

### 4. 错误处理

```kotlin
try {
    val transformed = processor.transform(className, classBytes, source)
} catch (e: Exception) {
    logger.error("Failed to transform: $className", e)
}
```

### 5. 方法签名格式

使用 JVM 内部名称格式：

- `"method()V"` - 无参数，返回 void
- `"method(Ljava/lang/String;)V"` - String 参数，返回 void
- `"method(Ljava/lang/String;I)Ljava/lang/String;"` - String 和 int 参数，返回 String

### 6. 静态目标与 handler 静态性

生成或覆盖静态目标成员、Accessor/Invoker 静态性匹配、构造器 Invoker 等需要静态入口的场景，
handler 必须是 Java 静态方法或 Kotlin `@JvmStatic` 方法。普通 `@AsmInject`、`@Redirect`、`@WrapOperation`、
`@WrapWithCondition`、`@ModifyArg`、`@ModifyArgs`、`@ModifyReceiver`、`@ModifyExpressionValue`、
`@ModifyVariable`、`@ModifyReturnValue` 等 handler 也可以使用 Kotlin `object` 实例方法，框架会通过
`INSTANCE` 调用。

覆盖静态方法时可以这样声明：

```kotlin
@Overwrite(method = "staticMethod()V")
@JvmStatic
fun staticMethod() { }
```

### 7. Shadow 字段使用

Shadow 字段的类型与 `static` 属性必须匹配目标。引用目标实例字段时使用普通 `class`；
`object` / `companion` 字段通常编译为静态字段，只适合对应的静态目标字段。
直接访问目标成员的改写仅发生在 `@Overwrite`、`@Copy` 和 inline `@AsmInject` 复制的方法体中；
普通 handler 的 `this` 仍属于 Mixin。以下是实例字段占位声明：

```kotlin
@AsmMixin("Target")
class MyMixin {
    @Shadow()
    private val field: String? = null

    @Shadow("actualName")
    private val aliasName: String? = null
}
```

Shadow 目标名称解析规则：

- `@Shadow()` 使用声明名匹配目标成员
- `@Shadow("shadow_name")` 去掉 `shadow_` 前缀后匹配目标成员 `name`
- `@Shadow("actualName")` 直接匹配显式目标成员 `actualName`
- Shadow 字段/方法可匹配目标类自身成员或可从来源读取 classfile 的父类中的可继承成员

### 8. 性能考虑

- 避免在注入方法中执行耗时操作
- 使用 `inline = true` 减少方法调用开销
- inline handler 内部可以保留普通 try/catch；异常范围只覆盖 handler 自身指令，目标方法后续业务代码不会被该 catch 包住
- 合理使用 `require` / `allow` 约束关键注入点数量

### 9. 测试 Mixin

```kotlin
@Test
fun testMixin() {
    AsmRegistry.clear()
    AsmRegistry.register(requireNotNull(source.read("com/example/MyMixin")), source)
    val transformed = processor.transform(className, originalBytes, source)
    // 测试转换后的行为
}
```

## 调试技巧

### 生成转换后的类文件

推荐使用框架自带的 `AsmBytecodeDump`，它会自动创建父目录，并支持写出 `.class` 或 ASM Trace 文本：

```kotlin
import kim.der.relaycn.asm.utils.AsmBytecodeDump
import java.nio.file.Path

val transformed = processor.transform(className, classBytes, source)

// 写出 .class，再用 JD-GUI / CFR 反编译
AsmBytecodeDump.writeClassFile(
    className = "com/example/TargetClass",
    classfileBuffer = transformed,
    outputDirectory = Path.of("build/asm-dump"),
)

// 或直接查看 ASM Trace 文本
val trace = AsmBytecodeDump.toText(transformed)
println(trace)
AsmBytecodeDump.writeText(transformed, Path.of("build/asm-dump/Target.trace.txt"))
```

`AsmBytecodeDump` 只做只读导出，不会修改输入字节码，也不会触发额外转换。

不改代码时，可以用系统属性让 `AsmProcessor`（包括 Java Agent 入口）自动导出每个实际改写的类：

```bash
java -Dkim.der.relaycn.asm.dump=build/asm-dump -javaagent:ASM-Framework-0.0.2-agent.jar -cp your-app.jar com.example.Main
```

原始字节写到 `build/asm-dump/before/<internal name>.class`，改写结果写到 `build/asm-dump/after/<internal name>.class`，可以直接对比两份反编译结果。没有匹配或匹配后没有改写的类不会导出；目录不可写时只在标准错误输出警告，转换结果不受影响。属性名也可以通过常量 `AsmProcessor.DUMP_PROPERTY` 引用。

### 监听转换结果

需要确认 Mixin 是否命中时，可以注册 `AsmTransformListener`。它对所有 `AsmProcessor` 生效，包括 Java Agent 入口：

```kotlin
import kim.der.relaycn.asm.transformer.AsmProcessor
import kim.der.relaycn.asm.transformer.AsmTransformListener

val listener = object : AsmTransformListener {
    override fun onTransformed(className: String, mixins: List<String>) = println("改写 $className <- $mixins")
    override fun onUnchanged(className: String, mixins: List<String>) = println("已匹配但未改写 $className <- $mixins")
    override fun onError(className: String, mixins: List<String>, error: Throwable) = error.printStackTrace()
}
AsmProcessor.addListener(listener)
// 不再需要时
AsmProcessor.removeListener(listener)
```

没有任何 Mixin 匹配的类不会回调。回调在转换线程上同步执行，应尽快返回；回调抛出的异常只输出警告，不影响转换结果，`onError` 结束后原异常照常抛出。

### 启动前检查全部 Mixin

不必等目标类加载，可以在启动或构建期一次性试应用所有精确注册的 Mixin：

```kotlin
val report = AsmProcessor().audit(ClassFileSource.fromLoader(targetLoader))
check(report.isClean) { report.toString() }
```

报告把每个目标归入一类：`transformed`（已改写）、`unchanged`（匹配但未改写）、`missing`（来源中找不到 classfile）、`failures`（注入失败及原因）。
路径匹配器注册的规则无法枚举，需要时把目标名作为第二个参数传入，没有匹配的名称会出现在 `unmatched` 中。
audit 只读取字节并丢弃结果，不加载目标类，不触发 `AsmTransformListener`，也不按导出开关写文件。

### 添加日志

```kotlin
@AsmInject(method = "test()V", target = InjectionPoint.HEAD)
fun inject(callback: CallbackInfo) {
    println("[Mixin] Injecting into test()")
}
```

### 验证方法签名

使用 `javap -s` 查看实际的方法签名：

```bash
javap -s com.example.TargetClass
```

## 常见问题

**Q: 如何调试 ASM 转换？**  
A: 用 `AsmBytecodeDump.writeClassFile(...)` 导出转换后的 `.class`，或用 `AsmBytecodeDump.toText(...)` 查看 ASM Trace。详见 [调试技巧](#调试技巧)

**Q: Shadow 字段为什么必须是可空类型？**  
A: Shadow 字段只是引用，不会实际初始化，必须声明为可空类型并初始化为 `null`。

**Q: 如何访问目标类的 `this`？**  
A: 在普通 `@AsmInject` 中，把目标类兼容类型放在 `CallbackInfo` 之后、原方法参数之前。
完整顺序是：`CallbackInfo`（可选）→ 目标 `this`（可选）→ 原方法参数前缀 → `@Local`（可选）。
详见 [Handler 参数顺序](#handler-参数顺序)。

**Q: 支持 Kotlin 协程吗？**  
A: 目前不支持，建议在注入方法中使用同步代码。

## 故障排除

### Mixin 没有生效

- 检查是否已注册：`AsmRegistry.getForTarget("com/example/TargetClass")`
- 验证方法签名：使用 `javap -s` 查看实际签名
- 确保在类加载前注册 Mixin

### 方法签名错误

- 使用 `javap -s` 查看实际的方法签名
- 确保使用 JVM 内部名称格式（如 `Ljava/lang/String;`）
- 检查参数类型和返回类型是否匹配

### Shadow 字段无法访问

- 将 Mixin 改为 `class` 而不是 `object`
- 确保字段类型与目标类匹配
- 若 ASM 字段名与目标字段名不同，使用 `@Shadow("目标字段名")` 或 `shadow_` 前缀声明目标名

### 静态目标处理失败

如果是在 `@Overwrite`、静态 Accessor/Invoker 或构造器 Invoker 中生成静态入口，添加 `@JvmStatic`：

```kotlin
@Overwrite(method = "staticMethod()V")
@JvmStatic
fun staticMethod() { }
```

如果是普通注入、Redirect、Wrap 或 Modify handler，先检查 handler 参数、返回类型、`method` 与 `At` 目标；
Kotlin `object` 实例方法本身是支持的，不要把所有 handler 都改成 `@JvmStatic`。

### 转换后的类无法加载

- 检查转换后的字节码是否正确
- 使用 ASM 工具验证字节码
- 检查类依赖关系

### 多个 Mixin 冲突

- 检查 Mixin 应用顺序：所有来源统一按 priority 从高到低应用，同优先级保持注册顺序；同方法组合不能使用默认 -1
- 使用 `ordinal` 参数选择第 N 个匹配点，避免同一个注入处理器命中过多返回点、调用点或指令点
- 使用 `@Group(max = 1)` 约束多版本候选只允许一个命中；`@Group` 不会调整 Mixin 应用顺序
- 考虑合并冲突的 Mixin

## 示例代码

完整的示例代码请参考 `src/test/kotlin/kim/der/relaycn/asm/` 目录下的测试用例：

- `TestMixin.kt` - 基础注入、覆盖、访问器、调用器和 Shadow 示例
- `FrameworkReliabilityTest.kt` - `@ModifyVariable`、`@WrapOperation`、`@WrapMethod`、`@WrapWithCondition`、
  构造器调用器等可靠性测试
- `AsmScannerTest.kt` - 扫描和注册示例

## 更多资源

- [README.md](../README.md) - 项目概述
- [API.md](API.md) - 完整的 API 参考
- [REDIRECTION_MIGRATION.md](REDIRECTION_MIGRATION.md) - 旧 Redirection 方案迁移到注解式 Mixin API 的说明
- [测试用例](../src/test/kotlin/kim/der/relaycn/asm/) - 更多示例代码

