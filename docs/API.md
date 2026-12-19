# ASM-Framework API 文档

完整的 API 参考文档。

## 目录

- [核心 API](#核心-api)
- [Classfile API 迁移](#classfile-api-迁移)
- [注解 API](#注解-api)
- [工具类](#工具类)
- [高级用法](#高级用法)
- [类型映射参考](#类型映射参考)
- [注意事项](#注意事项)
- [示例项目](#示例项目)

## Classfile API 迁移

注册、扫描及转换使用 classfile 元数据；反射 `Method`/`Field` 输入及 `DescriptionUtil` 已移除，消费者需要重新编译。
日常注册可使用 `AsmRegistry.register(MyMixin::class.java)`；该便捷入口只取 Class 名称和定义加载器，之后仍走 classfile 解析。
离线工具直接传入字节。在宿主或 Agent 入口把目标 ClassLoader 适配成 `ClassFileSource`，后续统一传递该来源：

```kotlin
val source = ClassFileSource.fromLoader(loader)
val mixinBytes = requireNotNull(source.read("example/MyMixin"))
AsmRegistry.register(mixinBytes, source)
val transformed = AsmProcessor().transform("example/Target", targetBytes, source)
```

同一来源实例与 internal name 共同决定注册身份；重复注册请复用 `source`。离线工具可以使用
`ClassFileSource { internalName -> classfiles[internalName] }`，无需加载 Mixin 或签名类型。
来源必须提供注解默认值、继承校验和写帧所需的 classfile；缺少必要资源时转换失败，不回退到框架加载器。
Mixin 的注册来源负责注解元数据，目标的转换来源负责参数类型、继承和栈帧；两者可以使用不同加载器。

### Class 便捷入口与自定义加载器

```kotlin
listOf(FocusMixin::class.java, MenuMixin::class.java).forEach(AsmRegistry::register)
val mixins = listOf(FocusMixin::class.java, MenuMixin::class.java)
    .map(MixinClass::read)
    .associateBy { requireNotNull(it.getAnnotation(MixinAnnotations.ASM_MIXIN)).value }
```

上面的 Map 示例要求每个 Mixin 的 `value` 非空且互不相同；同目标多个 Mixin 或多目标声明交给 `AsmRegistry` 管理。
类字面量允许 JVM 加载声明类，但框架不会初始化该类、枚举反射成员或加载方法/字段签名依赖。
`MixinClass.read(type)` 和 Class 注册重载都按**定义加载器的资源视图**读取字节，不回退到 TCCL 或系统加载器。
自定义加载器必须提供 Mixin 及框架注解定义的 `.class` 资源；资源流会及时关闭，IO 异常原样传播。

Class 不能恢复 `defineClass` 时的原始字节。类定义优先本地、资源优先父级时，可能取得同名父资源；内名校验不能识别同名不同内容。
动态生成类、隐藏类、已回收资源或需要精确字节时，使用 `read(bytes, source)` / `register(bytes, source)`。
`ClassFileSource.fromLoader(null)` 使用平台资源视图；目标所需依赖不在该视图时，使用显式 classfile 来源。

同一 Class 复用来源身份，不同定义加载器的同名类保留各自的注册条目；Class 入口每次读取当前资源，不缓存解析结果。
来源身份用于去重，不会自动划分目标加载器的规则范围；独立环境需要下文的 `MixinRegistry`。
精确目标注册保留首次快照，修改资源后应先 `clear()` 再注册；路径匹配每次调用追加独立快照。Class 入口与单独创建的 `ClassFileSource`
具有不同来源身份，混用两种入口不保证去重。注册或外部快照持有期间仍保留来源；`clear()` 不关闭调用方加载器。

自定义注入器使用 `MixinClass.read(bytes, source)`、`MixinMethod`、`MixinField` 和 `MixinAnnotations` 键读取元数据。
字节数组与公开注解值均与内部快照隔离；公开集合不能改写注册状态。直接调用工厂时，显式传入本次转换的同一个 `ClassHierarchy`：

```kotlin
val hierarchy = ClassHierarchy(source, node)
TargetClassContext(className, node, asmInfo, hierarchy).applyAsm()
// 自定义 AsmTransformer 内复用解析器和 reader 写回：
return writeClass(node, hierarchy, reader)
```

Kotlin `object` 的实例 handler 通过公开、静态、同类型 `INSTANCE` 字段元数据识别，转换时不读取字段或执行初始化器。
`@JvmStatic` handler 直接生成静态调用，字段注解继续使用 `@field:`。非内联 handler 及依赖仍需由最终程序的运行 classpath 提供。
运行期 `Operation` 和 `DefaultReturnValueProvider` 保留执行所需反射；转换期不会调用它们解析类型。

## 核心 API

### AsmRegistry

默认全局注册表门面，所有静态入口共享同一份规则。需要独立作用域时创建 `MixinRegistry()`。

#### 方法

##### `register(type: Class<*>)`

注册调用方已取得的 Mixin Class，例如 `AsmRegistry.register(MyMixin::class.java)`。
不要求实例化 Kotlin object；缺失资源或资源中的类名不匹配时明确失败。其他行为与 bytes 入口一致，加载器约束见上文。

##### `register(bytes: ByteArray, source: ClassFileSource)`

注册一个 ASM 类。

**参数：**

- `bytes`: 完整 Mixin classfile；未标注 `@AsmMixin` 或未声明目标类时会被跳过
- `source`: 显式依赖字节码来源，用于读取注解默认值；不会调用业务类加载或初始化

同一 `source` 实例中的相同 internal name 不会重复注册；不同来源的同名 Mixin 保留为独立条目。
同一个注册表中匹配相同目标的条目仍会一起应用。
复用来源对象才能保持注册身份稳定。`targets` 中重复的目标名只注册一次；同一来源、同名类保留首次快照，更新前先 `clear()`。

##### `registerWithPathMatcher(bytes: ByteArray, source: ClassFileSource, pathMatcher: Find<String, Boolean>)`

注册一个按目标类路径动态匹配的 ASM 类。`pathMatcher` 接收目标类 internal name，返回 `true` 表示该 ASM 应用于该目标类。

该入口适合批量处理某个包、前缀或运行时才能确定的目标类。路径匹配注册不会强制校验 classfile
是否带 `@AsmMixin`，调用方需要保证类中的 handler 声明符合框架约定；未标注 `@AsmMixin` 时使用默认 priority `-1`。

##### `registerWithPathMatcher(type: Class<*>, pathMatcher: Find<String, Boolean>)`

便捷形式：`AsmRegistry.registerWithPathMatcher(MyMixin::class.java) { it.startsWith("com/example/") }`。
加载器边界与 Class 注册相同。两种路径匹配入口每次都追加独立条目，不按 Mixin 去重，因为匹配器可以不同。

##### `getForTarget(targetClass: String): List<AsmInfo>`

返回目标类匹配到的 ASM 列表。

`targetClass` 使用 JVM internal name，例如 `com/example/TargetClass`。路径匹配和精确注册合并后按 priority
从高到低排序，priority 相同保持注册顺序。
注册关系变化后会清空缓存，下一次查询重新计算匹配结果。

路径匹配器在注册表锁外执行，可并发调用，也可在回调内注册或扫描；回调自身的线程安全由调用方保证。
一次查询使用捕获时的注册快照，匹配期间新增或清理的注册关系在下一次查询生效，旧快照不会重新写回缓存。
非空结果最多缓存 4096 个目标，未命中结果不缓存；匹配器异常原样传播，也不会缓存部分匹配结果。
结果列表及条目的 `targets` 均不可修改，Java 修改方法会抛出 `UnsupportedOperationException`；需要编辑时自行复制。

##### `clear()`

清空所有注册的 ASM、路径匹配器与目标缓存。该入口主要用于测试隔离、重新扫描或 agent 生命周期重置。
同时释放扫描来源引用；扫描器不创建类加载器，每次资源读取及时关闭 JAR 和流。
调用方提供的加载器不会被关闭。清理后重新扫描会建立新来源，适用于读取更新后的 JAR。
`AsmRegistry.clear()` 不清理独立注册表或 Agent 绑定，也不撤销已经定义的类。

**示例：**

```kotlin
AsmRegistry.register(MyMixin::class.java)
val asms = AsmRegistry.getForTarget("com/example/TargetClass")
AsmRegistry.clear()
```

### MixinRegistry

实例注册表，提供与 `AsmRegistry` 相同的注册、路径匹配、查询和清理方法。
每个实例独立持有规则、扫描来源、注册顺序和匹配缓存，不合并默认全局规则。

```kotlin
val registry = MixinRegistry()
registry.register(mixinBytes, mixinSource)
val processor = AsmProcessor(registry)
val output = processor.transform(targetName, targetBytes, targetSource)
```

扫描器的全部 `scan*` 方法均可在最后传入 `registry`，例如
`AsmScanner.scanJarWithResult(File("mixins.jar"), "example.mixins", registry)`；省略时仍使用全局表，
Java 原有参数数量的静态重载仍可调用。扫描、处理器和 Agent 绑定应使用同一个实例。

`clear()` 仅清理该实例；后续查询立即使用新状态，已经取得快照的转换仍可完成。
它不会解除 Agent 绑定、关闭 loader 或回滚已定义的类。非内联 handler 的运行期类解析遵循目标 loader 的
委派规则；若多个目标 loader 委派到同一个 handler Class，其静态字段和 Kotlin object 状态仍然共享。

- `exactTargets(): Set<String>` - 返回精确注册目标的只读有序快照；路径匹配器无法枚举，不在结果中

### AsmInfo

`AsmInfo` 是 `AsmRegistry` 写入注册表后的不可变注册条目，用于描述一个 ASM 类如何匹配目标类。

#### 属性

**属性：**

- `asmClass: MixinClass` - classfile 元数据快照，通常带有 `@AsmMixin`，也可由路径匹配入口显式注册
- `targets: List<String>` - 精确匹配的目标类 internal name 列表
- `pathMatcher: Find<String, Boolean>?` - 可选路径匹配器；返回 `true` 表示该 ASM 应用于给定目标类
- `priority: Int = -1` - Mixin 应用优先级；数值越高越先应用，-1 禁止跨 Mixin 重复修改同一方法
- `registrationOrder: Long = 0L` - 注册序号；同 priority 时保持注册顺序

精确目标注册会填充 `targets`，并保持 `pathMatcher` 为空；路径匹配注册会填充 `pathMatcher`，并保持 `targets` 为空。
`priority` 与 `registrationOrder` 统一决定两种注册来源的应用顺序。

### Find

`Find<T, R>` 是单参数查找/匹配函数接口，用于在不依赖 Kotlin 函数类型 ABI 的位置传递匹配逻辑。

#### 方法

**方法：**

- `invoke(t: T): R` - 执行查找或匹配，并返回结果

在路径匹配注册中，`Find<String, Boolean>` 的输入是目标类 internal name，返回 `true` 表示该 ASM 应用于该目标类。

### AsmScanner

ASM 扫描器，用于自动扫描和注册 ASM 类。

#### 方法

**方法：**

- `scanPackage(packageName: String)` - 使用当前线程上下文类加载器扫描包，并忽略诊断结果
- `scanPackageWithResult(packageName: String): AsmScanResult` - 扫描包并返回注册、跳过与失败统计
- `scanDirectory(directory: File, packageName: String)` - 使用当前线程上下文类加载器扫描目录，并忽略诊断结果
- `scanDirectoryWithResult(directory: File, packageName: String): AsmScanResult` - 扫描目录并返回诊断结果
- `scanJar(jarFile: File, packageName: String)` - 扫描 JAR，并忽略诊断结果
- `scanJarWithResult(jarFile: File, packageName: String): AsmScanResult` - 扫描 JAR 并返回诊断结果；`packageName` 为空字符串时扫描整个 JAR
- `scanClassLoader(classLoader: ClassLoader, packageName: String)` - 扫描类加载器中的包资源，并忽略诊断结果
- `scanClassLoaderWithResult(classLoader: ClassLoader, packageName: String): AsmScanResult` - 扫描类加载器中的包资源并返回诊断结果

目录/JAR 扫描按规范路径与入口加载器身份复用 `ClassFileSource`，重复扫描不会重复注册同一个 Mixin。
来源优先读取扫描路径本身，再读取入口资源；不会请求加载 Mixin 或签名依赖。扫描字节优先于父加载器的同名类。
没有注册的来源立即释放。已注册来源可能继续读取依赖，使用期间应保持文件内容稳定，更新前先清理注册表。
非内联 handler 的运行时定义与依赖由宿主加载器负责，扫描器只提供转换期元数据。

多版本 JAR 按当前运行时可见的逻辑类名扫描，同一个类只扫描一次，也包括仅存在于适用版本中的类。
扫描与字节码读取使用同一运行时版本，未来版本条目不会加载；普通 JAR 不启用版本覆盖。
`module-info.class` 和 `META-INF` 元数据不参与类扫描。目录扫描允许空包名，此时从给定的类路径根目录开始递归。

**示例：**

```kotlin
AsmScanner.scanPackage("com.example.asms")
AsmScanner.scanDirectory(File("build/classes/kotlin/main/com/example/asms"), "com.example.asms")
AsmScanner.scanJar(File("asms.jar"), "com.example.asms")

val result = AsmScanner.scanPackageWithResult("com.example.asms")
if (result.failures.isNotEmpty()) {
    result.failures.forEach { failure ->
        println("${failure.className}: ${failure.reason}")
    }
}
```

非空包名的目录扫描应传入该包实际所在的目录，而非 classpath 根目录；扫描器从包目录回溯来源根目录，无需加载其中的类。

`AsmScanResult` 是不可变扫描快照，包含：

- `registeredClasses: List<String>` - 本轮扫描成功处理注册的 Mixin 类名，使用 Java binary name；重复注册是幂等的，因此列表长度不等于注册表新增数量
- `skippedClasses: List<String>` - classfile 可解析但未标注 `@AsmMixin` 的类名
- `failures: List<AsmScanFailure>` - 扫描、classfile 解析或依赖资源读取失败的条目

`AsmScanFailure` 描述单个失败项，包含：

- `className: String` - 失败对象标识；单类失败时为 Java binary name，包、类加载器或 JAR 级失败时可能是包名或 JAR 路径
- `reason: String` - 失败原因摘要，优先来自异常消息，缺失时为异常类名

多个扫描来源的结果可通过 `merge(other)` 合并。合并只拼接列表，不去重，也不改变扫描顺序。

### AsmProcessor

ASM 处理器，负责应用指定注册表中的规则。`AsmProcessor(registry)` 只查询该实例；
无参 `AsmProcessor()` 保留默认全局行为。

#### 方法

**方法：**

- `transform(className: String, classfileBuffer: ByteArray, source: ClassFileSource): ByteArray` - 转换类字节码；没有匹配 ASM 或匹配 ASM 未产生实际改写时返回原始字节码
- `applyAsms(className: String, classNode: ClassNode, source: ClassFileSource): Boolean` - 使用显式 classfile 来源修改传入节点，至少一个 ASM 生效时返回 `true`
- `shouldTransform(className: String): Boolean` - 仅查询构造时指定的注册表，判断目标类是否存在匹配 ASM，不读取或解析 classfile 字节码
- `audit(source: ClassFileSource, targets: Collection<String> = registry.exactTargets()): AsmAuditReport` - 离线试应用目标的全部匹配 Mixin，按 `transformed`、`unchanged`、`unmatched`、`missing`、`failures` 分类报告；不加载类、不触发回调、不导出，单个目标失败不中断其余目标。`isClean` 在没有未改写、缺失和失败目标时为 `true`

**伴生对象：**

- `addListener(listener: AsmTransformListener)` - 注册全局转换回调，对所有处理器（含 Agent 入口）之后开始的转换生效；同一实例只保留一份
- `removeListener(listener: AsmTransformListener)` - 移除回调；未注册时不做任何事
- `DUMP_PROPERTY = "kim.der.relaycn.asm.dump"` - 设为目录后，实际改写的类把原始字节写到 `<目录>/before/`、结果写到 `<目录>/after/`；写盘失败只输出警告

`AsmTransformListener` 的三个回调均有空默认实现：`onTransformed(className, mixins)` 表示至少一个 Mixin 实际改写，
`onUnchanged(className, mixins)` 表示有匹配但没有改写，`onError(className, mixins, error)` 在原异常抛出前调用。
没有匹配的类不回调。回调在转换线程上同步执行；回调自身抛出的异常只输出警告，不改变转换结果或原始异常。

多个 ASM 的执行顺序由该注册表的 `getForTarget(className)` 决定：所有匹配统一按 priority 从高到低应用，
priority 相同则保持注册顺序。任一 ASM 应用失败时会抛出
`AsmTransformException`，本次转换不会继续写出部分改写后的字节码。

**示例：**

```kotlin
val processor = AsmProcessor()
if (processor.shouldTransform("com/example/TargetClass")) {
    val transformed = processor.transform("com/example/TargetClass", originalBytes, source)
}
```

### AsmTransformException

ASM 转换失败异常。`AsmProcessor` 在某个 ASM 应用失败时会立即抛出该异常，并停止当前目标类的后续转换，避免写出部分改写后的字节码。

#### 属性

- `className: String` - 正在转换的目标类 internal name
- `asmClassName: String` - 失败的 ASM 类名
- `cause: Throwable` - 原始失败原因

### AsmTransformer

`AsmTransformer` 是基于 ASM Tree API 的字节码转换器基类，用于实现自定义 classfile 读写与转换流程。

#### 方法

**公开方法：**

- `transform(className: String, classfileBuffer: ByteArray, source: ClassFileSource): ByteArray` - 转换类字节码；实现方应在无需改写时返回原始字节码
- `shouldTransform(className: String): Boolean` - 快速判断目标类是否需要转换；默认始终返回 `true`

**受保护工具方法：**

- `readClass(className: String, basicClass: ByteArray): ClassNode` - 使用 `ClassReader.EXPAND_FRAMES` 读取 classfile 字节码
- `readClassWithReader(className: String, basicClass: ByteArray)` - 读取 `ClassNode` 并返回同一次解析使用的 `ClassReader`
- `writeClass(classNode: ClassNode, source: ClassFileSource): ByteArray` - 将 `ClassNode` 写回字节码
- `writeClass(classNode: ClassNode, source: ClassFileSource, classReader: ClassReader? = null): ByteArray` - 写回字节码，并可复用同一次读取得到的 `ClassReader` 辅助 frame 计算
- `writeClass(classNode: ClassNode, hierarchy: ClassHierarchy, classReader: ClassReader?): ByteArray` - 与前面的参数验证共用同一个 classfile 类型解析上下文

写回时会使用 `ClassWriter.COMPUTE_FRAMES` 与 `SafeClassWriter` 解析公共父类。`ClassHierarchy` 实例由单次转换持有，不跨线程共享。

`ClassFileSource.fromLoader(loader)` 只读取资源，不调用 `loadClass`；`null` 表示 bootstrap，使用平台资源视图。
同一 loader 始终返回同一来源，并跨转换共享成功解析的类头（access、父类、接口），在 loader 生命周期内视为不变；
来源只弱引用 loader，不阻止其卸载。读取失败不缓存，正在改写的目标类仍以当前节点为准。需要看到资源字节变化时使用自定义来源，
其类头只在单个 `ClassHierarchy` 内缓存。
不会在传入 loader 缺少资源时偷偷改用系统 loader。离线调用方可用 `ClassFileSource { internalName -> bytes[internalName] }`
提供完整依赖。`ClassHierarchy(source, currentNode)` 统一处理接口、数组、公共父类和缺失资源，始终优先读取当前节点的继承关系。
`TargetClassContext` 的第四个参数现为该 `ClassHierarchy`，自定义转换器必须将其同时传给上下文和 `writeClass`。

`SafeClassMethodReader.readMethods(bytes)` 或 `readMethods(internalName, source)` 直接返回 ASM `MethodNode`，
旧 `Class<?>` 读取入口已移除，读取失败不再返回空列表。`ClassFileAnnotations(source).read(annotationNode)`
从注解 classfile 的 `AnnotationDefault` 补齐默认值，class literal 保留为 ASM `Type`，枚举保留为描述符和名称。

扫描、注册和 injector 均使用 classfile 元数据；公开工厂额外接收同一 `ClassHierarchy`，不隐式选择 handler loader。
`MixinClass.read(bytes, source)` 提供只读方法/字段列表和独立字节快照；`getAnnotation(MixinAnnotations.ASM_MIXIN)` 使用静态注解键。
反射 Method/Field 输入及 `DescriptionUtil` 已移除；`MixinClass.read(type)` 提供 Class 便捷读取。
升级见 [classfile API 迁移](#classfile-api-迁移)。

### AsmCore

`AsmCore` 是 ASM 改写入口门面，通过静态持有当前框架类定义中的 `AsmBootstrap` 实例，把 Java Agent 的 `ClassFileTransformer.transform` 复用为普通类加载流程可调用的工具方法。

#### 方法

**方法：**

- `transform(loader: ClassLoader?, className: String, classfileBuffer: ByteArray): ByteArray` - 对指定类字节码执行已注册的 ASM 改写，不提供重定义与保护域信息
- `transform(loader: ClassLoader?, className: String, classBeingRedefined: Class<*>?, protectionDomain: ProtectionDomain?, classfileBuffer: ByteArray): ByteArray` - 复用 agent transformer 执行改写，并保留 Java Agent 契约参数

当 agent 尚未初始化，或目标类无需改写时，`transform` 会直接返回原始 `classfileBuffer`。`className` 使用 JVM internal name，例如 `java/util/List`。

- `bindRegistry(loader: ClassLoader?, registry: MixinRegistry)` - 按目标 loader 对象身份绑定注册表，`null` 表示 bootstrap loader
- `unbindRegistry(loader: ClassLoader?)` - 解除该绑定，后续转换恢复默认全局规则

绑定只匹配当前 loader，不沿父链查找；空表也会覆盖默认规则。Mixin 的来源 loader 可以与目标不同。
替换或解除绑定只影响之后取得处理器的转换，在途调用可继续使用旧表。创建新的 `AsmBootstrap` 不重置绑定。
绑定不会安装 Agent，也不触发已加载类的重转换。绑定强引用 loader 和注册表，宿主应在结束加载工作后解绑；
解绑不清空可能被其他 loader 共用的注册表，也不关闭 loader。
宿主、插件与 Agent 必须共用同一份框架 API 类定义。child-first 插件应将 `kim.der.relaycn.asm` 包委派给
Agent 所在加载器；插件若另行定义框架副本，其静态注册表和绑定不会被另一份 Agent 看到。

### AsmBootstrap

`AsmBootstrap` 是 ASM Java Agent 启动入口，实现 `ClassFileTransformer`，用于挂载到 JVM 类加载链路中。
每次转换使用目标 loader 绑定的注册表；没有绑定时使用默认全局表。

发布产物 JAR Manifest 会声明：

- `Premain-Class: kim.der.relaycn.asm.agent.AsmBootstrap`
- `Agent-Class: kim.der.relaycn.asm.agent.AsmBootstrap`
- `Can-Redefine-Classes: true`
- `Can-Retransform-Classes: true`

Agent 安装后、目标类加载前，通过 `AsmRegistry` / `AsmScanner` 注册 Mixin；安装本身不会自动扫描业务 Mixin。未注册任何匹配目标时，`transform` 返回原始字节码。
同一份框架类定义只成功安装一次 transformer；重复 `-javaagent` 或后续 `agentmain` 不重复改写目标。
安装失败时允许重试。手动构造 `AsmBootstrap()` 只设置工具入口，不计为向 Instrumentation 安装。

#### 方法

**方法：**

- `transform(loader: ClassLoader?, className: String, classBeingRedefined: Class<*>?, protectionDomain: ProtectionDomain?, classfileBuffer: ByteArray): ByteArray` - 直接委托 `AsmProcessor.transform`，由处理器查询匹配规则；入口不另行调用 `shouldTransform`，没有改写生效时返回原始字节码
- `premain(agentArgs: String?, instrumentation: Instrumentation)` - `-javaagent` 启动入口；当前忽略 `agentArgs`，并通过 `addTransformer(..., canRetransform = true)` 安装 transformer
- `agentmain(agentArgs: String?, instrumentation: Instrumentation)` - 运行期 attach 入口；当前忽略 `agentArgs`，安装行为与 `premain` 相同
- `agentmain(instrumentation: Instrumentation)` - 旧的单参数安装入口，已标记 `@Deprecated`，请改用标准双参数入口
- `retransformLoaded(batchSize: Int = 50): RetransformResult` - 对已加载、可修改且在其 loader 当前所用注册表中有匹配的类分批 retransform；某批失败时逐个重试以定位失败类。Agent 未安装时抛出 `IllegalStateException`，`batchSize` 不大于 0 时抛出 `IllegalArgumentException`

`RetransformResult.retransformed` 是成功的类，`failures` 是失败类到原因的映射（包括匹配阶段与 retransform 阶段）。
增删字段或方法的 Mixin 在 retransform 中会失败，见各注解的结构修改限制。

当前实现只使用 `loader`、`className` 与 `classfileBuffer` 执行转换；`classBeingRedefined` 与 `protectionDomain` 仅保留 Java Agent 调用契约。

### Transformer

`Transformer` 是基于 ASM Tree API 的类节点转换接口，适合在框架外部扩展自定义 `ClassNode` 改写逻辑。

#### 方法

**方法：**

- `transform(classNode: ClassNode)` - 只接收待改写的类节点，不再携带旧版 Redirection 目标描述列表

实现方应直接修改传入的 `ClassNode`，调用方负责后续写回字节码。该接口不约束线程安全；如果实现类持有可变状态，需要由实现方或调用方避免并发复用同一实例。

### DefaultReturnValueProvider

`@ReplaceAllMethods` 替换方法和 `@WrapWithCondition` 跳过操作时，需要动态生成的引用默认值由此提供。
枚举及其常量子类返回 `null`。`CharSequence` 返回空字符串，其他可代理接口返回动态代理，代理的方法也使用相同的默认值规则。
JVM 禁止代理的接口（如密封接口）以及构造器因模块访问限制而无法调用的类返回 `null`。

#### 方法

**方法：**

- `defaultValue(type: Class<*>): Any?` - 根据返回类型生成默认值

它不作为普通扩展 API 暴露；旧版方法元信息值对象、监听器与重定向替换兼容层已移除。迁移说明见 [REDIRECTION_MIGRATION.md](REDIRECTION_MIGRATION.md)。

## 注解 API

### @AsmMixin

标记一个类为 ASM Mixin 类。

**参数：**

- `value: String = ""` - 单个目标类名（内部名称）
- `targets: Array<String> = []` - 多个目标类名数组
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
- `priority: Int = -1` - Mixin 应用优先级；数值越高越先应用，同 priority 保持注册顺序；-1 不允许方法叠加

**示例：**

```kotlin
@AsmMixin("com/example/TargetClass")
object MyMixin

@AsmMixin(value = "com/example/TargetClass", priority = 1500)
object EarlyMixin

@AsmMixin(targets = ["com/example/Class1", "com/example/Class2"])
object MultiTargetMixin
```

### @Group

把同一个 Mixin 类中的多个注入、修改或重定向处理器合并为一个组级命中数契约。

`@Group` 作用于处理器方法本身，不改变 Mixin 应用顺序；跨 Mixin 的顺序仍由 `@AsmMixin(priority = ...)`、
同优先级时的注册顺序决定。它适合多版本目标字节码适配：不同版本中只有某个候选常量、调用点或字段访问存在时，
单个处理器可以 0 命中，但整个分组必须满足最小命中数。

**参数：**

- `name: String` - 分组名称；同一个 Mixin 类内同名处理器共享命中数契约，不能为空白
- `min: Int = 1` - 分组最小命中数；实际总命中数不足时转换失败
- `max: Int = Int.MAX_VALUE` - 分组最大命中数；实际总命中数超过时转换失败
- `expect: Int = -1` - 分组期望命中数；非负且不一致时只输出警告，不阻断转换

同组处理器默认允许单个成员 0 命中；例如多版本候选中某个显式目标方法只存在于旧版本时，
当前版本缺失会按 0 命中参与组级累计。如果处理器自身显式设置 `require`、`allow` 或非默认 `expect`，
该处理器仍会先执行自身命中数校验。未使用 `@Group` 的处理器保持原有默认契约：普通处理器默认至少命中一次。
同一组内的 `min`、`max` 与 `expect` 必须保持一致，否则转换阶段会失败。
`name` 为空白、`min` / `max` 为负数、`min > max` 或 `expect < -1` 也会在转换阶段失败。

**示例：**

```kotlin
@AsmMixin("com/example/Config")
object VersionedConfigMixin {
    @Group(name = "configName", min = 1, max = 1)
    @ModifyConstant(method = "name()Ljava/lang/String;", constant = "modern-config")
    @JvmStatic
    fun modernName(original: String): String = "patched-config"

    @Group(name = "configName", min = 1, max = 1)
    @ModifyConstant(method = "name()Ljava/lang/String;", constant = "legacy-config")
    @JvmStatic
    fun legacyName(original: String): String = "patched-config"
}
```

### @AsmDelete

删除 Mixin 声明对应的目标方法或字段。

方法级标注按 handler 的 JVM 名称与描述符推断目标方法，字段级标注按字段名推断目标字段；也可以用 `value` 显式指定目标方法签名或字段名。目标不存在时转换失败。
类级标注不能删除整个 JVM 类，转换时会明确失败；构造器和类初始化器不能通过 `@AsmDelete` 删除。

成员删除在同一 Mixin 的最终转换阶段执行。位于独立声明的普通 Inject、Overwrite 或 Modify 类就地改写与删除命中同一成员时，最终以删除为准；`@AsmDelete` 与任何其他转换注解标在同一声明时会转换失败。`@WrapMethod`、`@Accessor`、`@Invoker` 或 `@Shadow` 与删除目标重叠时也会失败，避免留下孤立实现、桥接方法或明确的悬空引用。删除只移除成员声明，不会自动改写目标类中已有的成员引用，使用方必须确保剩余字节码不再依赖该成员。

`@AsmDelete` 会改变类结构，只适用于目标类初次定义前的加载转换或离线转换。JVM retransform/redefine 不允许删除已加载类的字段或方法，因此不能通过 Agent retransform 对已加载类执行成员删除。

**参数：**

- `value: String = ""` - 目标方法 JVM 签名或字段名；为空时按被标注成员推断

**示例：**

```kotlin
@AsmMixin("com/example/TargetClass")
object DeleteMixin {
    @AsmDelete("legacyEndpoint()V")
    @JvmStatic
    fun deleteLegacyEndpoint() {}

    @AsmDelete
    @JvmField
    val legacyField: String? = null
}
```

### @AddInterface

为目标类追加接口声明。

该注解只修改目标类的 `interfaces` 列表，不会自动生成接口方法实现。若新增接口包含抽象方法，需要目标类已有对应方法，或通过 `@Copy` / `@Overwrite` 等方式补齐实现。
接口名会去除首尾空白，空白接口名会在转换阶段失败；已存在的接口会被跳过，不会重复写入。

**参数：**

- `value: String = ""` - 单个接口名，可使用 JVM internal name 或 Java binary name
- `interfaces: Array<String> = []` - 多个接口名
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：**

```kotlin
@AsmMixin("com/example/TargetClass")
@AddInterface("java/io/Closeable")
object CloseableMixin

@AsmMixin("com/example/TargetClass")
@AddInterface(interfaces = ["java.lang.Runnable", "java/io/Serializable"])
object MultiInterfaceMixin
```

### @RemoveInterface

从目标类移除接口声明。

该注解只修改目标类的 `interfaces` 列表，不会删除目标类中已有的方法实现。接口名会去除首尾空白，空白接口名会在转换阶段失败；目标类未声明的接口会被跳过，不视为转换失败。

**参数：**

- `value: String = ""` - 单个接口名，可使用 JVM internal name 或 Java binary name
- `interfaces: Array<String> = []` - 多个接口名
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：**

```kotlin
@AsmMixin("com/example/TargetClass")
@RemoveInterface("java/lang/Runnable")
object RemoveRunnableMixin

@AsmMixin("com/example/TargetClass")
@RemoveInterface(interfaces = ["java.lang.Cloneable", "java/io/Serializable"])
object RemoveInterfacesMixin
```

### @AsmInject

在目标方法的指定位置注入代码。

**参数：**

- `method: String = ""` - 目标方法签名；为空时按 handler 名称、注入点和签名兼容规则推断唯一同名目标方法
- `target: InjectionPoint = InjectionPoint.HEAD` - 注入点位置
- `cancellable: Boolean = false` - 是否允许 handler 调用 `CallbackInfo.cancel()` 或通过 `CallbackInfo.setReturnValue(...)` 触发取消；当前 `HEAD`、`TAIL` 与普通 `INVOKE` / `INVOKE_ASSIGN` 的 `BEFORE` / `AFTER` 注入会据此生成提前返回分支
- `require: Int = 0` - 最小命中数；大于 0 时实际命中数必须不少于该值。默认仍要求至少命中 1 个注入点
- `at: At = At()` - 精确注入位置；普通 `INVOKE_STRING` 必须且只能通过一个 `at.args = ["ldc=value"]` 或 `["string=value"]` 过滤直接字符串常量实参；`ldc=` / `string=` 后的文本按字面量保留，前后空格也参与匹配；普通 `LOAD` / `STORE` 可通过 `at.args = ["index=N"]` 或 `["var=N"]` 按 JVM 局部变量槽位过滤，也可通过 `["name=localName"]` 按 LocalVariableTable 变量名过滤
- `ordinal: Int = -1` - 匹配点序号；`-1` 表示处理全部匹配点，`0` 及以上表示只处理第 N 个匹配点（当前对 `RETURN` / `INVOKE` / `INVOKE_ASSIGN` 与指令点注入生效）
- `slice: Slice = Slice()` - 注入点切片；当前普通 `INVOKE` / `INVOKE_ASSIGN`、`INVOKE_STRING`、`FIELD` / `FIELD_ASSIGN`、`LOAD` / `STORE`、`NEW`、`CAST` / `INSTANCEOF` / `JUMP` / `SWITCH` / `CONSTANT` / `ARRAY_LENGTH` / `THROW` 指令点注入支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小查找范围
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `expect: Int = 1` - 期望命中数；设置为非默认值时，不一致会输出警告但不阻断转换
- `inline: Boolean = false` - 是否内联代码；handler 内部普通 try/catch 会随内联字节码一起复制，异常范围只覆盖 handler 自身指令；直接成员引用的目标绑定规则见 [@AddField](#addfield) 与 [@Shadow](#shadow)，普通非内联回调仍使用 Mixin receiver

handler 首参可以是 `CallbackInfo`，非 `void` 目标方法也可以使用 `CallbackInfoReturnable<T>` 标注返回值类型。
普通 `@AsmInject`（`HEAD` / `TAIL` / `RETURN` 与多数指令点观察注入）的推荐参数顺序是：
可选 `CallbackInfo` → 可选目标类 `this` → 目标方法参数前缀 → 可选 `@Local`。
`CallbackInfo` 必须位于第一位；把它放在末尾会导致参数映射失败或拿到错误值。
普通 `HEAD` / `TAIL` / `RETURN` 注入以及 `INVOKE_STRING` / `FIELD` / `FIELD_ASSIGN` / `LOAD` / `STORE` / `NEW` / `CAST` / `INSTANCEOF` / `JUMP` / `SWITCH` / `CONSTANT` / `ARRAY_LENGTH` / `THROW`
指令点注入，可在回调参数后按顺序接收目标方法参数前缀；需要访问目标实例时，把兼容目标类类型放在 `CallbackInfo` 之后、原方法参数之前。
`INVOKE` 的 `Shift.BEFORE` / `Shift.AFTER` 注入和 `INVOKE_ASSIGN` 注入会先接收匹配调用的方法参数前缀，再继续接收目标方法参数前缀；
引用或数组调用参数、目标方法参数可用原值类型的父类、接口、`Any` 或 `Object` 接收，基础类型仍需精确匹配。
非内联 handler 还可用 [`@Argument`、`@This`、`@AllArguments`、`@Origin`、`@FieldValue`](#显式参数绑定) 任意排列目标方法的参数绑定；
这些参数不消耗未标注参数的顺序位置。调用点的 `@Argument` 始终选择外围目标方法形参。
实例调用 receiver 会被框架保存和恢复，但不会作为普通 handler 参数传入；`invokedynamic` 调用没有 receiver，handler 参数来自动态调用点描述符。
`@AsmInject(TAIL/RETURN)` handler 参数可显式标记 `@Local(name = "localName")`，用于只读观察局部变量。
普通指令点注入也可在 handler 参数上使用 `@Local`，按最终插入锚点判断局部变量作用域；`INVOKE` /
`INVOKE_ASSIGN` 使用调用点参数协议，不属于本地变量捕获入口；在这些 handler 上声明 `@Local` 会在转换时失败。
`@Local` 只读捕获当前注入锚点可见的 LocalVariableTable 局部变量，不会写回局部变量槽位；
缺少匹配局部变量、类型不兼容或名称不唯一时会在转换阶段失败。名称捕获依赖目标 class 保留调试变量表；
变量名不稳定但 LocalVariableTable 仍保留时，可用裸 `@Local` 按唯一精确类型捕获，
用 `@Local(ordinal = N)` 选择同类型变量，或用 `@Local(index = N)` 按槽位过滤。完全缺少
LocalVariableTable 时当前无法捕获普通局部变量。需要写回局部变量时应使用
`@ModifyVariable`、`@ModifyExpressionValue`、`@Redirect`、`@WrapOperation` 或 `@WrapWithCondition`。
`invokedynamic` 目标会按 bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配。普通 `INVOKE_ASSIGN` 默认在调用完成后插入；需要调用前插入时使用普通 `INVOKE`。`Shift.REPLACE` 对普通 `INVOKE` 按替换原调用处理，
handler 参数对应原调用参数，返回值需要与原调用返回类型兼容；普通 `INVOKE_STRING` 使用 `At.target` 匹配普通方法调用，并用唯一一个 `at.args = ["ldc=value"]` 或 `["string=value"]` 只匹配调用实参中的直接 `LDC String`，它不接收或替换该字符串，也不追踪局部变量、字符串拼接、方法返回值或 `invokedynamic`；对普通 `CONSTANT` 按替换原常量加载处理，handler 返回值需要与原常量类型兼容，且不接收原常量值。
除 `Shift.REPLACE` 这类替换原操作的注入外，普通 `HEAD` / `TAIL` / `RETURN`、`INVOKE` 的 `BEFORE` / `AFTER`、`INVOKE_ASSIGN`
以及普通非替换指令点注入的 handler 返回值不会参与目标方法结果，框架会在调用后丢弃该返回值以保持栈平衡。
省略 `method` 时，handler 名称必须与目标方法名一致，并且只能匹配到一个包含兼容注入点的同名目标方法；存在多个兼容重载时需要显式写出目标方法签名。

`inline = true` 时，handler 字节码实际访问的形参按序号与目标形参共享槽位，未访问的形参不参与重载筛选。
基本类型必须相同。只读引用允许向上转型，例如用 `CharSequence` 读取 `String`。赋值或自增要求两端声明类型相同，
写回会影响随后执行的代码。内联 `RETURN` 和 `TAIL` 读取选中出口的当前值，槽位被复用为不兼容类型时转换失败。
静态目标没有 `this`，普通实例 handler 内联到静态目标时不能访问自身。单例 handler 可通过公开静态同类型 `INSTANCE` 读取自身。

`TAIL` 只观察正常返回：普通注入匹配所有 RETURN，inline TAIL 保留首个 RETURN 的既有语义。
没有 RETURN 的纯抛错或无限循环方法为零命中，不再向末尾追加指令；默认命中数约束会在转换期报错。
旧代码若依赖末尾回退观察异常，应迁到 `EXCEPTION_EXIT`，用 `@Thrown` 接收逸出异常；
多版本可选规则可用显式 `method` 配合 `@Group(min = 0)`，保持 handler 命中数参数为默认值。

需要在 `HEAD`、`TAIL` 或普通 `INVOKE` / `INVOKE_ASSIGN` 的 `BEFORE` / `AFTER` 注入中提前返回时，必须设置 `cancellable = true`。未声明可取消的 `CallbackInfo` 调用 `cancel()` 会抛出
`IllegalStateException`，避免配置错误被静默忽略。对于非 `void` 目标方法，可取消回调调用 `setReturnValue(...)`
会同时标记取消，并提前返回该值。普通 `RETURN` 与非 `void` `TAIL` 注入会先把原始返回值预置到 `CallbackInfo`，handler 调用
`setReturnValue(null)` 时，引用类型返回值会被明确替换为 `null`，不会被当作未修改；`TAIL` handler 修改后的回调返回值会写回原返回点。
`CallbackInfoReturnable<T>` 继承自 `CallbackInfo`，可用于相同注入点，主要用于让 handler 签名直接表达返回值类型。

`@AsmInject` 会统计实际命中的注入点数量。默认至少需要 1 次命中；`require` 可提高最小命中数，`allow`
可限制最大命中数，违反时会在转换阶段失败。`expect` 用于调试期望值，设置为非默认值且与实际命中数不一致时只输出警告。

普通 `@AsmInject(target = InjectionPoint.INVOKE / INVOKE_ASSIGN / INVOKE_STRING)`、普通 `@AsmInject(target = InjectionPoint.FIELD / FIELD_ASSIGN)`、
普通 `@AsmInject(target = InjectionPoint.LOAD / STORE)` 与普通 `@AsmInject(target = InjectionPoint.NEW / CAST / INSTANCEOF / JUMP / SWITCH / CONSTANT / ARRAY_LENGTH / THROW)`
支持 `slice.from` / `slice.to` 为 `InjectionPoint.INVOKE`、`InjectionPoint.FIELD`、`InjectionPoint.FIELD_ASSIGN` 或 `InjectionPoint.CONSTANT` 的切片边界。框架只在起始边界之后、
结束边界之前查找目标调用、带直接字符串常量实参的目标调用、字段读写指令、局部变量读写指令、对象创建、类型转换、类型判断、跳转、switch、常量、裸数组长度或抛异常指令；边界本身不会作为候选注入点，`ordinal`
也会在切片内重新计数。指定的边界未命中时，切片按空范围处理，不会回退到全方法查找。

`INVOKE_STRING` / `FIELD` / `FIELD_ASSIGN` / `LOAD` / `STORE` / `NEW` / `CAST` / `INSTANCEOF` / `JUMP` / `SWITCH` / `CONSTANT` / `THROW` / `ARRAY_LENGTH` 属于指令点注入。它们默认会在匹配指令附近插入 handler，不会自动把调用字符串实参、栈顶字段值、待写入值、局部变量值、new 出来的对象、类型转换对象、类型判断结果、跳转条件栈值、switch selector、常量值、数组引用、数组长度或异常对象传给 handler。普通 `INVOKE_STRING` / `FIELD` / `FIELD_ASSIGN` / `LOAD` / `STORE` / `NEW` / `CAST` / `INSTANCEOF` / `JUMP` / `SWITCH` / `CONSTANT` / `THROW` / `ARRAY_LENGTH` 可用 `Slice` 缩小候选范围；除 `NEW` 外也可用 `At.by` 按真实字节码指令数向前或向后移动插入锚点，偏移会跳过 label、frame 与 line number 等伪指令；普通 `INVOKE_STRING` 只作为直接字符串常量实参观察 hook，`At.target` 必须指向普通方法调用，`At.args` 必须提供 `ldc=<string>` 或 `string=<string>`，不会匹配局部变量、字符串拼接、方法返回值或 `invokedynamic`；普通 `LOAD` / `STORE` 只作为观察 hook，可用 `at.args = ["index=N"]` 或 `["var=N"]` 只匹配指定 JVM 局部变量槽位，也可用 `["name=localName"]` 只匹配 LocalVariableTable 作用域内的同名变量；目标 class 缺少调试变量表时名称过滤不会命中，应改用槽位或 `ordinal`。普通 `ARRAY_LENGTH` 只观察裸 `ARRAYLENGTH` 指令，不使用 `At.target` 或 `At.args`；字段来源数组长度仍使用 `FIELD + at.args = ["array=length"]`，需要读取数组引用、长度值或改写长度结果时应使用 `@Redirect`、`@WrapOperation`、`@WrapWithCondition` 或 `@ModifyExpressionValue`。普通 `JUMP` 可省略 `At.target` 匹配所有跳转，或使用 `IFEQ`、`IF_ICMPGT`、数字操作码等只匹配指定跳转指令，但不会改变控制流；普通 `SWITCH` 匹配 `tableswitch` 与 `lookupswitch`，不支持 `At.target`，也不会改变 selector；普通 `CONSTANT` 可省略 `At.target` 匹配所有常量，或使用字符串、数字、`null`、类名、方法描述符等常量文本过滤；`Shift.REPLACE` 会用 handler 返回值替换匹配常量加载，`BEFORE` / `AFTER` 仍只观察常量位置；普通指令点的 `Shift.REPLACE` 只有 `CONSTANT` 会删除并替换匹配指令；`FIELD`、`FIELD_ASSIGN`、`LOAD`、`STORE`、`NEW`、`CAST`、`INSTANCEOF`、`JUMP`、`SWITCH`、`THROW` 与 `ARRAY_LENGTH` 仍只按观察插入处理；普通 `THROW` 可用 `At.target` 的类型 internal name 或 binary name 只匹配 `ATHROW` 前直接构造出的同类型异常，但仍不会把异常对象传给 handler；需要读取并写回变量值时使用 `@ModifyVariable`。普通 `INSTANCEOF` 只观察类型判断位置，不接收也不改写 boolean 结果；需要改写类型判断结果时使用 `@ModifyExpressionValue`，只需要按条件决定是否保留原判断结果时使用 `@WrapWithCondition(at = At(value = InjectionPoint.INSTANCEOF, target = "..."))`。普通 `THROW` 只观察抛异常位置；需要直接替换异常对象时使用 `@Redirect(THROW)`，需要保留原指令并改写异常对象时使用 `@ModifyExpressionValue(THROW)`，需要保留可调用原异常对象的操作句柄时使用 `@WrapOperation(THROW)`，只需要按条件决定是否保留原抛出时使用 `@WrapWithCondition(THROW)`。普通 `NEW` 不支持 `At.by` 和 `Shift.AFTER`；`Shift.REPLACE` 仍按匹配前观察插入处理，避免在未初始化对象仍位于栈顶时插入普通方法调用。

普通 `INVOKE_ASSIGN` 可在调用后观察位置；如果原调用必须执行但返回表达式只在条件满足时采纳，应使用 `@WrapWithCondition(at = At(value = InjectionPoint.INVOKE_ASSIGN, target = "..."))`。

普通 `CAST` 只观察类型转换位置；只需要按条件决定是否保留 `CHECKCAST` 转换结果时使用 `@WrapWithCondition(at = At(value = InjectionPoint.CAST, target = "..."))`。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

#### EXCEPTION_EXIT

`@AsmInject(target = InjectionPoint.EXCEPTION_EXIT)` 在异常真正逸出方法之前执行，覆盖显式 `throw`、
被调用方法抛出的异常和 JVM 隐式异常。原 catch/finally 先执行，已在方法内处理的异常和正常返回不触发回调。
`THROW` 只匹配 `ATHROW` 指令，两者的观察范围不同。

```kotlin
@AsmMixin("com/example/Service")
object FailureTrace {
    @JvmStatic
    @AsmInject(method = "run(JLjava/lang/String;)V", target = InjectionPoint.EXCEPTION_EXIT)
    fun failed(@Thrown failure: Throwable, @Argument(1) request: String, @AllArguments inputs: Array<Any?>) {
        println("request=$request inputs=${inputs.contentToString()} failure=$failure")
    }
}
```

回调结束后继续抛出同一个异常对象，handler 返回值被丢弃。`@Thrown` 参数必须能接收任意 `Throwable`，
不能声明为特定异常子类；可在 handler 内用 `is` 过滤。回调自身抛出的异常正常传播，不被自身再次捕获。
多个异常出口按 Mixin 应用顺序嵌套；后应用的出口也会观察到前一个回调抛出的异常。同一 Mixin 内按 classfile 方法声明顺序处理，编译器可能改变该顺序，不应依赖源码排列。

此注入点读取方法入口保存的形参和 `this`，不读取异常位置已经被覆盖或复用的参数槽。
保存只复制槽位值，引用指向的对象仍然共享。每个 handler 在每个目标方法上计作 1 次匹配，
`require` / `allow` / `expect` 仍然生效；这不是运行时抛出次数。

当前不支持构造方法、inline、cancellable、非默认 `At` / `Slice` / `ordinal`，也不支持 `@Local`。
不支持的组合会在转换阶段失败。抽象/native 方法没有可包裹的方法体，按未命中处理。
每个 Mixin 在 HEAD 等改写后添加自己的异常出口；后续 Mixin 按注册表的应用顺序处理：
路径匹配与精确匹配统一按 priority 从高到低，同优先级再按注册顺序。
后应用的 HEAD 位于先前出口的快照与保护区之前，其异常不会被先前出口观察，入口参数改写也会先于采样。
需要观察某个 HEAD 的失败时，应让异常出口所属 Mixin 在该 HEAD 所属 Mixin 之后应用。
后续插入的 inline handler 自身 catch 保持高于外围异常出口的优先级，已由该 catch 恢复的异常不通知出口。

内联 `RETURN` 和 `TAIL` 的 handler 含异常处理表时，框架会先暂存非 `void` 目标的返回值，再在 handler 正常完成或捕获异常后恢复。这个做法参考了 [Byte Buddy 1.18.8 的 Advice](https://github.com/raphw/byte-buddy/blob/byte-buddy-1.18.8/byte-buddy-dep/src/main/java/net/bytebuddy/asm/Advice.java#L12229-L12259)。每个插入点保留各自的 catch 类型注解。

内联 handler 的临时变量使用目标方法的空闲槽，避免覆盖其他 Mixin 通过 `@Local` 读取的值或 `EXCEPTION_EXIT` 保存的入口参数。handler 访问了目标签名中缺少的参数，或临时变量超出 JVM 局部变量槽上限时，转换会失败。

### @Overwrite

完全覆盖目标方法的实现。

`@Overwrite` 会复制 ASM 方法体到目标方法，并保留目标方法自己的签名。目标方法不存在、方法体无法提取，
或返回值/参数槽位无法适配时，转换会失败，不会静默跳过。
目标声明的 `MethodParameters`（参数名和修饰符）保持不变。异常处理和局部变量的类型注解随新方法体迁移。
复制体中的 `@AddField` / `@Shadow` 字段指令会绑定到目标字段，`@Shadow` / `@Copy` 方法调用也会绑定到目标方法。
别名解析与 `@Copy`、内联 `@AsmInject` 一致；字段初始化与 Kotlin 属性访问边界见 [@AddField](#addfield)。

当同一个 Mixin 同时使用 `@ReplaceAllMethods` 时，类级全方法替换会先执行，随后方法级 `@Overwrite`
可以定点覆盖某个关键方法。

**参数：**

- `method: String = ""` - 目标方法签名；为空时按 ASM handler 方法名与 JVM 描述符匹配目标方法
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @Unique

标记 Mixin 成员在复制到目标类时需要避免名称冲突。当前实现支持与 `@Copy` 方法配合使用。

当 `@Copy` 目标方法签名与目标类已有方法冲突时，未标记 `@Unique` 的复制方法会跳过并输出 warning；
标记 `@Unique` 后，框架会为复制方法生成唯一名称，访问级别设为 `private synthetic`，并保留静态性。
同一个 Mixin 中 `@Overwrite`、`@Copy` 与 inline `@AsmInject` 方法体里对该复制方法的调用会被同步改写到唯一名称。

当前 `@Unique` 不处理字段唯一化；`@AddField` 的同名字段仍按其类型与 static 兼容规则复用。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @ModifyArg

修改目标方法入口参数，或修改目标方法内匹配方法调用、构造器调用或 `invokedynamic` 调用的参数值。

**参数：**

- `method: String = ""` - 目标方法签名；可省略并按 handler 名称、参数类型和实际兼容调用点推断唯一兼容目标
- `index: Int = -1` - 参数索引（从 0 开始）；入口模式下为目标方法参数索引，负数表示按 handler 首参和返回类型推断唯一兼容参数；`INVOKE` 模式下为目标调用参数索引，负数同样表示按调用参数兼容性推断唯一参数
- `at: At = At()` - 注入位置；默认 `HEAD` 改写入口参数，`at.value = InjectionPoint.INVOKE` 时用 `at.target` 匹配目标方法调用、构造器调用或 `invokedynamic` 调用；`at.target` 为空则按 handler 签名推断兼容调用点；显式 `at.target` 可写 `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`，但必须包含方法描述符，缺失时会在转换阶段失败；可用唯一的 `at.args = ["ldc=value"]` 或 `["string=value"]` 只匹配调用参数直接来自该字符串常量的调用点
- `ordinal: Int = -1` - 调用点匹配序号；`-1` 表示修改全部匹配调用点，当前仅在 `INVOKE` 模式下生效
- `slice: Slice = Slice()` - 切片范围；当前 `INVOKE` 模式支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小查找范围
- `require: Int = 0` - 最小命中数；大于 0 时实际参数修改数必须不少于该值
- `expect: Int = 1` - 期望命中数；设置为非默认值时，不一致会输出警告但不阻断转换
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

`@ModifyArg` handler 的第一个参数必须接收被修改的原始参数值，并返回同类型的新值；当被修改参数或追加的目标方法参数是对象/数组类型时，对应 handler 参数可声明为原值类型的父类、接口、`Any` 或 `Object`，返回值则可为原参数类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型，框架会在 handler 调用后转换回原参数类型，基础类型仍需精确匹配。省略 `method` 时，框架会在目标类中查找与 handler 同名的方法：入口参数模式用 `index` 指向的目标参数类型、handler 首参、返回类型和后续目标方法参数前缀筛出唯一兼容目标；`index` 为负数时会在入口参数中推断唯一兼容参数，若多个参数都兼容则需要显式写出 `index`。调用点模式用实际兼容调用点筛出唯一兼容目标。多个兼容重载会在转换阶段失败，需显式写出 `method`。后续参数可按目标方法声明顺序接收目标方法参数前缀。调用点模式会在原调用执行前保存 receiver 与调用参数，改写 `index` 选中或推断出的调用参数后按原顺序恢复并继续执行原调用；省略 `at.target` 时，会用 `index` 指向或推断出的调用参数类型、handler 首参、返回类型和后续目标方法参数前缀筛选普通方法调用、构造器调用或 `invokedynamic` 调用，不兼容候选不计入 `ordinal` 或命中数。显式 `at.target` 可写 `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`；省略 owner 时只按方法名与描述符匹配，缺少方法描述符的显式目标会在转换阶段失败。`at.args` 可声明唯一的 `ldc=value` 或 `string=value`，只匹配调用参数直接来自该 `LDC String` 的候选；局部变量、字符串拼接、方法返回值和 receiver 来源不会命中，过滤后再计算 `ordinal` 与命中数。构造器调用使用 `<init>` 目标，只能修改构造器描述符内的参数，不暴露未初始化 receiver。`invokedynamic` 调用没有 receiver，目标按 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配，例如 `java/lang/invoke/StringConcatFactory.makeConcatWithConstants(Ljava/lang/String;I)Ljava/lang/String;`。handler 不会自动接收目标调用的其他参数；调用点 `index` 为负数时会在调用参数中推断唯一兼容参数，若多个调用参数都兼容则需要显式写出 `index`。可用 `ordinal` 只选择第 N 个匹配调用点，也可用 `slice.from` / `slice.to` 把候选调用点限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。

`@ModifyArg` 会统计实际写入参数修改逻辑的数量。入口参数模式最多命中 1 次；`INVOKE` 模式按匹配调用点数量计数。
显式设置 `require` / `allow` / 非默认 `expect` 时按实际参数修改数量校验契约，违反 `require` 或 `allow`
会在转换阶段失败，`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @ModifyArgs

修改目标方法内匹配方法调用、构造器调用或 `invokedynamic` 调用的整组参数。适合一个调用点需要同时改写多个参数的场景。

**参数：**

- `method: String = ""` - 目标方法签名；可省略并按 handler 名称、调用点、handler 签名和实际兼容调用点推断唯一兼容目标
- `at: At = At(value = InjectionPoint.INVOKE)` - 调用点定位；当前仅支持 `INVOKE`，可匹配普通方法调用、构造器调用或 `invokedynamic` 调用；`at.target` 为空时按兼容调用点推断；显式 `at.target` 可写 `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`，但必须包含方法描述符，缺失时会在转换阶段失败；可用唯一的 `at.args = ["ldc=value"]` 或 `["string=value"]` 只匹配调用参数直接来自该字符串常量的调用点
- `ordinal: Int = -1` - 调用点匹配序号；`-1` 表示修改全部匹配调用点，`0` 及以上表示只修改第 N 个匹配调用点
- `slice: Slice = Slice()` - 切片范围；当前支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小查找范围
- `require: Int = 0` - 要求的最小命中数；`0` 表示使用默认至少 1 次的显式契约语义
- `expect: Int = 1` - 期望命中数；非默认值不一致时输出警告
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

`@ModifyArgs` handler 的第一个参数必须是 `Args`，并返回 `Unit` / `void`。`Args` 按目标调用描述符的参数顺序保存参数，不包含实例方法 receiver；构造器调用使用 `<init>` 目标，`Args` 只包含构造器参数，不包含未初始化 receiver；`invokedynamic` 调用没有 receiver，目标按 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配，例如 `java/lang/invoke/StringConcatFactory.makeConcatWithConstants(Ljava/lang/String;I)Ljava/lang/String;`。可用 `args.get<T>(index)` 或 `args[index]` 读取参数，用 `args.set(index, value)` 或 `args[index] = value` 写回兼容类型的新值；Kotlin handler 也可用 `args.size` 读取参数数量，通过 `for (value in args)` 遍历当前参数，或使用 `joinToString` / `map` 等 `Iterable` 扩展。省略 `method` 时，框架会在目标类中查找与 handler 同名的方法，并用 `at.target` 调用点、handler `Args` 首参、`Unit` 返回类型、后续目标方法参数前缀和实际兼容调用点筛出唯一兼容目标；多个兼容重载会在转换阶段失败，需显式写出 `method`。省略 `at.target` 时，框架会扫描普通方法调用、构造器调用或 `invokedynamic` 调用；若同一目标方法内存在多个兼容候选，应使用 `ordinal`、`slice`、`require` / `allow`、直接字符串实参过滤或显式 `at.target` 收窄。显式 `at.target` 可写 `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`；省略 owner 时只按方法名与描述符匹配，缺少方法描述符的显式目标会在转换阶段失败。`at.args` 可声明唯一的 `ldc=value` 或 `string=value`，只匹配调用参数直接来自该 `LDC String` 的候选；局部变量、字符串拼接、方法返回值和 receiver 来源不会命中，过滤后再计算 `ordinal` 与命中数。handler 后续参数可按目标方法声明顺序接收目标方法参数前缀；对象或数组参数可声明为原值类型的父类、接口、`Any` 或 `Object`。可用 `ordinal` 只选择第 N 个匹配调用点，也可用 `slice.from` / `slice.to` 把候选调用点限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。

`@ModifyArgs` 会统计实际写入参数组修改逻辑的调用点数量。显式设置 `require` / `allow` / 非默认 `expect`
时按实际参数组修改数量校验契约，违反 `require` 或 `allow` 会在转换阶段失败，`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @ModifyReceiver

修改目标方法内匹配实例方法调用、实例字段读取或实例字段写入的 receiver。适合保留原参数、字段值和原操作逻辑，只把操作对象替换为另一个兼容对象的场景。

**参数：**

- `method: String = ""` - 目标方法签名；可省略并按 handler 名称、receiver 操作点、handler 签名和实际兼容候选推断唯一兼容目标
- `at: At = At(value = InjectionPoint.INVOKE)` - 调用点定位；当前支持 `INVOKE`、`FIELD` 与 `FIELD_ASSIGN`
- `ordinal: Int = -1` - 匹配点序号；`-1` 表示修改全部匹配点，`0` 及以上表示只修改第 N 个匹配点
- `slice: Slice = Slice()` - 切片范围；当前 `INVOKE`、`FIELD` 与 `FIELD_ASSIGN` 模式支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小查找范围
- `require: Int = 0` - 最小命中数；大于 0 时实际 receiver 修改数必须不少于该值
- `expect: Int = 1` - 期望命中数；设置为非默认值时，不一致会输出警告但不阻断转换
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

`@ModifyReceiver` handler 的第一个参数必须接收原 receiver；对象或数组 receiver 可用原 receiver 类型的父类、接口、`Any` 或 `Object` 接收，并返回兼容的新 receiver。省略 `method` 时，框架会在目标类中查找与 handler 同名的方法，并用 receiver 操作点、实际可兼容候选、handler 首参、返回类型和后续目标方法参数前缀筛出唯一兼容目标；`At.target` 为空的 `INVOKE`、`FIELD` 或 `FIELD_ASSIGN` 同样会按候选兼容性参与方法推断。多个兼容重载会在转换阶段失败，需显式写出 `method`。后续参数可按目标方法声明顺序接收目标方法参数前缀。返回值对基础类型仍需精确匹配，对象或数组类型可返回可赋值给原 receiver 类型的子类型，也可用 `Any` / `Object` 作为泛型引用返回类型，框架会在 handler 调用后转换回 receiver 类型。`INVOKE` 模式只支持实例方法调用，不支持 `INVOKESTATIC` 或构造器调用；省略 `At.target` 时，框架会按 handler 首参与返回类型筛选兼容的实例调用 receiver，静态调用、构造器调用和 handler 不兼容的实例调用不计入 `ordinal` 或命中数；原调用参数会按原顺序恢复并继续传给目标调用。`INVOKE` 可在 `at.args` 中声明唯一的 `ldc=<string>` 或 `string=<string>` 直接字符串实参过滤；该过滤只检查调用参数直接 `LDC String` 来源，不匹配 receiver、局部变量、拼接字符串、方法返回值或 bootstrap 常量，过滤后再计算 `ordinal` 与命中数。`FIELD` 模式只支持 `GETFIELD`；省略 `At.target` 时，框架会按 handler 首参与返回类型筛选兼容的实例字段读取 receiver，`GETSTATIC` 和 handler 不兼容的字段读取不计入 `ordinal` 或命中数；字段读取不会把字段值传给 handler，字段读取模式携带 `at.args` 会在转换阶段失败。`FIELD_ASSIGN` 模式只支持 `PUTFIELD`；省略 `At.target` 时，框架会按 handler 首参与返回类型筛选兼容的实例字段写入 receiver，`PUTSTATIC` 和 handler 不兼容的字段写入不计入 `ordinal` 或命中数；字段写入会保留原待写入值并写入新的 receiver，字段写入模式携带 `at.args` 会在转换阶段失败。`INVOKE`、`FIELD` 与 `FIELD_ASSIGN` 模式均可用 `slice.from` / `slice.to` 把候选 receiver 改写限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间，边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。

显式 `FIELD` / `FIELD_ASSIGN` 字段目标可写 `owner.field:desc`、`field:desc` 或 `field`，字段名必填；只有省略整个 `At.target` 才进入兼容候选推断。

`@ModifyReceiver` 会统计实际写入 receiver 修改逻辑的操作点数量。未设置 `ordinal` 时，`INVOKE`、`FIELD` 与 `FIELD_ASSIGN` 会按实际改写的 receiver 数量计数；省略 `INVOKE` 调用目标、`FIELD` 字段目标或 `FIELD_ASSIGN` 字段目标时，不兼容候选不计入数量；设置 `ordinal` 时最多命中对应序号的 1 个 receiver。显式设置 `require` / `allow` / 非默认 `expect` 时按实际 receiver 修改数量校验契约，违反 `require` 或 `allow` 会在转换阶段失败，`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @WrapOperation

包裹目标方法内匹配的方法调用、`invokedynamic` 调用、构造器调用、字段读取、字段写入、数组元素读写、数组长度读取、类型转换、类型判断、局部变量读取或待写入值、条件跳转、switch selector、常量读取或即将抛出的异常，并把原操作替换为 handler 调用。适合需要保留“可调用原操作”能力，同时按条件跳过、改写参数、改写返回值、改写局部读取值或待写入值、改写分支、改写 switch 分派、替换异常或多次调用原操作的场景。

**参数：**

- `method: String = ""` - 目标方法签名；为空时按 handler 名称、操作点和 `Operation` 签名兼容规则推断唯一同名目标方法
- `at: At = At(value = InjectionPoint.INVOKE)` - 操作点定位；当前支持 `INVOKE`、`FIELD`、`FIELD_ASSIGN`、`NEW`、`CAST`、`INSTANCEOF`、`ARRAY_LENGTH`、`LOAD`、`STORE`、`JUMP`、`SWITCH`、`CONSTANT` 与 `THROW`
- `ordinal: Int = -1` - 操作点匹配序号；`-1` 表示包裹全部匹配操作点，`0` 及以上表示只包裹第 N 个匹配操作点
- `slice: Slice = Slice()` - 切片范围；当前 `INVOKE`、`FIELD`、`FIELD_ASSIGN`、`NEW`、`CAST`、`INSTANCEOF`、`ARRAY_LENGTH`、`LOAD`、`STORE`、`JUMP`、`SWITCH`、`CONSTANT` 与 `THROW` 模式支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小查找范围
- `require: Int = 0` - 最小命中数；大于 0 时实际操作包裹数必须不少于该值
- `expect: Int = 1` - 期望命中数；设置为非默认值时，不一致会输出警告但不阻断转换
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

`INVOKE` 模式的 handler 会先接收原调用栈参数：实例调用先接收 receiver，再接收原调用参数；静态调用只接收原调用参数。下一参数必须是 `Operation<R>`，其中 `R` 为原调用返回类型；handler 可通过 `operation.call(...)` 执行原始调用，也可以跳过或多次调用。handler 后续参数可按目标方法声明顺序接收目标方法参数前缀；handler 参数接收引用或数组栈值、目标方法参数时，可声明为原值类型的父类、接口、`Any` 或 `Object`。返回类型必须兼容原调用返回类型；基础类型需精确匹配，引用或数组返回值可为原返回类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型；原调用为 `void` 时 handler 必须返回 `Unit` / `void`。省略 `At.target` 时，框架会按 handler 栈参数、`Operation` 位置与返回类型筛选兼容的普通调用、`invokedynamic` 调用或构造器调用，不兼容候选不计入 `ordinal` 或命中数。`at.args` 可声明唯一的 `ldc=<string>` 或 `string=<string>`，只匹配调用参数直接来自该 `LDC String` 的候选；receiver、局部变量、拼接字符串、方法返回值和 bootstrap 常量来源不会命中，过滤后再计算 `ordinal` 与命中数。可用 `ordinal` 只选择第 N 个匹配调用点，也可用 `slice.from` / `slice.to` 把候选操作点限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。

省略 `method` 时，handler 名称必须与目标方法名一致，并且只能匹配到一个包含兼容操作点的同名目标方法；存在多个兼容重载时需要显式写出目标方法签名。

当 `INVOKE` 的 `At.target` 指向 `<init>` 构造器，或 `NEW` 的 `At.target` 指向构造类型时，`@WrapOperation` 会替换常见 `NEW/DUP/args/INVOKESPECIAL` 构造表达式。`NEW` 目标可写 internal name 或 binary name，例如 `java/lang/StringBuilder` 或 `java.lang.StringBuilder`；若需要限定构造器描述符，继续使用 `INVOKE + <init>` 形式。handler 先接收构造器参数，不接收未初始化 receiver；下一参数必须是 `Operation<T>`，其中 `T` 为构造器 owner 类型；handler 返回类型必须兼容 owner 类型。`operation.call(...)` 只传构造器参数，并通过原构造器创建对象。

`FIELD` 模式匹配 `GETFIELD` / `GETSTATIC` 字段读取。`GETFIELD` handler 先接收字段 owner，再接收 `Operation<R>`；`GETSTATIC` handler 直接接收 `Operation<R>`。后续参数可按目标方法声明顺序接收目标方法参数前缀，handler 返回类型必须兼容字段类型。省略 `At.target` 时，框架会按 handler 字段 owner 参数、`Operation` 位置与返回类型筛选兼容的字段读取，不兼容字段读取不计入 `ordinal` 或命中数。可用 `slice.from` / `slice.to` 把候选字段读取限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间，边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。

`FIELD_ASSIGN` 模式匹配 `PUTFIELD` / `PUTSTATIC` 字段写入。`PUTFIELD` handler 先接收字段 owner，再接收待写入值与 `Operation<Unit>`；`PUTSTATIC` handler 接收待写入值与 `Operation<Unit>`。handler 必须返回 `Unit` / `void`，后续参数可按目标方法声明顺序接收目标方法参数前缀。省略 `At.target` 时，框架会按 handler 字段 owner 参数、待写入值、`Operation` 位置与返回类型筛选兼容的字段写入，不兼容字段写入不计入 `ordinal` 或命中数。可用 `slice.from` / `slice.to` 把候选字段写入限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间，边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。

显式 `FIELD` / `FIELD_ASSIGN` 字段目标可写 `owner.field:desc`、`field:desc` 或 `field`，字段名必填；只有省略整个 `At.target` 才进入兼容候选推断。

数组元素读取使用 `FIELD + at.args = ["array=get"]`，`At.target` 指向产生数组引用的数组字段。
handler 先接收数组引用、`Int` 索引与 `Operation<R>`，返回类型必须兼容数组元素类型。
数组元素写入使用 `FIELD_ASSIGN + at.args = ["array=set"]`，handler 先接收数组引用、`Int` 索引、
待写入元素值与 `Operation<Unit>`，并必须返回 `Unit` / `void`。字段来源的数组长度读取使用 `FIELD + at.args = ["array=length"]`，
handler 先接收数组引用与 `Operation<Int>`，返回类型必须为 `Int`。非字段来源的裸 `ARRAYLENGTH` 使用 `ARRAY_LENGTH`，
不使用 `At.target` 或 `At.args`；字段来源数组长度继续使用 `FIELD + at.args = ["array=length"]`。
handler 首参按 `Any` / `Object` 接收实际数组引用，再接收 `Operation<Int>`，
`operation.call(array)` 返回原始长度。字段数组访问当前匹配简单数组字段访问形态，
即数组引用来自最近的目标 `GETFIELD` / `GETSTATIC`。数组读取、数组长度与数组写入也可用 `slice.from` / `slice.to`
把候选数组访问或裸 `ARRAYLENGTH` 限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`LOAD` 模式匹配 `xLOAD` 局部变量读取表达式，不使用 `At.target`；可通过 `at.args = ["index=N"]`、`["var=N"]`
或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤。handler 先接收 `xLOAD` 读取出的栈顶表达式值，再接收 `Operation<T>`；
`operation.call(original)` 返回传入的原读取值。handler 返回值只替换这一次读取结果，不写回局部变量槽位。省略局部变量过滤时，
框架会按 handler 读取值参数与返回类型筛选兼容的读取点，不兼容 `LOAD` 候选不计入 `ordinal` 或命中数。
`LOAD` 也可用 `slice.from` / `slice.to` 把候选读取限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`STORE` 模式匹配 `xSTORE` 消费前的局部变量待写入表达式，不使用 `At.target`；可通过
`at.args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤。handler 先接收待写入栈顶值，再接收
`Operation<T>`；`operation.call(original)` 返回传入的待写入值。handler 返回值交给原 `xSTORE` 继续写入槽位。省略局部变量过滤时，
框架会按 handler 待写入值参数与返回类型筛选兼容的写入点，不兼容 `STORE` 候选不计入 `ordinal` 或命中数。
`STORE` 也可用 `slice.from` / `slice.to` 把候选写入限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。名称过滤依赖目标 class 保留调试变量表，缺失时不会命中，应改用槽位或 `ordinal`。

`Operation.call` 的参数形态与原操作栈参数一致：实例调用传入 receiver 与原方法参数，静态调用和 `invokedynamic` 调用只传入原调用参数；
构造器调用只传入构造器参数；
`GETFIELD` 读取传入字段 owner，`GETSTATIC` 读取不传参数；`PUTFIELD` 写入传入字段 owner 与新字段值，
`PUTSTATIC` 写入只传入新字段值；数组读取传入数组引用与 `Int` 索引，数组写入传入数组引用、`Int`
索引与新元素值，数组长度读取只传入数组引用；局部变量读取和待写入值都传入原值并返回该传入值；类型转换与类型判断传入待处理值；条件跳转传入原始分支结果 `Boolean`；switch selector 传入原始 `Int` selector；常量读取不传参数；抛异常操作传入即将抛出的 `Throwable` 并返回原异常对象。当前实现支持 `INVOKE` 普通方法调用、`invokedynamic` 调用和构造器调用、`NEW` 构造表达式、`FIELD` 字段读取、`FIELD_ASSIGN` 字段写入、简单数组元素读写、长度读取、`LOAD` 局部变量读取、`STORE` 局部变量待写入值、`CAST` 类型转换、`INSTANCEOF` 类型判断、`JUMP` 条件跳转、`SWITCH` selector、`CONSTANT` 常量读取与 `THROW` 抛异常操作。`invokedynamic` 目标按 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配，例如 `java/lang/invoke/StringConcatFactory.makeConcatWithConstants(Ljava/lang/String;I)Ljava/lang/String;`。

`CAST` 模式匹配 `CHECKCAST` 类型转换。handler 先接收原待转换对象，再接收 `Operation<T>`，其中 `T` 为目标类型；后续参数可按目标方法声明顺序接收目标方法参数前缀，handler 返回类型必须兼容目标类型。`operation.call(value)` 会执行原始 `CHECKCAST` 语义，传入不兼容对象时仍会抛出 `ClassCastException`。省略 `at.target` 时会遍历所有 `CHECKCAST`，并按 handler 返回类型筛选兼容目标；不兼容的转换目标不会计入 `ordinal` 或命中数。可用 `slice.from` / `slice.to` 把候选类型转换限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`INSTANCEOF` 模式匹配类型判断。handler 先接收原被判断对象，再接收 `Operation<Boolean>`；后续参数可按目标方法声明顺序接收目标方法参数前缀，handler 必须返回 `Boolean`。`operation.call(value)` 会执行原始 `INSTANCEOF` 语义，`null` 返回 `false`。省略 `at.target` 时会遍历所有 `INSTANCEOF` 判断，并按实际包裹的类型判断计入 `ordinal` 和命中数。可用 `slice.from` / `slice.to` 把候选类型判断限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`JUMP` 模式匹配条件跳转。handler 先接收原始分支结果 `Boolean`，再接收 `Operation<Boolean>`；后续参数可按目标方法声明顺序接收目标方法参数前缀，handler 必须返回 `Boolean`。`operation.call(original)` 会返回原始分支结果。`At.target` 可写条件跳转操作码名或数字；省略 `at.target` 时会匹配切片内全部条件跳转，`GOTO` 与 `JSR` 不支持包裹。可用 `slice.from` / `slice.to` 把候选条件跳转限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`SWITCH` 模式匹配 `tableswitch` / `lookupswitch` 消费前的 selector。handler 先接收原始 `Int` selector，再接收 `Operation<Int>`；后续参数可按目标方法声明顺序接收目标方法参数前缀，handler 必须返回 `Int`。`operation.call(selector)` 会返回原始 selector。`SWITCH` 不支持 `At.target`，可用 `slice.from` / `slice.to` 把候选 switch 限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`CONSTANT` 模式匹配 `LDC`、`ACONST_NULL`、短数值常量、`BIPUSH` 与 `SIPUSH`。handler 先接收原始常量值，再接收 `Operation<T>`；后续参数可按目标方法声明顺序接收目标方法参数前缀，handler 返回类型必须兼容常量类型。handler 首参与 `operation.call()` 共用同一次加载的值，后续 Mixin 只会看到一条原常量加载指令。同一次转换内，常量匹配和切片边界会跳过框架为 `Operation` 生成的类型、操作名、字段信息等内部参数，也会跳过参数容器的长度和下标、回调初值、条件包裹的默认值和跳转标志。该标记不会写入 class 文件。`At.target` 为常量文本；类字面量可写 internal name 或 binary name，方法类型常量写 JVM 方法描述符。框架按 handler 签名筛选兼容常量，不兼容常量不计入 `ordinal` 或命中数。可用 `slice.from` / `slice.to` 把候选常量限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`THROW` 模式匹配 `ATHROW` 前即将抛出的异常对象。handler 先接收 `Throwable`，再接收 `Operation<Throwable>`；后续参数可按目标方法声明顺序接收目标方法参数前缀，handler 可返回 `Throwable` 或具体异常子类。`operation.call(throwable)` 会返回原异常对象。`At.target` 可写异常类型 internal name 或 binary name，只匹配 `ATHROW` 前一条真实指令为同类型 `<init>` 的直接构造异常；省略 `at.target` 时会按 handler 签名筛选兼容抛异常候选。可用 `slice.from` / `slice.to` 把候选抛异常点限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`@WrapOperation` 会统计实际替换为 handler 调用的操作点数量。未设置 `ordinal` 时，方法调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素读写、数组长度读取、类型转换、类型判断、局部变量读取、局部变量待写入值、条件跳转、switch selector、常量读取与抛异常操作均按实际包裹数量计数；省略 `INVOKE` 调用目标、`FIELD` 字段目标、`FIELD_ASSIGN` 字段目标、`CAST` 类型目标、`LOAD` 或 `STORE` 槽位过滤、`JUMP` 跳转目标、`CONSTANT` 常量目标或 `THROW` 异常类型目标时，不兼容候选不计入数量；设置 `ordinal` 时最多命中对应序号的 1 个操作点。显式设置 `require` / `allow` / 非默认 `expect` 时按实际操作包裹数量校验契约，违反 `require` 或 `allow` 会在转换阶段失败，`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @WrapMethod

把整个目标方法体替换为 handler 调用。适合在保留原方法可调用能力的同时，统一改写入参、跳过原方法、重复调用原方法或包裹返回值。

**参数：**

- `method: String = ""` - 目标方法签名
- `require: Int = 0` - 最小命中数；大于 0 时实际整方法包裹数必须不少于该值
- `expect: Int = 1` - 期望命中数；设置为非默认值时，不一致会输出警告但不阻断转换
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

handler 参数必须先按目标方法声明顺序接收原方法参数；当原方法参数是对象/数组类型时，对应 handler
参数可声明为该参数类型的父类、接口、`Any` 或 `Object`，基础类型仍需精确匹配。下一参数必须是 `Operation<R>`，其中 `R`
为目标方法返回类型。handler 返回类型必须兼容目标方法返回类型；目标方法为 `void` 时 handler
必须返回 `Unit` / `void`。实例目标方法不会把 `this` 作为 handler 参数传入，框架会把当前 receiver
绑定到 `Operation` 内部；因此静态目标方法和实例目标方法调用 `operation.call(...)` 时都只传目标方法参数。
`method` 为空时，框架会先按 handler 名称与精确描述符推断目标方法；若 handler 使用父类型参数或 `Any` / `Object`
泛型引用返回导致精确描述符不一致，会继续按参数与返回类型兼容规则匹配唯一同名目标方法。存在多个兼容重载时需要显式填写 `method`。

转换时，框架会把原方法体迁移到 `private synthetic` 方法，再用原方法名与原描述符生成 wrapper。
wrapper 会保留原目标方法的 `static`、`final`、`synchronized`、`strictfp` 与 `varargs` 等 JVM
方法契约；迁移后的原方法仅作为 `Operation` 调用目标，不额外暴露公共 API。`@WrapMethod`
不支持构造器 `<init>`、类初始化器 `<clinit>`、abstract 方法或 native 方法。

`@WrapMethod` 会按被包裹的目标方法数量计数；单个精确方法签名通常命中 1 次。显式设置 `require` /
`allow` / 非默认 `expect` 时按实际整方法包裹数量校验契约，违反 `require` 或 `allow` 会在转换阶段失败，
`expect` 不一致只输出警告。带 `@Group` 的显式 `method` 多版本候选在当前版本缺失时按 0 命中参与组级累计；
未分组的显式目标缺失仍会直接失败。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @WrapWithCondition

在目标方法内匹配普通方法调用、`invokedynamic` 调用、调用返回值、字段读取、字段写入、简单数组元素读取、
数组元素写入、数组长度读取、对象构造结果、局部变量读取或写入、类型转换、类型判断、常量加载、条件跳转、switch selector 或即将抛出的异常，
并用 boolean handler 决定是否执行原操作、保留表达式结果、沿用原分支或继续原抛出。适合按条件跳过日志、通知、字段读取结果、
字段写入、数组读取结果、数组写入、数组长度结果、调用返回值、构造表达式结果、局部状态读取/写入、类型转换结果、类型判断结果、常量表达式值使用、广播等副作用，
也适合只在特定上下文下抑制原分支跳转、switch 分派或异常抛出。

**参数：**

- `method: String = ""` - 目标方法签名；为空时按 handler 名称、条件包裹操作点和签名兼容规则推断唯一同名目标方法
- `at: At = At(value = InjectionPoint.INVOKE)` - 调用点定位；当前支持 `INVOKE`、`INVOKE_ASSIGN`、`FIELD`、`FIELD_ASSIGN`、`LOAD`、`STORE`、`NEW`、`CAST`、`INSTANCEOF`、`ARRAY_LENGTH`、`CONSTANT`、`JUMP`、`SWITCH` 与 `THROW`
- `ordinal: Int = -1` - 匹配点序号；`-1` 表示包裹全部匹配点，`0` 及以上表示只包裹第 N 个匹配点
- `slice: Slice = Slice()` - 切片范围；当前 `INVOKE`、`INVOKE_ASSIGN`、`FIELD`、`FIELD_ASSIGN`、`LOAD`、`STORE`、`NEW`、`CAST`、`INSTANCEOF`、`ARRAY_LENGTH`、`CONSTANT`、`JUMP`、`SWITCH` 与 `THROW` 模式支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小查找范围
- `require: Int = 0` - 最小命中数；大于 0 时实际条件包裹数必须不少于该值
- `expect: Int = 1` - 期望命中数；设置为非默认值时，不一致会输出警告但不阻断转换
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

`@WrapWithCondition` handler 必须返回 `Boolean`。返回 `true` 时恢复原 receiver/参数、字段读取值、字段写入值、
数组读取值、数组写入栈参数、数组长度值、调用返回值、构造完成后的引用、局部变量读取值、局部变量待写入值、类型转换后的引用、类型判断结果、常量值、
原条件跳转分支结果、switch selector 或原异常对象并继续执行或保留原语义；返回 `false` 时，`INVOKE`、`FIELD_ASSIGN`、`STORE`、`JUMP` 与 `THROW`
等前置控制点会跳过原调用、写入、跳转或抛出，`INVOKE_ASSIGN`、字段读取、数组元素读取、数组长度读取、局部变量读取、类型判断、常量加载和 switch selector
等表达式结果会留下对应类型的默认值；对象构造结果和类型转换会留下 `null`。
handler 的引用类型参数可声明为精确类型、可赋值父类型或 `Any` / `Object`；原始类型参数仍必须按 JVM 栈类型匹配。

`INVOKE` 模式支持普通方法调用和 `invokedynamic` 调用。实例调用 handler 先接收 receiver，再接收原调用参数；静态调用 handler 只接收原调用参数；`invokedynamic` 调用没有 receiver，handler 先接收动态调用点描述符中的参数。动态调用目标按 bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配。省略 `At.target` 时，框架会按 handler 参数和 boolean 返回类型筛选兼容的普通调用或 `invokedynamic` 调用；构造器和 handler 不兼容的调用不计入 `ordinal` 或命中数。`at.args` 可声明唯一的 `ldc=<string>` 或 `string=<string>`，只匹配调用参数直接来自该 `LDC String` 的候选；receiver、局部变量、拼接字符串、方法返回值和 bootstrap 常量来源不会命中，过滤后再计算 `ordinal` 与命中数。后续参数可按目标方法声明顺序接收目标方法参数前缀。构造器 `<init>` 虽然返回 `void`，但会消费未初始化对象，不能用 `INVOKE` 条件跳过；显式命中构造器目标会在转换阶段失败。如需按构造完成后的对象决定是否保留表达式，应使用 `NEW`；如需替换或多次调用构造过程，应使用 `@Redirect` 或 `@WrapOperation`。
可用 `ordinal` 只选择第 N 个匹配调用点，也可用 `slice.from` / `slice.to` 把候选调用限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。

`INVOKE_ASSIGN` 模式匹配普通方法调用或 `invokedynamic` 调用完成后的非 `void` 返回值。它不会跳过原调用，适合“调用副作用必须保留，但返回表达式只在条件满足时采纳”的场景。handler 先接收调用返回值，后续可继续接收目标方法参数前缀；返回 `true` 时保留原返回值，返回 `false` 时用返回类型默认值替换本次返回表达式。显式命中 `void` 调用会在转换阶段失败；省略 `At.target` 时会按 handler 首参和 `Boolean` 返回类型筛选兼容调用返回值，`void` 或不兼容候选不计入 `ordinal` 或命中数。`at.args` 可声明唯一的 `ldc=<string>` 或 `string=<string>`，只匹配调用参数直接来自该 `LDC String` 的候选，过滤后再计算 `ordinal` 与命中数。`INVOKE_ASSIGN` 模式同样可用 `slice.from` / `slice.to` 把候选调用返回值限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

省略 `method` 时，handler 名称必须与目标方法名一致，并且只能匹配到一个包含兼容条件包裹操作点的同名目标方法；存在多个兼容重载时需要显式写出目标方法签名。

`FIELD` 模式默认匹配 `GETFIELD` / `GETSTATIC`。字段目标格式支持 `owner.field:desc`、`field:desc` 与 `field`。
handler 先接收已经读取出的字段值，不接收 `GETFIELD` receiver；后续参数同样可按目标方法声明顺序接收目标方法参数前缀。
返回 `true` 时保留本次原字段值，返回 `false` 时把本次读取结果替换为字段类型默认值。
省略 `At.target` 时，框架会按 handler 首参类型和 `Boolean` 返回类型筛选兼容字段读取，
不兼容字段读取不计入 `ordinal` 或命中数。`FIELD` 模式同样可用 `slice.from` / `slice.to`
把候选字段读取限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`FIELD_ASSIGN` 模式默认匹配 `PUTFIELD` / `PUTSTATIC`。字段目标格式支持 `owner.field:desc`、`field:desc` 与 `field`。实例字段写入 handler 先接收字段 owner，再接收待写入值；静态字段写入 handler 接收待写入值；后续参数同样可按目标方法声明顺序接收目标方法参数前缀。省略 `At.target` 时，框架会按 handler 字段 owner 参数、待写入值和 boolean 返回类型筛选兼容的字段写入，不兼容字段写入不计入 `ordinal` 或命中数。

显式 `FIELD` / `FIELD_ASSIGN` 字段目标可写 `owner.field:desc`、`field:desc` 或 `field`，字段名必填；只有省略整个 `At.target` 才进入兼容候选推断。

字段写入、数组元素读取、数组元素写入和数组长度读取同样可用 `slice.from` / `slice.to` 把候选访问限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间，边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。

数组元素读取使用 `FIELD + at.args = ["array=get"]`，`At.target` 指向产生数组引用的数组字段。
handler 先接收已经读取出的元素值，不接收数组引用或索引，后续可继续接收目标方法参数前缀。
返回 `true` 时保留原元素值，返回 `false` 时用元素类型默认值替换本次读取结果。
数组元素写入使用 `FIELD_ASSIGN + at.args = ["array=set"]`，`At.target` 指向产生数组引用的数组字段。handler 先接收数组引用、
`Int` 索引与待写入元素值，后续可继续接收目标方法参数前缀。返回 `true` 时执行原 `xASTORE`，返回 `false`
时跳过该数组写入。当前实现匹配简单数组字段访问形态，即数组引用来自最近的目标 `GETFIELD` / `GETSTATIC`。
字段来源的数组长度读取使用 `FIELD + at.args = ["array=length"]`，`At.target` 指向产生数组引用的数组字段。
非字段来源的裸 `ARRAYLENGTH` 使用 `ARRAY_LENGTH`，不使用 `At.target`。handler 先接收 `Int` 长度值，
不接收数组引用，后续可继续接收目标方法参数前缀。
返回 `true` 时保留原长度，返回 `false` 时用 `0` 替换本次数组长度结果。

`LOAD` 模式匹配局部变量读取，不使用 `At.target`。可通过 `at.args = ["index=N"]`、`["var=N"]` 或
`["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤；名称过滤依赖目标 class 保留调试变量表，缺失时不会命中。handler 先接收原 `xLOAD`
读取出的栈顶值，后续可继续接收目标方法参数前缀。返回 `true` 时保留本次原读取值，返回 `false` 时把本次读取结果替换为该值类型的默认值，不会回写局部变量槽位。`LOAD` 模式同样可用 `slice.from` / `slice.to` 把候选局部变量读取限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`STORE` 模式匹配局部变量写入，不使用 `At.target`。可通过 `at.args = ["index=N"]`、`["var=N"]` 或
`["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤；名称过滤依赖目标 class 保留调试变量表，缺失时不会命中。handler 先接收原 `xSTORE`
即将消费的待写入值，后续可继续接收目标方法参数前缀。返回 `true` 时执行原局部变量写入，返回 `false`
时丢弃待写入值并跳过原 `xSTORE`。`STORE` 模式同样可用 `slice.from` / `slice.to` 把候选局部变量写入限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。
框架会在转换时检查跳过写入后的控制流。如果某条路径会读取尚未初始化的槽位，转换会报 `cannot skip STORE`。
例如，给已有参数重新赋值时可以保留旧值。局部变量只有一次赋值且后续需要读取时，应改用 `@ModifyExpressionValue` 替换待写入值。

`NEW` 模式匹配对象构造完成后的表达式结果。`At.target` 可写类型 internal name 或 binary name；省略 `At.target` 时，框架会按 handler 首参和 `Boolean` 返回类型筛选兼容构造点。handler 先接收构造完成后的对象引用，后续可继续接收目标方法参数前缀；返回 `true` 时保留本次构造结果，返回 `false` 时把本次构造表达式替换为 `null`。不兼容构造点不计入 `ordinal` 或命中数。`NEW` 模式同样可用 `slice.from` / `slice.to` 把候选构造点限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`CAST` 模式匹配 `CHECKCAST` 完成后的类型转换结果。`At.target` 可写类型 internal name 或 binary name；省略 `At.target` 时，框架会按 handler 首参和 `Boolean` 返回类型筛选兼容类型转换。handler 先接收转换后的引用，后续可继续接收目标方法参数前缀；返回 `true` 时保留本次转换结果，返回 `false` 时把本次转换结果替换为 `null`。不兼容类型转换不计入 `ordinal` 或命中数。`CAST` 模式同样可用 `slice.from` / `slice.to` 把候选类型转换限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`INSTANCEOF` 模式匹配类型判断结果后的条件判断。`At.target` 可写类型 internal name 或 binary name；省略 `At.target` 时，框架会按 handler 首参和 `Boolean` 返回类型筛选兼容类型判断。handler 先接收原始 `Boolean` 判断结果，后续可继续接收目标方法参数前缀；返回 `true` 时保留原判断结果，返回 `false` 时把本次判断替换为 `false`。不兼容类型判断不计入 `ordinal` 或命中数。`INSTANCEOF` 模式同样可用 `slice.from` / `slice.to` 把候选类型判断限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`CONSTANT` 模式匹配常量加载结果后的条件判断。框架会保留原常量加载指令，并在其后插入 `LOAD` 风格条件 wrapper。handler 先接收原常量值，后续可继续接收目标方法参数前缀；返回 `true` 时保留本次原常量值，返回 `false` 时压入该常量类型的默认值。`At.target` 可过滤常量文本。框架按 handler 首参、目标参数前缀和 `Boolean` 返回类型筛选兼容常量候选，不兼容常量不计入 `ordinal` 或命中数。`CONSTANT` 模式同样可用 `slice.from` / `slice.to` 把候选常量加载限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`JUMP` 模式匹配条件跳转。handler 先接收原始分支结果 `Boolean`，并可继续接收目标方法参数前缀；返回 `true` 时按原分支结果决定是否跳到原标签，返回 `false` 时跳过原跳转。`At.target` 可写条件跳转操作码名或数字；省略时会匹配切片内全部条件跳转。`GOTO` 与 `JSR` 没有条件分支结果，不支持条件包裹。`JUMP` 模式同样可用 `slice.from` / `slice.to` 把候选条件跳转限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`SWITCH` 模式匹配 `tableswitch` / `lookupswitch` 消费前的 `Int` selector。handler 先接收原始 selector，并可继续接收目标方法参数前缀；返回 `true` 时保留原 selector，返回 `false` 时把本次 selector 替换为 `0` 后交给原 switch 继续分派。`SWITCH` 不支持 `At.target`，可用 `slice.from` / `slice.to` 把候选 switch 限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

`THROW` 模式匹配 `ATHROW` 前即将抛出的异常对象。handler 先接收 `Throwable`，并可继续接收目标方法参数前缀；返回 `true` 时恢复原异常并继续原 `ATHROW`，返回 `false` 时跳过该 `ATHROW` 并继续后续字节码。`At.target` 可写异常类型 internal name 或 binary name，只匹配 `ATHROW` 前一条真实指令为同类型 `<init>` 的直接构造异常；省略时会按 handler 签名筛选兼容抛异常候选。`THROW` 模式同样可用 `slice.from` / `slice.to` 把候选抛异常点限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间。

跳过 `ATHROW` 会新增一条继续执行的路径。如果这条路径越过方法末尾，或合流后的栈高度、引用类型与后续指令不兼容，转换器会拒绝这次转换。
验证使用当前 `ClassHierarchy`，缺失必要的依赖 classfile 会导致转换失败。直接调用注入器工厂处理实例方法时，请传入 `ClassHierarchy(source, node)` 或提供唯一的目标类名。
可用 `ordinal` 或 `slice` 限定抛出点。只需观察逸出异常时，使用 `EXCEPTION_EXIT` 和 `@Thrown`。

`@WrapWithCondition` 会统计实际插入条件判断的操作点数量。未设置 `ordinal` 时，普通方法调用、
`invokedynamic` 调用、字段读取、字段写入、数组元素读取、数组元素写入、数组长度读取、局部变量读取、
局部变量写入、类型转换、类型判断、常量加载、条件跳转、switch selector 与抛异常点均按实际条件包裹数量计数；省略 `INVOKE` 调用目标、
`FIELD` 字段目标、`FIELD_ASSIGN` 字段目标、`CAST` 类型目标、`INSTANCEOF` 类型目标、`CONSTANT` 常量目标或 `THROW` 异常类型目标时，
不兼容候选不计入数量；省略 `JUMP` 跳转目标时会按兼容 handler 匹配全部条件跳转；`SWITCH` 不支持 `At.target`；
设置 `ordinal` 时最多命中对应序号的 1 个操作点。显式设置 `require` / `allow` / 非默认 `expect` 时按实际条件包裹数量校验契约，
违反 `require` 或 `allow` 会在转换阶段失败，`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @ModifyExpressionValue

修改目标方法内匹配表达式产生的值。当前实现支持修改普通方法调用或 `invokedynamic` 调用完成后的非 `void` 返回值、`GETFIELD` / `GETSTATIC` 字段读取值、`PUTFIELD` / `PUTSTATIC` 字段待写入值、数组元素读取值、`xASTORE` 数组元素待写入值、字段数组长度值、裸 `ARRAYLENGTH` 长度结果、`NEW` 对象构造完成后的实例、`CHECKCAST` 类型转换完成后的对象值、`INSTANCEOF` 判断后的 boolean 结果、局部变量读取表达式值、局部变量待写入表达式值、条件跳转的分支结果、`tableswitch` / `lookupswitch` 的 `Int` selector、常量表达式值，以及 `ATHROW` 前即将抛出的异常对象，适合保留原操作逻辑、只调整表达式结果的场景。

**参数：**

- `method: String = ""` - 目标方法签名；为空时按 handler 名称、表达式定位和签名兼容规则推断唯一同名目标方法
- `at: At = At(value = InjectionPoint.INVOKE)` - 表达式定位；当前支持 `INVOKE`、`INVOKE_ASSIGN`、`FIELD`、`FIELD_ASSIGN`、`NEW`、`CAST`、`INSTANCEOF`、`ARRAY_LENGTH`、`LOAD`、`STORE`、`JUMP`、`SWITCH`、`CONSTANT` 与 `THROW`
- `ordinal: Int = -1` - 表达式匹配序号；`-1` 表示修改全部匹配表达式，`0` 及以上表示只修改第 N 个匹配表达式
- `slice: Slice = Slice()` - 切片范围；当前 `INVOKE` / `INVOKE_ASSIGN` 调用返回、`FIELD` 字段读取、`FIELD_ASSIGN` 字段写入值、数组元素读取、数组元素写入值、字段数组长度、裸 `ARRAYLENGTH`、`NEW`、`CAST`、`INSTANCEOF`、`LOAD`、`STORE`、`JUMP`、`SWITCH`、`CONSTANT` 与 `THROW` 表达式支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小查找范围
- `require: Int = 0` - 要求的最小命中数；`0` 表示使用默认至少 1 次的显式契约语义
- `expect: Int = 1` - 期望命中数；非默认值不一致时输出警告
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

`@ModifyExpressionValue` handler 的第一个参数必须接收匹配表达式的原始值；对象或数组表达式可用原值类型的父类、接口、`Any` 或 `Object`
接收。primitive 表达式的返回类型必须与表达式类型一致；引用类型表达式可返回表达式类型的子类型，也可用 `Any` / `Object` 作为泛型引用返回类型，框架会在 handler 调用后转换回表达式类型；`THROW` 模式可返回 `Throwable` 或具体异常子类。handler 后续参数可按目标方法声明顺序接收目标方法参数前缀。
该注解不会替换原调用、字段读取、字段写入、数组读取、数组写入、数组长度、构造器调用、类型转换、类型判断、局部变量读取、局部变量写入、条件跳转、switch、常量加载或抛异常指令，也不会接收原调用参数；`INVOKE` / `INVOKE_ASSIGN` 可省略 `at.target`，框架会按 handler 首参与返回类型筛选兼容的非 `void` 调用返回；`invokedynamic` 调用可通过 bootstrap owner、动态调用名或 bootstrap 名，以及动态调用点描述符匹配，例如 `java/lang/invoke/StringConcatFactory.makeConcatWithConstants(Ljava/lang/String;)Ljava/lang/String;`。`at.args` 可声明唯一的 `ldc=<string>` 或 `string=<string>`，只匹配调用参数直接来自该 `LDC String` 的 `INVOKE` / `INVOKE_ASSIGN` 候选；receiver、局部变量、拼接字符串、方法返回值和 bootstrap 常量来源不会命中，过滤后再计算 `ordinal` 与命中数。字段读取模式不会把 `GETFIELD` 的 receiver 传给 handler；若需要改写 receiver 应使用 `@ModifyReceiver`。省略字段目标时，框架会按 handler 首参与返回类型筛选兼容的 `GETFIELD` / `GETSTATIC` 字段读取值。字段写入模式通过 `FIELD_ASSIGN` 指定，handler 接收 `PUTFIELD` / `PUTSTATIC` 消费前的待写入值，返回的新值交给原字段写入继续执行；省略字段目标时按 handler 首参与返回类型筛选兼容的字段写入候选。数组元素读取使用 `at.args = ["array=get"]`，handler 接收已经读取出的元素值，不接收数组引用或索引。数组元素写入值使用 `FIELD_ASSIGN + at.args = ["array=set"]`，`At.target` 指向产生数组引用的数组字段，handler 接收 `xASTORE` 消费前的待写入元素值，不接收数组引用或索引，返回的新值交给原数组写入继续执行。字段数组长度使用 `FIELD + at.args = ["array=length"]`，handler 接收 `Int` 长度值，不接收数组引用。非字段来源的数组长度可使用 `At(value = InjectionPoint.ARRAY_LENGTH)` 直接匹配任意裸 `ARRAYLENGTH` 指令，handler 同样接收 `Int` 长度值，且不使用 `At.target`。`NEW` 模式会在匹配构造器调用完成后接收已初始化对象；省略 `at.target` 时按 handler 首参与返回类型筛选兼容 `NEW`。`CAST` 模式会在匹配 `CHECKCAST` 完成后接收转换后的对象；省略 `at.target` 时按 handler 首参与返回类型筛选兼容 `CHECKCAST`。`CONSTANT` 模式会在常量加载后接收常量表达式值，`At.target` 为常量文本；框架按 handler 签名筛选兼容常量。`LOAD` 模式不使用 `At.target`，可用 `at.args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤；handler 接收 `xLOAD` 读取出的栈顶表达式值，返回值只替换这一次读取结果，不写回原槽位。`STORE` 模式不使用 `At.target`，可用同样的槽位或名称过滤；handler 接收 `xSTORE` 消费前的待写入栈顶值，返回值交给原 `xSTORE` 继续写入槽位。名称过滤依赖目标 class 保留调试变量表，缺失时不会命中，应改用槽位或 `ordinal`。不兼容的调用返回、字段读取、字段写入、数组写入、`NEW`、`CHECKCAST`、`LOAD`、`STORE` 或常量候选不计入 `ordinal` 或命中数。`INSTANCEOF` 模式会在匹配类型判断后接收 `Boolean` 结果，`At.target` 为类型 internal name 或 binary name。`JUMP` 模式会把匹配条件跳转的原始分支结果作为 `Boolean` 传给 handler，并按 handler 返回的 `Boolean` 决定是否跳到原标签；`At.target` 可写条件跳转操作码名或数字，`GOTO` 与 `JSR` 不支持表达式改写。`SWITCH` 模式不支持 `At.target`，会在 `tableswitch` 或 `lookupswitch` 消费 selector 前接收原始 `Int` selector，并把 handler 返回的 `Int` 交给原 switch 指令继续分派。`THROW` 模式会在 `ATHROW` 前接收即将抛出的 `Throwable`，也能继续追加目标方法参数；指定 `At.target` 时只匹配 `ATHROW` 前一条真实指令为同类型 `<init>` 的直接构造异常，不追踪局部变量或方法返回值来源。省略 `method` 时，handler 名称必须与目标方法名一致，并且只能匹配到一个包含兼容表达式候选的同名目标方法；存在多个兼容重载时需要显式写出目标方法签名。`INVOKE` / `INVOKE_ASSIGN` 调用返回、字段读取、字段写入值、数组元素读取、数组元素写入值、字段数组长度、裸 `ARRAYLENGTH`、`NEW`、`CAST`、`INSTANCEOF`、`LOAD`、`STORE`、`JUMP`、`SWITCH`、`CONSTANT` 与 `THROW` 表达式可用 `slice.from` / `slice.to` 限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间，边界本身不参与候选匹配，`THROW` 只会改写边界内的 `ATHROW` 候选，`ordinal` 会在切片内重新计数。若需要替换调用本身应使用 `@Redirect`，若需要改写调用参数应使用 `@ModifyArg` 或 `@ModifyArgs`；若需要替换实例方法调用或实例字段访问 receiver，应使用 `@ModifyReceiver`。

显式 `FIELD` / `FIELD_ASSIGN` 字段目标可写 `owner.field:desc`、`field:desc` 或 `field`，字段名必填；只有省略整个 `At.target` 才进入兼容候选推断。

`@ModifyExpressionValue` 会按实际改写的表达式值数量计数。未设置 `ordinal` 时命中全部匹配表达式；
设置 `ordinal` 时最多命中对应序号的 1 个表达式。显式设置 `require` / `allow` / 非默认 `expect` 时按实际表达式值修改数量校验契约，
违反 `require` 或 `allow` 会在转换阶段失败，`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @ModifyVariable

修改目标方法中的参数或局部变量。

当前实现支持 `HEAD`、`LOAD` 与 `STORE` 三种位置：

- `at.value = InjectionPoint.HEAD`：在方法入口改写已有参数槽位。可以用 JVM 局部变量槽位 `index` 精确定位，也可以用 `name` 按 LocalVariableTable 中的参数名过滤；当 `index < 0` 时，会按 handler 参数类型筛选目标方法入口参数，并用 `ordinal` 选择第 N 个同类型参数。
- `at.value = InjectionPoint.LOAD`：在匹配的 `xLOAD` 指令前改写即将被读取的局部变量槽位。`index >= 0` 时按局部变量槽位选择；`name` 非空时继续按读取点所在生命周期内的局部变量名过滤；未指定 `index` 时按 handler 参数类型筛选读取点，并用 `ordinal` 选择第 N 个同类型读取点。
- `at.value = InjectionPoint.STORE`：在匹配的 `xSTORE` 指令后改写刚写入局部变量槽位的值。`index >= 0` 时按局部变量槽位选择；`name` 非空时继续按写入后生命周期内的局部变量名过滤；未指定 `index` 时按 handler 参数类型筛选写入点，并用 `ordinal` 选择第 N 个同类型写入点。

实例方法中 `this` 占用槽位 0，第一个参数从槽位 1 开始；静态方法第一个参数从槽位 0 开始。handler 第一个参数接收原变量值并返回同类型的新值，后续参数可按目标方法声明顺序接收目标方法参数前缀；未指定 `index` 时的类型筛选只使用 handler 第一个参数。

**参数：**

- `method: String = ""` - 目标方法签名；为空时按 handler 名称、变量类型、返回类型、`index` / `name` / `ordinal`、`slice` 限定后的实际读写候选和追加目标参数兼容规则推断唯一同名目标方法
- `at: At = At(value = InjectionPoint.HEAD)` - 修改位置；当前支持 `HEAD`、`LOAD` 与 `STORE`
- `index: Int = -1` - JVM 局部变量槽位索引；大于等于 0 时优先使用
- `name: Array<String> = []` - 局部变量名筛选；非空时只匹配 LocalVariableTable 名称在列表中的变量，名称会先去除首尾空白，空白名称会在转换阶段失败且不会退化为无变量名过滤，目标字节码缺少调试变量表时不会命中
- `ordinal: Int = -1` - 未指定 `index` 时，同类型入口参数、读取点或写入点的序号；`HEAD` 模式同类型入口参数唯一时可保持默认值
- `slice: Slice = Slice()` - 切片范围；当前 `LOAD` / `STORE` 模式支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小查找范围
- `require: Int = 0` - 要求的最小命中数；`0` 表示使用默认至少 1 次的显式契约语义
- `expect: Int = 1` - 期望命中数；非默认值不一致时输出警告
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
- `argsOnly: Boolean = false` - 是否只匹配目标方法参数槽位；为 `true` 时 `LOAD` / `STORE` 不会匹配方法体内部局部变量。该参数位于注解签名末尾，用于降低新增参数对既有位置参数调用的兼容影响；建议使用命名参数。

`@ModifyVariable` 的 `LOAD` / `STORE` 模式可用 `slice.from` / `slice.to` 把候选 `xLOAD` 读取点或 `xSTORE` 写入点限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间；边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。`HEAD` 当前不使用 `slice`。

`@ModifyVariable` handler 第一个参数接收原变量值并返回同类型的新值；显式指定 `index` 时，对象/数组变量或追加的目标方法参数可用原值类型的父类、接口、`Any` 或 `Object` 接收，框架会结合当前指令的栈帧、有效作用域内的局部变量表与方法签名保留实际槽位类型再写回，避免把局部变量栈图退化为 `Object`。返回值对引用类型可为原变量类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型，框架会在 handler 调用后转换回原变量类型，基础类型仍需精确匹配。未指定 `index` 时，框架仍按 handler 第一个参数类型筛选入口参数、读取点或写入点，因此需要用实际变量类型参与匹配。`argsOnly = true` 会把候选限制为目标方法声明参数槽位，适合只想改参数但目标方法内部有同类型临时变量的场景；若显式 `index` 指向非参数槽位，候选会被过滤掉并按命中数契约失败。`name` 是额外筛选条件，可与 `index`、`argsOnly`、类型和 `ordinal` 组合使用；它依赖目标 class 的 LocalVariableTable，空白名称会快速失败，不会退化为无变量名过滤；若目标被去除调试信息，应改用槽位、`argsOnly` 或 `ordinal`。`HEAD` 模式下若同类型入口参数唯一，可省略 `ordinal`；存在多个同类型入口参数时仍需用 `ordinal` 明确选择。省略 `method` 时，handler 名称必须与目标方法名一致，并且只能匹配到一个签名、变量筛选条件、实际读写候选与追加目标参数均兼容的同名目标方法；`LOAD` / `STORE` 会用 `index`、`name`、`argsOnly`、`ordinal` 与 `slice` 过滤后的真实 `xLOAD` / `xSTORE` 候选参与重载推断，`name` 可用于区分保留 LocalVariableTable 的重载方法，存在多个兼容重载时需要显式写出目标方法签名。

`@ModifyVariable` 会统计实际写入变量修改逻辑的数量。`HEAD` 模式最多命中 1 次；`LOAD` / `STORE`
模式按匹配读取点或写入点数量计数。显式设置 `require` / `allow` / 非默认 `expect` 时按实际变量修改数量校验契约，
违反 `require` 或 `allow` 会在转换阶段失败，`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @ModifyReturnValue

修改目标方法的返回值。默认修改全部非 void 返回点，可用 `ordinal` 只修改第 N 个返回点。

**参数：**

- `method: String = ""` - 目标方法签名；为空时按 handler 名称、签名兼容性与 `ordinal` 对应的真实返回点推断唯一目标方法
- `at: At = At()` - 预留注入位置参数；当前实现未使用，返回值修改位置固定为非 `void` 返回点
- `ordinal: Int = -1` - 返回点序号；`-1` 表示修改全部非 void 返回点，`0` 及以上表示只修改第 N 个返回点
- `require: Int = 0` - 要求的最小命中数；`0` 表示使用默认至少 1 次的显式契约语义
- `expect: Int = 1` - 期望命中数；非默认值不一致时输出警告
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
- `slice: Slice = Slice()` - 切片范围；当前支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小返回点查找范围；位于参数列表末尾以减少对既有位置参数调用的影响

`@ModifyReturnValue` handler 返回类型对 primitive 必须与目标方法返回类型一致；对象/数组返回值可以是目标类型的子类型，也可以用 `Any` / `Object` 作为泛型引用返回类型，框架会在 handler 调用后转换回目标返回类型。参数可选：handler 可以不声明参数并直接返回新值；第一个参数可接收原始返回值，后续参数可按目标方法声明顺序接收目标方法参数前缀；当原返回值或追加的目标方法参数是对象/数组类型时，对应 handler 参数可声明为原值类型的父类、接口、`Any` 或 `Object`。`slice.from` / `slice.to` 可把候选非 void 返回点限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界之间，边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。`method` 为空时会先按 handler 名称筛选目标方法，再按返回类型、原返回值参数、目标方法参数前缀、`slice` 限定后的真实返回点和 `ordinal` 匹配唯一同名目标；如果多个重载都兼容或都拥有对应返回点，需要显式写出 `method` 签名。

`@ModifyReturnValue` 会按实际改写的非 void 返回点数量计数。未设置 `ordinal` 时命中全部非 void 返回点；
设置 `ordinal` 时最多命中对应序号的 1 个返回点。显式设置 `require` / `allow` / 非默认 `expect` 时按实际返回值修改数量校验契约，
违反 `require` 或 `allow` 会在转换阶段失败，`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @ModifyConstant

修改方法中的常量值。

**参数：**

- `method: String = ""` - 目标方法签名；为空时对每个同名重载分别应用切片、常量过滤、签名校验和 `ordinal`，选择唯一命中的方法
- `constant: String = ""` - 要修改的常量值；`"true"` / `"false"` 可匹配 boolean 常量和同文字符串，按 handler 签名区分；类字面量可写 internal name 或 binary name，例如 `java/lang/String` 或 `java.lang.String`；方法类型常量可写 JVM 方法描述符，例如 `(I)Ljava/lang/String;`；方法句柄常量可写 `owner.name(desc)`，例如 `java/lang/String.valueOf(I)Ljava/lang/String;`；动态常量可写常量名或 `name:descriptor`，例如 `dynamicText:Ljava/lang/String;`
- `ordinal: Int = -1` - 匹配常量序号；`-1` 表示修改全部匹配常量，`0` 及以上表示只修改第 N 个匹配常量
- `slice: Slice = Slice()` - 切片范围；当前支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小常量查找范围；声明这些边界时 `At.target` 必填，字段边界还必须包含字段名，默认 `At()` 才表示未声明边界
- `require: Int = 0` - 最小命中数；大于 0 时实际替换常量数必须不少于该值
- `expect: Int = 1` - 期望命中数；设置为非默认值时，不一致会输出警告但不阻断转换
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

支持 `LDC` 字符串、数字、类字面量（handler 使用 `Class<*>` / `java.lang.Class`）、方法类型字面量（handler 使用 `java.lang.invoke.MethodType`）、方法句柄字面量（handler 使用 `java.lang.invoke.MethodHandle`）与动态常量、`ACONST_NULL`、`ICONST_*`、`LCONST_*`、`FCONST_*`、`DCONST_*`、`BIPUSH` 与 `SIPUSH`
形式的常量加载。显式 `constant = "true"` 或 `"false"` 时，会把 `ICONST_1` / `ICONST_0` 按 boolean
常量匹配；数字 `"1"` / `"0"` 仍按 int 常量匹配。类字面量由 Java `.class` 或 Kotlin `SomeType::class.java` 生成的 `LDC Type` 表示，按类名匹配；方法类型常量由 ASM `Type.getMethodType(...)` 这类方法描述符常量表示，按方法描述符匹配；方法句柄常量由 ASM `Handle` 表示，按 `owner.name(desc)` 匹配；动态常量由 ASM `ConstantDynamic` 表示，按 `name` 或 `name:descriptor` 匹配，并使用动态常量描述符推导 handler 类型。ASM 方法的第一个参数必须接收原始常量；引用类型参数可声明为原值类型的父类、接口、`Any` 或 `Object`，基础类型仍需精确匹配。匹配 `ACONST_NULL` 时，handler 第一个参数可声明为任意引用类型接收原始 `null`。如果下一条实际指令是 `ARETURN`，框架会按目标方法的返回类型筛选候选。声明为 `Any` 或 `Object` 的替换值会按需转为该返回类型，实际值必须满足它。例如目标方法返回 `String[]` 时可返回 `arrayOf("ok")`。若 `null` 用作调用参数等其他用途，仍按首参类型恢复引用栈类型，请按使用处声明具体的可空类型。返回值对基础类型仍需精确匹配，对引用或数组常量则可返回原常量类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型。后续参数可以按目标方法声明顺序接收目标方法参数前缀。指定 `constant` 时先按文本过滤。框架再校验 handler 的首参、返回类型和追加的目标参数，最后按 `ordinal` 选择兼容候选。例如 `constant = "1"` 配合 `Int` handler 不会把 `long 1` 计入候选。省略 `method` 时，handler 名称必须与目标方法名一致，并且只能匹配到一个包含兼容常量候选的同名目标方法；存在多个兼容重载时需要显式写出目标方法签名。可用 `slice.from` / `slice.to` 把候选常量限制在一段边界之间；常量修改支持 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 与 `CONSTANT` 边界，字段边界按 owner/name/descriptor 匹配，其中字段名必填，owner 与 descriptor 可省略，常量边界按常量文本匹配。默认 `At()` 表示未声明边界；一旦声明上述任一边界，`At.target` 必须非空，空目标会在转换阶段作为配置错误报出。边界指令本身不参与候选匹配，`ordinal` 会在切片内重新计数。指定边界未命中时，切片按空范围处理。`@ModifyConstant` 会统计实际替换常量数量；显式设置 `require` / `allow` / 非默认 `expect` 时按替换数量校验契约，违反 `require` 或 `allow` 会在转换阶段失败，`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @Redirect

重定向目标方法中的方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、简单数组元素访问、字段来源或裸数组长度读取、局部变量读取或待写入值、类型转换、`INSTANCEOF` 类型判断、条件跳转、switch selector、常量加载或抛异常点。

方法调用重定向会替换匹配的调用指令。`invokedynamic` 重定向同样使用 `at.value = InjectionPoint.INVOKE`，
按 bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配；handler 不接收 receiver，
只接收动态调用点描述符中的参数。省略 `INVOKE` 调用目标时，框架会按 handler 栈参数、返回类型和可选目标方法参数前缀筛选兼容的普通方法调用、构造器调用或 `invokedynamic` 调用；不兼容候选不计入 `ordinal` 或命中数。构造器重定向可使用 `INVOKE + <init>` 精确匹配构造器，
也可使用 `NEW` 与类型目标直接匹配构造表达式；两种形式都会替换常见 `NEW/DUP/args/INVOKESPECIAL <init>` 构造表达式。
字段读取重定向需要将 `at.value` 设置为 `InjectionPoint.FIELD`，
会替换匹配的 `GETFIELD` / `GETSTATIC` 指令。字段写入重定向需要将 `at.value` 设置为 `InjectionPoint.FIELD_ASSIGN`，
会替换匹配的 `PUTFIELD` / `PUTSTATIC` 指令。数组元素访问与字段来源数组长度重定向使用 `at.value = InjectionPoint.FIELD` 匹配产生数组引用的字段，
并通过 `at.args = ["array=get"]` 或 `at.args = ["array=length"]` 区分数组读取与长度读取；数组元素写入使用
`at.value = InjectionPoint.FIELD_ASSIGN` 与 `at.args = ["array=set"]`。
显式 `FIELD` / `FIELD_ASSIGN` 字段目标可写 `owner.field:desc`、`field:desc` 或 `field`，字段名必填；只有省略整个 `At.target` 才进入兼容候选推断。
非字段来源的裸 `ARRAYLENGTH` 使用 `at.value = InjectionPoint.ARRAY_LENGTH`，不使用 `At.target` 或 `At.args`；字段来源数组长度继续使用 `FIELD + at.args = ["array=length"]`。
handler 首参按 `Any` / `Object` 接收被 `ARRAYLENGTH` 消费的数组引用，并返回替代长度 `Int`。
局部变量读取重定向使用 `at.value = InjectionPoint.LOAD` 匹配 `xLOAD` 读取表达式，不使用 `target` 或 `At.target`；可通过 `at.args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤。handler 接收原读取值并返回替换值，返回值只替换这一次读取结果，不写回局部变量槽位。
局部变量写入重定向使用 `at.value = InjectionPoint.STORE` 匹配 `xSTORE` 消费前的待写入表达式，不使用 `target` 或 `At.target`；可通过同样的槽位或名称过滤指定候选。handler 接收原待写入值并返回替换值，返回值交给原 `xSTORE` 继续写入槽位。名称过滤依赖目标 class 保留调试变量表，缺失时不会命中。
类型转换重定向使用 `at.value = InjectionPoint.CAST` 与类型 `at.target` 匹配 `CHECKCAST` 指令，handler 接收原待转换对象并返回目标类型兼容对象。省略 `at.target` 时会遍历所有 `CHECKCAST`，并按 handler 返回类型筛选兼容目标；不兼容的转换目标不会计入 `ordinal` 或命中数。
类型判断重定向使用 `at.value = InjectionPoint.INSTANCEOF` 与类型 `at.target` 匹配 `INSTANCEOF` 指令，handler 接收原被判断对象并返回新的 `Boolean` 结果。省略 `at.target` 时会遍历所有 `INSTANCEOF` 判断，并按实际重定向的类型判断计入 `ordinal` 和命中数。
条件跳转重定向使用 `at.value = InjectionPoint.JUMP` 与跳转操作码名或数字匹配条件跳转指令，handler 接收原始分支结果 `Boolean` 并返回新的 `Boolean` 分支结果。省略 `at.target` 时会匹配切片内全部条件跳转，`GOTO` 与 `JSR` 不支持重定向。
switch selector 重定向使用 `at.value = InjectionPoint.SWITCH` 匹配 `tableswitch` / `lookupswitch` 消费前的 `Int` selector，handler 接收原始 selector 并返回新的 `Int` selector。`SWITCH` 不支持 `target` 或 `At.target`，会匹配切片内全部 switch 候选。
常量加载重定向使用 `at.value = InjectionPoint.CONSTANT` 匹配 `LDC`、`ACONST_NULL`、短数值常量、`BIPUSH` 与 `SIPUSH`，handler 接收原常量值并返回替换值。`At.target` 为常量文本；类字面量可写 internal name 或 binary name，方法类型常量写 JVM 方法描述符。框架按 handler 签名筛选兼容常量，不兼容候选不计入 `ordinal` 或命中数。
抛异常重定向使用 `at.value = InjectionPoint.THROW` 匹配 `ATHROW` 前即将抛出的 `Throwable`，handler 接收原异常并返回替换后的异常对象。`At.target` 可写异常类型 internal name 或 binary name，只匹配 `ATHROW` 前一条真实指令为同类型 `<init>` 的直接构造异常；省略时会按 handler 签名筛选兼容抛异常候选。handler 返回值会交给原 `ATHROW` 继续抛出，如需跳过抛出应使用 `@WrapWithCondition(THROW)`。

方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、字段来源或裸数组长度、局部变量读取、局部变量待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向的 handler 可以是静态方法、`@JvmStatic` 方法，或 Kotlin `object` 中的实例方法。

方法调用重定向的 handler 参数形态：

- 实例方法调用：原调用 receiver、原调用参数，并可继续追加目标方法参数前缀
- 静态方法调用：原调用参数，并可继续追加目标方法参数前缀
- `invokedynamic` 调用：动态调用点描述符中的参数，并可继续追加目标方法参数前缀
- 构造器调用或 `NEW` 构造表达式：原构造器参数，并可继续追加目标方法参数前缀；handler 必须返回构造器 owner 类型兼容对象，对象或数组返回值可为原 owner 类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型

handler 参数接收引用或数组栈值时，可声明为原值类型的父类、接口、`Any` 或 `Object`；基础类型参数仍需精确匹配。

字段访问、局部变量、类型、分支、switch 与常量重定向的 handler 参数形态：

- 实例字段读取：字段所属实例，并可继续追加目标方法参数前缀，返回字段值
- 静态字段读取：可接收目标方法参数前缀，返回字段值
- 实例字段写入：字段所属实例、原写入值，并可继续追加目标方法参数前缀，返回 `void`
- 静态字段写入：原写入值，并可继续追加目标方法参数前缀，返回 `void`
- 数组元素读取：数组引用、`Int` 索引，并可继续追加目标方法参数前缀，返回元素值
- 数组元素写入：数组引用、`Int` 索引、原元素值，并可继续追加目标方法参数前缀，返回 `void`
- 数组长度读取：字段来源模式接收数组引用，并可继续追加目标方法参数前缀，返回 `Int`；裸 `ARRAY_LENGTH` 模式同样接收数组引用，但参数契约固定为 `Any` / `Object`
- 局部变量读取：`xLOAD` 读取出的栈顶表达式值，并可继续追加目标方法参数前缀，返回替换值；只替换本次读取结果，不写回槽位
- 局部变量写入：`xSTORE` 消费前的待写入栈顶值，并可继续追加目标方法参数前缀，返回替换值；返回值交给原 `xSTORE` 继续写入槽位
- 类型转换：原待转换对象，并可继续追加目标方法参数前缀，返回目标类型兼容对象
- 类型判断：原被判断对象，并可继续追加目标方法参数前缀，返回 `Boolean`
- 条件跳转：原始分支结果 `Boolean`，并可继续追加目标方法参数前缀，返回新的分支结果 `Boolean`
- switch selector：原始 `Int` selector，并可继续追加目标方法参数前缀，返回新的 `Int` selector
- 常量加载：原常量值，并可继续追加目标方法参数前缀，返回替换值
- 抛异常点：即将抛出的 `Throwable`，并可继续追加目标方法参数前缀，返回替换后的 `Throwable`

**参数：**

- `method: String = ""` - 目标方法签名；为空时按 handler 名称、重定向点和签名兼容规则推断唯一同名目标方法
- `target: String = ""` - 要重定向的方法调用、动态调用、构造器调用、字段访问、构造类型、类型签名、跳转操作码、常量文本或直接构造异常类型；`LOAD` / `STORE` / `SWITCH` / `ARRAY_LENGTH` 不使用该参数，非空会在转换阶段失败
- `at: At = At()` - 注入位置；`at.value = InjectionPoint.INVOKE` 时匹配普通方法调用、构造器调用或 `invokedynamic` 调用，省略 `at.target` 时按 handler 签名筛选兼容调用点；`FIELD` 时按字段读取语义匹配，配合 `at.args = ["array=get"]` / `["array=length"]` 可匹配数组元素读取或数组长度读取，`FIELD_ASSIGN` 时按字段写入语义匹配，配合 `at.args = ["array=set"]` 可匹配数组元素写入，字段来源数组长度继续使用 `FIELD + array=length`，`ARRAY_LENGTH` 时直接匹配裸 `ARRAYLENGTH` 且不使用 `At.target` 或 `At.args`，`LOAD` / `STORE` 时按局部变量读取或待写入值语义匹配且不使用 `At.target`，可用 `at.args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 过滤槽位或 LocalVariableTable 变量名，`NEW` 时按构造类型匹配，`CAST` 时按类型转换语义匹配，`INSTANCEOF` 时按类型判断语义匹配，`JUMP` 时按条件跳转语义匹配，`SWITCH` 时按 switch selector 语义匹配且不使用 `At.target`，`CONSTANT` 时按常量加载语义匹配，`THROW` 时按抛异常点语义匹配
- `ordinal: Int = -1` - 匹配点序号；`-1` 表示重定向全部匹配点，当前在方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、字段来源或裸数组长度、局部变量读取、局部变量待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向中生效
- `slice: Slice = Slice()` - 切片范围；当前方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、字段来源或裸数组长度、局部变量读取、局部变量写入、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向支持用 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界缩小查找范围
- `require: Int = 0` - 最小命中数；大于 0 时实际重定向数必须不少于该值
- `expect: Int = 1` - 期望命中数；设置为非默认值时，不一致会输出警告但不阻断转换
- `allow: Int = -1` - 允许的最大命中数；`-1` 表示不限制
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

方法调用、`invokedynamic` 调用、构造器调用、NEW 构造表达式、字段读取、字段写入、数组元素访问、字段来源或裸数组长度、局部变量读取、局部变量待写入值、类型转换、类型判断、条件跳转、switch selector、常量加载与抛异常点重定向都可用 `ordinal` 只替换第 N 个匹配点。
重定向返回值的兼容规则与操作包裹一致：基础类型需精确匹配，引用或数组返回值可为原返回类型的可赋值子类型，也可用 `Any` / `Object` 作为泛型引用返回类型。
`INVOKE` 路径可在 `at.args` 中声明唯一的 `ldc=<string>` 或 `string=<string>`，只替换调用参数直接来自该 `LDC String` 的候选；receiver、局部变量、拼接字符串、方法返回值和 bootstrap 常量来源不会命中，过滤后再计算 `ordinal` 与命中数。
省略 `method` 时，handler 名称必须与目标方法名一致，并且只能匹配到一个包含兼容重定向点的同名目标方法；存在多个兼容重载时需要显式写出目标方法签名。
这些模式均支持 `slice.from` / `slice.to` 为 `InjectionPoint.INVOKE`、`InjectionPoint.FIELD`、`InjectionPoint.FIELD_ASSIGN` 或 `InjectionPoint.CONSTANT` 的切片边界；框架只在起始边界之后、
结束边界之前查找目标调用、动态调用、NEW 构造表达式、字段访问、数组访问、字段来源或裸数组长度、局部变量读写、类型转换、类型判断、条件跳转、switch 指令、常量加载或抛异常点，边界本身不参与候选匹配，`ordinal` 会在切片内重新计数。
指定的边界未命中时，切片按空范围处理。

`@Redirect` 会统计实际替换的调用点、动态调用点、构造器调用点、NEW 构造表达式、字段访问点、数组元素访问点、字段来源或裸数组长度读取点、局部变量读取点、局部变量写入点、类型转换点、类型判断点、条件跳转点、switch selector、常量加载或抛异常点数量；显式设置
`require` / `allow` / 非默认 `expect` 时按实际重定向数量校验契约，违反 `require` 或 `allow` 会在转换阶段失败，
`expect` 不一致只输出警告。

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @RedirectAllMethods

将目标类所有普通方法中的指定调用统一重定向到 `@Redirect` 标注的方法。

该注解不会用 `method` 字段筛选目标方法；框架会把每个 `@Redirect` 处理器应用到目标类的全部普通方法（跳过构造器和类初始化方法）。`require` / `allow` / `expect` 按整个目标类的总命中数校验，`ordinal` 与 `slice` 仍按单个目标方法生效。

**参数：**

- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @Shadow

在 Mixin 类中引用目标类的字段或方法。转换阶段会校验目标成员存在，字段还会校验类型一致；
字段和方法的 `static` 属性也必须与目标一致，否则在转换阶段失败。
在 `@Overwrite`、`@Copy` 和 `@AsmInject(inline = true)` 复制的方法体中，Shadow 直接字段指令和方法调用
会按相同名称规则改写为目标成员，方法重载按完整 JVM 描述符精确匹配。
普通非内联 handler 仍在 Mixin 上执行，`@Shadow` 不会自动切换 receiver。
Shadow 字段/方法会先匹配目标类自身成员；若不存在，会沿可从来源读取 classfile 的父类查找可继承成员。
字段还会查找可从来源读取 classfile 的接口中的 `public static` 字段；方法还会查找可从来源读取 classfile 的接口中的默认方法。
`@Mutable` 只会移除目标类自身字段的 `final` 标志，不会改写继承字段的修饰符。

目标成员名解析规则：

- `@Shadow()`：使用 ASM 类中的字段名/方法名
- `@Shadow("shadow_name")`：去掉 `shadow_` 前缀后匹配目标成员 `name`
- `@Shadow("actualName")`：直接匹配显式目标成员 `actualName`

`method` 只填写成员名称，不附加 JVM 参数描述符；描述符来自被标注方法自身。

**参数：**

- `method: String = ""` - 目标成员名提示；为空时使用声明名，非空时可直接指定目标名或使用 `shadow_` 前缀
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**常量：**

- `Shadow.prefix = "shadow_"` - 兼容 Mixin 风格的 Shadow 名称前缀；解析目标成员名时会去掉该前缀

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @Accessor

为字段生成访问器方法。

无参数且返回字段类型的方法会生成 getter；一个参数且返回 `void` 的方法会生成 setter。`value` 为空时，
框架会从 `getXxx`、`setXxx` 或 `isXxx` 方法名推断字段名；若后缀前两个字符均为大写，会保留原后缀，
例如 `getURL`、`setURL` 或 `isURL` 会推断为 `URL`，而不是 `uRL`。目标字段不存在、
getter/setter 类型不匹配、访问器静态性与字段静态性不一致，或生成方法与目标类已有方法冲突时，
转换会失败。

目标类自身没有该字段时，访问器会沿可从来源读取 classfile 的父类查找可继承字段，再查找可从来源读取 classfile 的接口中的 `public static` 字段，
并使用字段实际 owner 生成访问指令；静态继承字段和接口字段都要求访问器方法也是静态方法。
接口字段按 JVM 规则作为静态字段读取，当前只支持 getter；setter 会在转换阶段失败。
setter 写入 `final` 字段时必须标记 `@Mutable`，框架会移除目标类自身字段的 `final` 标志后再写入；
继承字段不会被改写修饰符，未标记 `@Mutable` 的 final 字段 setter 会在转换阶段失败。

**参数：**

- `value: String = ""` - 字段名
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：** 见 [GUIDE.md](GUIDE.md#常见场景)

### @Invoker

生成调用私有/受保护方法的访问器。

普通调用器会生成一个同签名桥接方法。`value` 为空时会从 `callXxx` 或 `invokeXxx` 方法名推断目标方法名；
若后缀前两个字符均为大写，会保留原后缀，例如 `callURL` 或 `invokeURL` 会推断为 `URL`；
目标方法会先在目标类自身查找，找不到时沿可从来源读取 classfile 的父类查找非 `private` 继承方法，再查找可从来源读取 classfile 的接口中的默认方法；
目标方法不存在、参数/返回值不匹配、静态性不匹配，或生成方法与目标类已有方法冲突时，转换会失败。
目标为接口私有方法时，桥接调用会使用 JVM 要求的 `INVOKESPECIAL`；接口默认方法使用
`INVOKEINTERFACE`。接口 `private` 或 `static` 方法不会作为继承默认方法匹配。

构造器调用器使用 `@Invoker("<init>")` 声明。ASM 方法必须是静态方法，参数用于匹配目标构造器，
返回类型必须是目标类、`Any` / `java.lang.Object`，或目标类声明父类型继承链中可从来源读取 classfile 的父类/接口；
转换后会生成创建目标类实例的静态工厂方法。

**参数：**

- `value: String = ""` - 目标方法名；使用 `"<init>"` 时生成构造器工厂
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：**

```kotlin
@Invoker("privateMethod")
fun invokePrivateMethod(value: String): String = throw UnsupportedOperationException()

@Invoker("<init>")
@JvmStatic
fun create(value: String): Any = throw UnsupportedOperationException()
```

### @Copy

将 Mixin 方法复制到目标类中作为新方法。

源方法带有 `MethodParameters` 时，按新签名保留共有参数的名称和修饰符，新增参数不指定名称。异常处理与局部变量类型注解随方法体复制，局部变量范围使用调整后的槽号。

普通 `@Copy` 会把复制后的方法作为 `public` 方法写入目标类；若源 ASM 方法是 `@JvmStatic` / Java static、
`synchronized`、`strictfp` 或 `varargs` 方法，框架会保留对应 `static`、`synchronized`、`strictfp` 与 `varargs`
JVM 标志，避免调用点和反射契约漂移。与 `@Unique` 配合并发生同签名冲突时，复制方法会改名为唯一的
`private synthetic` 方法，但仍保留这些 JVM 调用契约。
复制体内的 `@AddField` / `@Shadow` 字段指令和 `@Shadow` / `@Copy` 方法调用会绑定到目标成员，
别名解析与 `@Overwrite`、内联 `@AsmInject` 一致。字段初始化和 Kotlin 属性访问边界见 [@AddField](#addfield)。

**参数：**

- `method: String = ""` - 目标方法签名
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：**

```kotlin
@Copy(method = "newMethod()V")
fun newMethod() {
    // 实现
}
```

### @RemoveMethod

移除目标类中的方法。
目标方法不存在时转换失败；`method` 为空时从 handler 自身名称与描述符推断目标方法。

**参数：**

- `method: String = ""` - 目标方法签名
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：**

```kotlin
@RemoveMethod(method = "unwantedMethod()V")
fun removeMethod() {}
```

### @RemoveField

移除目标类中的字段。

该注解可以标在函数或字段上。标在函数上时建议显式指定 `field`；若 `field` 为空，会从 `removeXxx`、`getXxx`、`setXxx`、`isXxx` 方法名推断字段名。标在字段上且 `field` 为空时，使用被标注字段名作为目标字段名。

**参数：**

- `field: String = ""` - 目标字段名
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：**

```kotlin
@RemoveField(field = "cachedValue")
fun removeCachedValue() {}

@RemoveField
@JvmField
val legacyFlag: Boolean = false
```

### @AddField

向目标类添加字段声明。

该注解标在 ASM 类字段上，只复制字段声明，不复制字段初始化逻辑。非静态字段使用 JVM 默认值初始化，静态字段也不会自动执行 ASM 类中的初始化代码。
若目标类已存在同名字段，会复用原声明；字段类型和 `static` 属性必须一致，否则转换失败。
原字段的其他修饰符保持不变，但显式标注的 `@Mutable` / `@Final` 仍会按目标别名应用。

在 `@Overwrite`、`@Copy` 和 `@AsmInject(inline = true)` 复制的方法体中，直接读写 `@AddField`
字段会自动改写为目标类字段访问，支持实例字段、静态字段和 `field` 指定的别名，无需额外标注 `@Shadow`。
同一字段同时标注 `@AddField` 与 `@Shadow` 时，以 `@AddField.field`（为空时为声明名）作为目标名称。
普通非内联 `@AsmInject` 仍调用 Mixin handler，直接访问的是 Mixin 自身字段，不会同步到目标对象。

该映射针对复制体中的 `GETFIELD` / `PUTFIELD` / `GETSTATIC` / `PUTSTATIC` 指令，不会自动迁移
Kotlin getter/setter、委托属性或 lambda 中的间接访问。Kotlin 普通 class 可用 `@JvmField var` 明确产生字段指令；
object / companion 的字段通常是静态字段，不代表每个目标实例的状态。
目标 `final` 字段仍受 JVM 写入限制，需要在普通方法内赋值时应使用 `@Mutable` 移除 `final`。

**参数：**

- `field: String = ""` - 目标字段名；为空时使用被标注字段名
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：**

```kotlin
@AddField
private var cachedValue: String? = null

@AddField(field = "score")
private var mixinScore: Int = 0
```

Java 实例 Mixin 可在内联 handler 中直接赋值：

```java
@AsmMixin("com/example/Target")
public class TargetMixin {
    @AddField
    private int value;

    @AsmInject(method = "run()V", target = InjectionPoint.HEAD, inline = true)
    public void onRun() {
        this.value = 42;
    }
}
```

### @RemoveSynchronized

移除目标方法的 `synchronized` 关键字。
目标方法不存在时转换失败；命中后会同时移除方法同步标志与方法体中的 monitor 指令。

**参数：**

- `method: String = ""` - 目标方法签名
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：**

```kotlin
@RemoveSynchronized(method = "synchronizedMethod()V")
fun removeSync() {}
```

### @ReplaceAllMethods

替换目标类中的所有普通方法，跳过构造器 `<init>` 与类初始化器 `<clinit>`。

该注解会在方法级注解处理前运行，把目标类的方法体替换成框架默认返回或内部 `DefaultReturnValueProvider.defaultValue`
调用。它适合为整类建立默认实现，再通过同一个 Mixin 中的 `@Overwrite` 恢复少量需要保留逻辑的方法。

**参数：**

- `removeSync: Boolean = false` - 是否同时移除所有普通方法的 synchronized
- `remap: Boolean = false` - 是否启用重映射（当前实现未启用，字段仅作为元数据保留）

**示例：**

```kotlin
@ReplaceAllMethods(removeSync = true)
@AsmMixin("com/example/TargetClass")
object MyMixin
```

### @Mutable

相关字段操作还包括 `@VolatileField`。例如 `@JvmField @Shadow("isClosed") @VolatileField var closed = false`，会给目标类自己的 `isClosed:Z` 添加 JVM volatile 标记。字段的可见性和初始值保留。目标字段缺失、类型或 static 不一致、接口字段、最终同时具有 final 和 volatile 时，转换报错。

标记字段或 `@Accessor` setter 为可变，用于移除目标类自身字段的 `final` 修饰符。

该注解可用于 `@AddField`、`@Shadow` 字段，也可用于写入 final 字段的 `@Accessor` setter。它只会改写目标类自身字段；
继承字段和接口字段不会被改写，接口字段 setter 仍会在转换阶段失败。
`@AddField` 会按实际目标名处理新增或复用字段；同时标注 `@Mutable` 与 `@Final` 时最终保留 `final`。

**示例：**

```kotlin
@Shadow()
@Mutable
private val finalField: String? = null

@Accessor("finalField")
@Mutable
fun setFinalField(value: String) {
    throw UnsupportedOperationException()
}
```

### @Final

标记字段为最终（添加 `final` 修饰符）。

当 `@Final` 与 `@Shadow` 一起使用时，框架会按 `@Shadow("targetName")` 或 `shadow_` 前缀解析出的真实目标字段名添加
`final`，而不是只按 ASM 侧字段名查找目标字段。这样可以在 ASM 侧使用别名字段，同时保持字段修饰符变更落到真实目标成员上。
与 `@AddField` 同用时按新增字段的目标名生效，双注解名称冲突时 `@AddField` 优先。
目标字段为 `volatile` 时转换失败，因为 JVM 不允许 `final` / `volatile` 组合。

**示例：**

```kotlin
@Final
@Shadow()
private val field: String? = null

@Final
@Shadow("actualField")
private val aliasField: String? = null
```

### 显式参数绑定

这些绑定与 `EXCEPTION_EXIT` 需要当前开发版；固定依赖 `fd45fcc0d3` 尚未包含它们，
接入步骤见[使用开发版](getting-started.md#使用开发版)。

以下注解均位于 `kim.der.relaycn.asm.api.annotation`，仅用于非内联 `@AsmInject`。
支持 HEAD / TAIL / RETURN / EXCEPTION_EXIT、普通指令点和 INVOKE 的 BEFORE / AFTER、INVOKE_ASSIGN；
不适用于 INVOKE REPLACE 或 `Modify*`、`Redirect`、`Wrap*` 等具有独立签名协议的 handler。
同一个参数只能选择一种绑定，不能同时标记 `@Local` 和其他绑定。
绑定冲突、非法序号、错误的 `@AllArguments` / `@Origin` 类型及非法 `@Thrown` 声明会在匹配前报错，
即使命中数约束允许零命中也不会忽略这些错误。`@FieldValue` 的空白字段名、缺失字段和同名字段歧义也会在匹配前报错。

| 注解 | 读取内容 | 约束 |
| --- | --- | --- |
| `@Argument(index)` | 外围目标方法第 index 个形参 | 从 0 起，不包含 this；long/double 各算一个形参；不依赖 LVT |
| `@This` | 目标实例 | 允许任意参数位置；静态方法和构造方法拒绝；与 Mixin 自身的 this 无关 |
| `@AllArguments` | 全部形参的新 `Object[]` | Kotlin 用 `Array<Any?>`；基本类型装箱，无参时为空数组；修改元素不写回形参 |
| `@Thrown` | 逸出方法的异常对象 | 仅 EXCEPTION_EXIT；接收类型必须兼容 Throwable |
| `@Origin` | 外围目标类名、方法名与 JVM 描述符组成的字符串 | 参数必须为 String；转换时写入常量，不依赖 LVT 或运行时反射 |
| `@FieldValue("name")` | 外围目标类自身声明的字段当前值 | 支持 private 和 static；无继承搜索、自动装箱或字段写回 |

显式绑定不消耗未标注参数的顺序位置，允许重复读取同一形参。未标注参数继续沿用原来的前缀规则；
INVOKE 中先取调用参数前缀，再取目标方法参数前缀。出现 `@This` 后不再另外猜测隐式 receiver。
普通注入读取注入位置的当前参数值，EXCEPTION_EXIT 的形参和 receiver 读取方法入口快照；字段绑定始终读取执行 handler 时的当前值。
同类型重新赋值会读到新值；普通注入位置的参数槽已失效或被复用成不兼容类型时，转换会失败，
不会写出导致 `VerifyError` 的参数读取。`@This` 和实例字段绑定还要求读取值保持入口 receiver 的身份。
绑定校验与 frame 计算共用本次转换的 `ClassHierarchy`；引用类型的 classfile 由入口传入的 `ClassFileSource` 提供，不加载或初始化这些类。缺少必要资源会使转换失败。
基础类型精确匹配，引用和数组允许安全的向上转型；不自动将 `@Argument` 的基础类型装箱成 `Any`。
框架 `CallbackInfo` 仍放首位；首参显式标记 `@Argument` 时，它表示业务形参，即使类型也是 `CallbackInfo`。
省略 `@AsmInject.method` 时，同名候选必须同时满足签名和实际读取槽位的绑定要求；
只有一个兼容候选才会被选中，多个兼容重载仍需显式指定描述符。

```kotlin
@AsmInject(method = "send(JLjava/lang/String;D)V")
fun beforeSend(@Argument(2) ratio: Double, @This service: Any, @Argument(1) text: String) {
    println("service=$service text=$text ratio=$ratio")
}
```

本设计参考 [ByteKit 0.1.7 的 Binding](https://github.com/alibaba/bytekit/blob/15618d8e69934be673f06720a3294e6469b36c8e/bytekit-core/src/main/java/com/alibaba/bytekit/asm/binding/Binding.java)
和 [AtExceptionExit](https://github.com/alibaba/bytekit/blob/15618d8e69934be673f06720a3294e6469b36c8e/bytekit-core/src/main/java/com/alibaba/bytekit/asm/interceptor/annotation/AtExceptionExit.java)，
复用本框架的匹配、命中数和调用生成流程，无需引入 ByteKit 依赖。
ByteKit 的 `Binding.Args` 对应这里的 `@AllArguments`；既有 `Args` 类继续用于 `@ModifyArgs`。
`@Argument` 是在显式绑定模型上补充的按形参序号选择能力。
行号、monitor 和调用点异常尚未适配，不声明与 ByteKit 注解兼容。

### @Origin

用 `@Origin signature: String` 让多目标 handler 自动携带来源，避免手写类名或重载签名。
格式固定为 `包名.类名.方法名(JVM参数描述符)JVM返回描述符`，例如
`example.Service.send(JLjava/lang/String;)V`。嵌套类保留 `$`，描述符内部仍使用 `/`。
取名以转换时的字节码为准；不会恢复混淆前名称，也不包含源码参数名或泛型。

```kotlin
@AsmMixin("example/Service")
object FailureLog {
    @JvmStatic
    @AsmInject(method = "send(JLjava/lang/String;)V", target = InjectionPoint.EXCEPTION_EXIT)
    fun failed(@Origin signature: String, @Thrown failure: Throwable) {
        println("$signature failed: $failure")
    }
}
```

Java 参数写成 `@Origin String signature`。Kotlin 无需专用标记；上例 `@JvmStatic` 只用于选用静态
object handler，普通实例 handler 沿用现有实例调用规则。INVOKE BEFORE/AFTER 与 INVOKE_ASSIGN
取得外围目标方法签名，不是 `At.target` 指向的被调用方法。支持范围与[显式参数绑定](#显式参数绑定)一致，
不支持 inline、INVOKE REPLACE 和 Modify/Redirect/Wrap handler。

设计参考 [Byte Buddy 1.18.8 Advice.Origin](https://github.com/raphw/byte-buddy/blob/b71379ab8a807993174924c5204d9cac17cc47d3/byte-buddy-dep/src/main/java/net/bytebuddy/asm/Advice.java#L13354-L13406)
及其[转换时生成逻辑](https://github.com/raphw/byte-buddy/blob/b71379ab8a807993174924c5204d9cac17cc47d3/byte-buddy-dep/src/main/java/net/bytebuddy/asm/Advice.java#L3305-L3315)。
本框架只提供固定格式 String，不提供模板、Method/Class 反射对象或整套 Advice 协议，也不增加 Byte Buddy 依赖。

### @FieldValue

用 `@FieldValue("state")` 把当前目标类声明的字段值传给 handler，适合日志、校验或统计中仅观察字段的场景。
框架在目标方法内生成 `GETFIELD` / `GETSTATIC`，可以读取 private 字段，不依赖调试信息或运行时反射。
字段必须在本次转换的目标类中按 JVM 名唯一匹配；不搜索父类，不解析 Bean getter，不改变字段访问级别。
同一 Mixin 通过 `@AddField` 添加的字段也可读取；本次转换中任一 Mixin 用 `@AsmDelete` 或 `@RemoveField` 删除绑定字段时都会在转换期失败，避免跨 Mixin 顺序造成悬空 `GETFIELD` / `GETSTATIC`。

```kotlin
@AsmMixin("example/Service")
object StateLog {
    @JvmStatic
    @AsmInject(method = "run()V")
    fun before(@FieldValue("state") state: String?) {
        println("state=$state")
    }
}
```

Java handler 写成 `public static void before(@FieldValue("state") String state)`。
Kotlin 目标的 `private var state: String?` 无需添加 `@JvmField`；绑定按实际 backing field 名查找，
不会调用自定义 getter。只有计算 getter、没有 backing field 的属性不适用；委托属性的存储字段并不等于属性值。
Kotlin `Long` 对应 `J`，`Long?` 对应 `Ljava/lang/Long;`，两者不能混用；引用可空性不改变 JVM 描述符，
可能为 null 的字段应由可空参数接收。引用和数组允许安全上转型，基本类型必须精确匹配，不做自动装箱。

实例字段来自外围目标方法的原 receiver，不能用于静态目标方法或构造器；静态字段可用于这些位置。
INVOKE BEFORE/AFTER 和 INVOKE_ASSIGN 读取外围目标实例，与被调用对象无关。
EXCEPTION_EXIT 使用入口保存的 receiver，读取异常出口时的字段当前值，因此能观察方法内或 finally 中的更新。
支持范围与[显式参数绑定](#显式参数绑定)一致；不支持 inline、INVOKE REPLACE 和 Modify/Redirect/Wrap handler。

绑定只传值，不提供写回协议。替换 handler 的局部变量不会赋值到字段；修改传入对象或数组的内容仍影响原对象。
首参标记此注解时也作为业务字段处理，即使其类型是 `CallbackInfo`。
字段元数据由 `AsmProcessor` 的本次转换上下文提供，不能仅用 `MethodNode` 和底层 `AsmInjectorFactory` 完成此绑定。
普通 handler 仍是运行时方法调用，转换产物运行时必须能加载 Mixin 类及其依赖。

设计参考 [Byte Buddy 1.18.8 Advice.FieldValue](https://github.com/raphw/byte-buddy/blob/b71379ab8a807993174924c5204d9cac17cc47d3/byte-buddy-dep/src/main/java/net/bytebuddy/asm/Advice.java#L13191-L13262)
及其[委托 handler 只读约束](https://github.com/raphw/byte-buddy/blob/b71379ab8a807993174924c5204d9cac17cc47d3/byte-buddy-dep/src/main/java/net/bytebuddy/asm/Advice.java#L2714-L2724)。
这里只采用只读字段参数的思路，不增加 Byte Buddy 依赖，也不宣称支持其写回、动态类型转换或 declaringType 协议。
迁移示例见 [GUIDE：访问私有字段](GUIDE.md#场景-6-访问私有字段)，可执行用例见
[FieldValueBindingTest](../src/test/kotlin/kim/der/relaycn/asm/FieldValueBindingTest.kt)。

### @Local

显式捕获普通 `@AsmInject` handler 参数对应的目标方法局部变量。

当前实现支持在 `TAIL` / `RETURN` 与普通指令点注入的 handler 参数上使用，用于只读捕获当前注入锚点可见的
LocalVariableTable 局部变量。它不会写回局部变量槽位；`INVOKE` / `INVOKE_ASSIGN` 注入按调用点参数协议传参，
不接受 `@Local` 声明。
需要修改局部变量时应使用
`@ModifyVariable`、`@ModifyExpressionValue`、`@Redirect`、`@WrapOperation` 或 `@WrapWithCondition`。

**参数：**

- `value: String = ""` - 局部变量名的简写别名；当 `name` 为空时使用
- `name: String = ""` - LocalVariableTable 中的局部变量名
- `index: Int = -1` - JVM 局部变量槽位；`-1` 表示不按槽位过滤
- `ordinal: Int = -1` - 同类型可见变量的零起始序号；`-1` 要求类型候选唯一

不声明名称或槽位时，按 handler 参数的精确 JVM 类型捕获唯一可见变量；多个候选时用 `ordinal` 选择。
候选按 JVM 槽位升序排列，**包含目标形参**，排除实例方法槽位 0；long/double 各算一个候选，
同一槽位的重复 LVT 记录只计一次。`ordinal` 不等于全局槽位号，也不等于 `@AsmInject.ordinal` 的注入点序号。
例如实例方法里 `input`、`first`、`second` 都为 String 且占槽位 1、2、3 时，`@Local(ordinal = 2)` 捕获 `second`。

类型推断不做向上转型：`@Local value: Any` 只匹配 `Ljava/lang/Object;`，不会匹配 String。
Kotlin `Long` 对应 `J`，`Long?` 对应 `Ljava/lang/Long;`；引用可空性不改变描述符，泛型按擦除后的类型匹配。
Kotlin 编译器生成的同类型临时变量也计入候选；目标改变导致歧义时应显式选择名称、槽位或序号。

显式名称与槽位模式保留引用向上转型规则；同时声明名称与槽位时，两者必须匹配同一个可见变量。
首参显式标记 `@Local` 时视为业务变量，即使类型为 `CallbackInfo` 也不会创建框架回调。
`ordinal >= 0` 不能与 `name` / `value` 或 `index >= 0` 混用，`ordinal < -1` 非法；这些配置错误即使零命中也会报错。
**所有模式均需要目标 class 保留 LocalVariableTable**；没有匹配变量、候选歧义或序号越界时转换失败。
省略 `@AsmInject.method` 时，局部变量不匹配的同名重载会被排除，但多个兼容重载仍需显式方法描述符。
本扩展需要当前开发版；旧版的裸 `@Local` 不支持类型推断。

**示例：**

```kotlin
@AsmInject(method = "format(Ljava/lang/String;)Ljava/lang/String;", target = InjectionPoint.RETURN)
fun afterReturn(
    callback: CallbackInfoReturnable<String>,
    @Local(name = "second") second: String,
    input: String,
) {
    println("input=$input second=$second result=${callback.value}")
}
```

同类型唯一时可简化为 `fun observe(@Local number: Long)`；Java 对应 `void observe(@Local long number)`。
在 Kotlin object 中选用静态 handler 时加 `@JvmStatic`，不需要额外的 Local 专用标记。

类型推断参考 [MixinExtras 0.5.5 Local](https://github.com/LlamaLad7/MixinExtras/blob/b78912113b5b037dfd27d4b651231fd6895243bb/src/main/java/com/llamalad7/mixinextras/sugar/Local.java#L13-L45)
和 [Sponge Mixin 0.8.7 类型序号](https://github.com/SpongePowered/Mixin/blob/4053421aa10aaac6127d969028a29c94fe3054f6/src/main/java/org/spongepowered/asm/mixin/injection/modify/LocalVariableDiscriminator.java#L329-L398)。
这里只借鉴选择方式：不提供 LocalRef 写回、`argsOnly` 或缺失 LVT 的重建，不声明与上游注解兼容。

## 工具类

### AsmBytecodeDump

转换后字节码调试导出工具。用于排查 Mixin 是否生效、注入点是否命中、参数映射是否正确。

该工具只做只读导出，不会修改输入字节码，也不会注册或触发任何转换。

#### 方法

##### `writeClassFile(classfileBuffer: ByteArray, outputPath: Path): Path`

将 classfile 字节码写出为 `.class` 文件。父目录不存在时会自动创建，已存在文件会被覆盖。

**参数：**

- `classfileBuffer`: 原始或转换后的 classfile 字节码；不得为空
- `outputPath`: 目标文件路径

**返回：**

- 实际写出的路径

##### `writeClassFile(className: String, classfileBuffer: ByteArray, outputDirectory: Path): Path`

按目标类 internal name 写出 `.class` 文件。`className` 接受 `com/example/Target` 或 `com.example.Target`。

**参数：**

- `className`: 目标类 internal name 或 binary name
- `classfileBuffer`: 原始或转换后的 classfile 字节码
- `outputDirectory`: 导出根目录

**返回：**

- 实际写出的路径，例如 `build/asm-dump/com/example/Target.class`

##### `toText(classfileBuffer: ByteArray, parsingOptions: Int = 0): String`

将 classfile 字节码格式化为 ASM Trace 文本，适合快速核对方法签名与指令序列。

**参数：**

- `classfileBuffer`: 原始或转换后的 classfile 字节码
- `parsingOptions`: 传给 `ClassReader.accept` 的读取标志，默认 `0`

**返回：**

- Trace 文本

##### `writeText(classfileBuffer: ByteArray, outputPath: Path, parsingOptions: Int = 0): Path`

将 ASM Trace 文本写出到文件。

**示例：**

```kotlin
val transformed = processor.transform(className, classBytes, source)
AsmBytecodeDump.writeClassFile(className, transformed, Path.of("build/asm-dump"))
println(AsmBytecodeDump.toText(transformed))
```

### CallbackInfo

回调信息类，用于在注入的方法中控制目标方法的执行流程。

#### 方法

##### `cancel()`

取消方法的继续执行。该方法只能在可取消回调上调用；未声明 `cancellable = true` 的普通 `@AsmInject`
调用会抛出 `IllegalStateException`。当前实际提前返回分支由 `HEAD`、`TAIL` 与普通 `INVOKE` / `INVOKE_ASSIGN`
的 `BEFORE` / `AFTER` 注入支持。

**示例：**

```kotlin
callback.cancel()
```

##### `isCancelled(): Boolean`

检查是否已取消。

**返回：**

- `Boolean`: 是否已取消

**示例：**

```kotlin
if (callback.isCancelled()) {
    return
}
```

##### `isCancellable(): Boolean`

检查当前回调是否允许取消。该方法只反映注入点声明的可取消能力，不表示 handler 已经请求取消；判断是否已请求取消应使用 `isCancelled()`。

**返回：**

- `Boolean`: 是否允许调用 `cancel()` 或通过 `setReturnValue(...)` 触发提前返回

**示例：**

```kotlin
if (callback.isCancellable()) {
    callback.cancel()
}
```

##### `getReturnValue<T>(): T?`

获取返回值。

**类型参数：**

- `T`: 返回类型

**返回：**

- `T?`: 返回值，如果未设置则返回 null

**示例：**

```kotlin
val value = callback.getReturnValue<String>()
```

##### `setReturnValue(value: Any?)`

设置返回值（仅在支持返回值修改的注入点有效）。当回调来自 `cancellable = true` 的 `HEAD`、`TAIL`
或普通 `INVOKE` / `INVOKE_ASSIGN` 的 `BEFORE` / `AFTER` 注入时，
该方法也会标记取消，使目标方法提前返回该值；普通 `RETURN` 与非 `void` `TAIL` 注入中的非可取消回调只会改写当前返回点。
引用类型返回值可以设置为 `null`，并会作为明确的新返回值写回。

**参数：**

- `value`: 返回值

**示例：**

```kotlin
callback.setReturnValue("new value")
```

#### 伴生对象方法

##### `cancellable(): CallbackInfo`

创建可取消的回调信息。

**返回：**

- `CallbackInfo`: 已调用 `cancel()` 的回调信息

**示例：**

```kotlin
val callback = CallbackInfo.cancellable()
```

##### `returnable(returnValue: Any?): CallbackInfo`

创建带返回值的回调信息。

**参数：**

- `returnValue`: 返回值

**返回：**

- `CallbackInfo`: 带返回值的回调信息

**示例：**

```kotlin
val callback = CallbackInfo.returnable("value")
```

### CallbackInfoReturnable<T>

带目标返回值类型的回调信息类，用于在非 `void` 目标方法的 `@AsmInject` handler 中读取或替换返回值。
它继承自 `CallbackInfo`，因此可直接使用 `cancel()`、`isCancelled()`、`isCancellable()`、`getReturnValue()` 与 `setReturnValue(...)`。

#### 构造函数

```kotlin
CallbackInfoReturnable<T>(returnValue: T? = null, cancellable: Boolean = false)
```

**参数：**

- `returnValue: T? = null` - 初始返回值；RETURN 与非 `void` TAIL 注入会在 handler 调用前预置原始返回值
- `cancellable: Boolean = false` - 是否允许取消目标方法

#### 属性

##### `value: T?`

当前返回值。该属性等价于 `getTypedReturnValue()` / `setTypedReturnValue(value)`，适合 Kotlin handler 用属性语法读取或写入返回值。当前回调可取消时，写入该属性会与 `setReturnValue(...)` 一样自动标记取消。

#### 方法

##### `getTypedReturnValue(): T?`

获取带类级泛型标注的返回值。该方法等价于 `getReturnValue<T>()`，适合调用点缺少类型推断上下文时使用。

**返回值：**

- `T?`: 当前保存的返回值；类型不匹配或值为 `null` 时返回 `null`

##### `setTypedReturnValue(value: T?)`

设置带类级泛型标注的新返回值。该方法等价于 `setReturnValue(value)`，但参数类型为 `T?`，适合 Kotlin handler 保持返回值类型提示。

##### `getReturnValueZ/B/C/D/F/I/J/S()`

按 JVM 基础类型后缀读取返回值，命名兼容 Mixin 的 typed getter 习惯。当前值不是对应类型时返回该基础类型默认值；数值类型会按目标基础类型转换。

**示例：**

```kotlin
@AsmInject(method = "value()Ljava/lang/String;", target = InjectionPoint.RETURN)
fun onReturn(callback: CallbackInfoReturnable<String>) {
    callback.value = "${callback.value} patched"
}
```

### Args

`Args` 是 `@ModifyArgs` handler 接收的调用参数容器，用于读取和改写匹配方法调用、构造器调用或 `invokedynamic` 调用的整组参数。

索引按目标调用描述符中的参数声明顺序计算，不包含实例方法调用的 receiver。构造器调用只包含构造器参数，不包含未初始化 receiver；`invokedynamic` 调用没有 receiver。
Kotlin handler 可使用 `args[index]` / `args[index] = value` 下标语法，也可通过 `args.size` 属性读取参数数量。
需要一次替换整组参数时，可调用 `args.setAll(...)`；该方法会先校验新值数量与参数数量一致，数量不匹配时抛出 `IllegalArgumentException` 且不会部分写入。
`Args` 实现了 `Iterable<Any?>`，因此支持 `for (value in args)`，也可使用 `joinToString`、`map` 等标准集合扩展。

#### 属性

##### `size: Int`

当前调用点的方法参数数量，等价于 `size()`。

#### 方法

##### `size(): Int`

返回当前调用点的方法参数数量。

##### `get<T>(index: Int): T`

读取指定位置的参数。

**参数：**

- `index`: 参数索引，从 0 开始

**返回：**

- `T`: 指定位置的参数值

**异常：**

- `IndexOutOfBoundsException`: `index` 不在参数范围内
- `ClassCastException`: 调用方指定的泛型类型与实际值不兼容

##### `set(index: Int, value: Any?)`

改写指定位置的参数。容器不会在写入时执行类型检查；如果写入值与原调用参数类型不兼容，后续字节码恢复调用参数时会抛出 `ClassCastException` 或拆箱异常。

**参数：**

- `index`: 参数索引，从 0 开始
- `value`: 新参数值；必须与原调用参数类型兼容

##### `setAll(vararg newValues: Any?)`

批量改写整组参数。该方法会先校验新值数量与当前参数数量一致，再写入底层参数数组；数量不匹配时抛出 `IllegalArgumentException`，并且不会发生部分写入。

**参数：**

- `newValues`: 新参数组；数量必须等于 `args.size`

**异常：**

- `IllegalArgumentException`: 新值数量与当前参数数量不一致

##### `toArray(): Array<Any?>`

返回底层可变参数数组。该数组主要供注入器生成的字节码读取修改后的参数使用，调用方直接修改它会影响当前容器内容。

**示例：**

```kotlin
@ModifyArgs(method = "target()V", at = At(value = InjectionPoint.INVOKE, target = "join(Ljava/lang/String;I)V"))
fun rewriteArgs(args: Args) {
    check(args.size == 2)
    val oldValues = args.joinToString(separator = "|")
    args.setAll(args.get<String>(0).trim(), args.get<Int>(1) + oldValues.length)
}
```

### Operation

`Operation<T>` 是 `@WrapOperation` 与 `@WrapMethod` handler 接收的原始操作句柄，用于按需调用、跳过或多次执行被包裹的原操作。

不同注入点的 `call(...)` 参数形态与原操作栈参数一致：实例方法调用和 `GETFIELD` 读取需要把 receiver 作为第一个参数；静态方法调用、`GETSTATIC` 读取、构造器调用、`invokedynamic` 调用、数组访问、局部变量读写、类型转换、类型判断、条件跳转、switch、常量读取和抛异常点各自使用对应的参数形态。`@WrapMethod` 包裹实例目标方法时 receiver 已绑定到 `Operation` 内部，调用 `call(...)` 时只传目标方法参数。

#### 方法

##### `call(vararg args: Any?): T`

执行原始操作并返回原始操作结果。框架生成的方法操作使用目标类权限解析的方法句柄，保留 `super` / 接口默认方法分派，直接传播目标异常；`@WrapMethod` 同样直接传播原异常。
动态调用保留目标类中的原 `invokedynamic` 指令，由 JVM 链接和管理 CallSite，跳过 `operation.call()` 不会执行原 bootstrap。
兼容的反射构造入口及构造器操作仍可能把目标异常包装为 `java.lang.reflect.InvocationTargetException`。

框架方法操作按调用点复用，不在全局缓存类加载器或目标实例。`@WrapMethod` 保留公开方法的参数、方法注解与类型注解。
直接使用低层 `WrapOperationInjector` / `AsmInjectorFactory` 包裹动态调用时，必须使用带目标 `ClassNode` 的重载。
框架为句柄调用自动将旧 class 文件提升到所需的最低版本（Java 7）；不影响 Java 11+ 的运行要求。
低层不带 `ClassNode` 的兼容入口无法更新 class 头，调用方须保证 class 版本至少为 Java 7。
`@WrapMethod` 及动态调用包裹会增加辅助方法，须在初次加载或离线转换时应用；JVM retransform/redefine 不允许首次添加这些方法。

**参数：**

- `args`: 原始操作参数；参数数量和顺序必须符合被包裹操作的形态

**返回：**

- `T`: 原始操作返回值

**异常：**

- `IllegalArgumentException`: 参数数量或参数类型不符合原操作形态
- `ReflectiveOperationException`: 目标方法、构造器或字段无法解析，或反射调用失败

**示例：**

```kotlin
@WrapOperation(method = "target()Ljava/lang/String;", at = At(value = InjectionPoint.INVOKE, target = "load()Ljava/lang/String;"))
fun wrapLoad(operation: Operation<String>): String {
    return operation.call().trim()
}
```

### InjectionPoint

注入点枚举，定义代码注入的位置。

**值：**

- `HEAD` - 方法开头
- `TAIL` - 方法结尾（所有 RETURN 之前）
- `RETURN` - 返回前（每个 RETURN 之前）
- `INVOKE` - 方法调用前
- `INVOKE_ASSIGN` - 方法调用后
- `INVOKE_STRING` - 带直接字符串常量实参的方法调用前
- `FIELD` - 字段访问前
- `FIELD_ASSIGN` - 字段赋值前
- `LOAD` - 局部变量读取前
- `STORE` - 局部变量写入后
- `NEW` - NEW 操作前
- `CAST` - 类型转换后
- `INSTANCEOF` - instanceof 判断指令
- `JUMP` - 跳转指令
- `SWITCH` - switch 选择值
- `CONSTANT` - 常量表达式
- `THROW` - 抛出异常前
- `EXCEPTION_EXIT` - 异常经原 catch/finally 后逸出方法前，仅用于非内联 `@AsmInject`
- `ARRAY_LENGTH` - 裸数组长度结果

普通 `@AsmInject(INVOKE_ASSIGN)` 复用调用点注入器，可匹配普通方法调用、构造器调用或 `invokedynamic` 调用，但默认在匹配调用完成后插入 handler；如果需要调用前注入，应使用普通 `@AsmInject(INVOKE)`。
`invokedynamic` 调用没有 receiver，目标按 bootstrap owner、动态调用名或 bootstrap 方法名，以及动态调用点描述符匹配。
普通 `@AsmInject(INVOKE_STRING)` 使用指令点注入器，只观察普通方法调用实参中的直接 `LDC String`，必须通过 `At.target` 指定普通方法调用，并通过 `args = ["ldc=value"]` 或 `["string=value"]` 指定字符串常量；它不会接收或替换该字符串，也不会匹配局部变量、字符串拼接、方法返回值或 `invokedynamic`。`@ModifyArg(INVOKE)`、`@ModifyArgs(INVOKE)`、`@Redirect(INVOKE)`、`@WrapOperation(INVOKE)`、`@WrapWithCondition(INVOKE/INVOKE_ASSIGN)` 与 `@ModifyExpressionValue(INVOKE/INVOKE_ASSIGN)` 可用同样的 `args` 过滤调用参数直接来自指定字符串常量的候选，过滤后再计算 `ordinal` 与命中数。
`@ModifyExpressionValue` 会把 `INVOKE` / `INVOKE_ASSIGN` 解释为“匹配调用完成后的返回值”；省略调用目标时，会按 handler 首参与返回类型筛选兼容的非 `void` 调用返回；把
`FIELD` 解释为“匹配字段读取完成后的字段值”，当 `args = ["array=get"]` 时解释为“匹配数组元素读取
完成后的元素值”，当 `args = ["array=length"]` 时解释为“匹配字段数组长度值”，把 `FIELD_ASSIGN` 解释为“匹配字段写入前的待写入值”，当 `FIELD_ASSIGN + args = ["array=set"]` 时解释为“匹配数组元素写入前的待写入元素值”，把 `ARRAY_LENGTH` 解释为“匹配任意裸 `ARRAYLENGTH` 指令产生的 `Int` 长度结果”，把 `NEW` 解释为“匹配对象构造完成后的实例”，把 `CAST` 解释为“匹配
`CHECKCAST` 完成后的对象表达式值”，把 `INSTANCEOF` 解释为“匹配类型判断后的 boolean 结果”，把 `LOAD` 解释为“匹配局部变量读取表达式值”，把 `STORE` 解释为“匹配局部变量写入前的待写入表达式值”，把 `JUMP` 解释为“匹配条件跳转的 boolean 分支结果”，把 `SWITCH` 解释为“匹配 `tableswitch` / `lookupswitch` 消费前的 `Int` selector”。`@ModifyReceiver(INVOKE)` 可用 `At.args` 中唯一的 `ldc=<string>` 或 `string=<string>` 按调用参数直接字符串来源过滤候选，但不会匹配 receiver 本身。`@ModifyReceiver` 会把 `INVOKE`
解释为“匹配实例调用前的 receiver 改写”，把 `FIELD` 解释为“匹配实例字段读取前的 receiver 改写”，
把 `FIELD_ASSIGN` 解释为“匹配实例字段写入前的 receiver 改写”。`@WrapOperation` 会把 `INVOKE` 解释为“用可调用原操作的
handler 替换匹配方法调用或构造器创建表达式”，把 `FIELD` 解释为“用可读取原字段值、数组元素值或字段来源数组长度的 handler 替换匹配读取”，
把 `FIELD_ASSIGN` 解释为“用可执行原字段写入或数组元素写入的 handler 替换匹配写入”，把 `ARRAY_LENGTH` 解释为“用可读取原长度的 handler 替换裸 `ARRAYLENGTH`”，把 `NEW` 解释为“用可执行原构造过程的 handler 替换匹配构造表达式”，把 `CAST` 解释为“用可执行原类型转换的 handler 替换匹配 `CHECKCAST`”，把 `INSTANCEOF` 解释为“用可执行原类型判断的 handler 替换匹配类型判断”，把 `LOAD` 解释为“用可返回原读取值的 handler 替换匹配局部变量读取表达式”，把 `STORE` 解释为“用可返回原待写入值的 handler 替换匹配局部变量待写入表达式”，把 `JUMP` 解释为“用可返回原分支结果的 handler 替换匹配条件跳转”，把 `SWITCH` 解释为“用可返回原 selector 的 handler 替换匹配 switch selector”，把 `CONSTANT` 解释为“用可读取原常量的 handler 替换匹配常量加载”，把 `THROW` 解释为“用可返回原异常对象的 handler 替换即将抛出的异常”。
`@WrapWithCondition` 会把 `INVOKE` 解释为“匹配普通方法调用或 `invokedynamic` 调用前的条件判断”，把 `FIELD`
解释为“匹配字段读取结果后的条件判断”；当 `FIELD + args = ["array=get"]` 时解释为“匹配数组元素读取结果后的条件判断”，
当 `FIELD + args = ["array=length"]` 时解释为“匹配字段来源数组长度读取结果后的条件判断”，把 `FIELD_ASSIGN`
解释为“匹配字段写入或数组元素写入前的条件判断”，把 `ARRAY_LENGTH` 解释为“匹配裸 `ARRAYLENGTH` 结果后的条件判断”，把 `INVOKE_ASSIGN` 解释为“匹配调用完成后的返回值条件判断”，把 `LOAD` 解释为“匹配局部变量读取结果后的条件判断”，把 `STORE` 解释为“匹配局部变量写入前的条件判断”，把 `NEW` 解释为“匹配构造完成后的对象表达式条件判断”，把 `CAST` 解释为“匹配类型转换结果后的条件判断”，把 `INSTANCEOF` 解释为“匹配类型判断结果后的条件判断”，把 `CONSTANT` 解释为“匹配常量加载结果后的条件判断”，把 `JUMP` 解释为“匹配条件跳转分支结果前的条件判断”，把 `SWITCH` 解释为“匹配 switch selector 前的条件判断”，把 `THROW` 解释为“匹配即将抛出的异常前的条件判断”。普通 `@AsmInject(INVOKE_STRING/FIELD/FIELD_ASSIGN/LOAD/STORE/CAST/INSTANCEOF/JUMP/SWITCH/CONSTANT/THROW/ARRAY_LENGTH)`
使用指令点注入器，支持 `Shift.BEFORE` 与 `Shift.AFTER`，并支持 `At.by` 按真实字节码指令数移动插入锚点；
普通 `@AsmInject(NEW)` 只支持
`Shift.BEFORE`；`Shift.REPLACE` 仍按匹配前观察插入处理，且不支持 `At.by`。普通 `@AsmInject(INVOKE_STRING/FIELD/FIELD_ASSIGN/LOAD/STORE/NEW/CAST/INSTANCEOF/JUMP/SWITCH/CONSTANT/THROW/ARRAY_LENGTH)` 可用 `Slice`
把候选指令限制在一段 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界内；普通 `@AsmInject(INVOKE_STRING)` 只作为直接字符串常量实参调用点附近的观察 hook，
不会把字符串实参传给 handler，也可以用
`at.args = ["ldc=value"]` 或 `["string=value"]` 按调用实参中的直接 `LDC String` 过滤。`@ModifyArg(INVOKE)`、
`@ModifyArgs(INVOKE)`、`@Redirect(INVOKE)`、`@WrapOperation(INVOKE)`、`@WrapWithCondition(INVOKE/INVOKE_ASSIGN)` 与
`@ModifyExpressionValue(INVOKE/INVOKE_ASSIGN)` 使用同样格式过滤直接字符串实参调用点，但分别继续替换选中参数、参数组、调用本身、操作包裹、条件包裹或调用返回表达式。普通 `@AsmInject(LOAD/STORE)` 只作为局部变量读写指令附近的观察 hook，
不会自动把局部变量值传给 handler；只读观察同作用域局部变量时可显式使用 `@Local`，也可以用
`at.args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 变量名过滤。需要只替换本次读取表达式值时使用 `@ModifyExpressionValue(LOAD)`，需要改写本次写入前栈值并让原 `xSTORE` 继续写入时使用 `@ModifyExpressionValue(STORE)`，需要保留可调用原读取值的操作句柄时使用 `@WrapOperation(LOAD)`，需要保留可调用待写入值的操作句柄并让原 `xSTORE` 继续写入 handler 返回值时使用 `@WrapOperation(STORE)`，需要读取并写回变量值时使用 `@ModifyVariable`。
普通 `@AsmInject(NEW)` 只观察对象创建指令，不接收构造完成后的对象；只需要按额外条件决定是否保留构造结果时使用 `@WrapWithCondition(at = At(value = InjectionPoint.NEW, target = "..."))`，handler 首参接收构造完成后的引用，返回 `false` 会把本次构造表达式替换为 `null`。
普通 `@AsmInject(CAST)` 只在匹配类型转换指令前后插入 handler，不接收也不替换转换结果；需要替换类型转换时使用 `@Redirect`，需要按需调用原转换时使用 `@WrapOperation`，只需要改写转换结果时使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.CAST, target = "..."))`，只需要按额外条件决定是否保留转换结果时使用 `@WrapWithCondition(at = At(value = InjectionPoint.CAST, target = "..."))`。普通 `@AsmInject(INSTANCEOF)` 只在匹配类型判断指令前后插入 handler，不接收也不修改 boolean 结果；需要替换类型判断时使用 `@Redirect`，需要按需调用原判断时使用 `@WrapOperation`，只需要改写类型判断结果时使用
`@ModifyExpressionValue(at = At(value = InjectionPoint.INSTANCEOF, target = "..."))`，只需要按额外条件决定是否保留原判断结果时使用 `@WrapWithCondition(at = At(value = InjectionPoint.INSTANCEOF, target = "..."))`。普通 `@AsmInject(JUMP)` 只观察跳转指令位置，不接收条件栈值或改写跳转目标；`At.target` 可省略，也可写 `IFEQ`、`IF_ICMPGT` 或数字操作码过滤；需要直接替换条件跳转分支结果时使用 `@Redirect(at = At(value = InjectionPoint.JUMP, target = "..."))`，需要保留原条件结果并改写新结果时使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.JUMP, target = "..."))`，需要保留可调用原分支结果的操作句柄时使用 `@WrapOperation(at = At(value = InjectionPoint.JUMP, target = "..."))`，只需要按额外条件决定是否保留原跳转时使用 `@WrapWithCondition(at = At(value = InjectionPoint.JUMP, target = "..."))`。普通 `@AsmInject(SWITCH)` 只观察 `tableswitch` / `lookupswitch` 指令位置，不接收或改写 selector，且不支持 `At.target`；需要直接替换 switch selector 时使用 `@Redirect(at = At(value = InjectionPoint.SWITCH))`，需要保留原 switch 指令并改写 selector 时使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.SWITCH))`，需要保留可调用原 selector 的操作句柄时使用 `@WrapOperation(at = At(value = InjectionPoint.SWITCH))`，只需要按额外条件决定是否保留原 selector 时使用 `@WrapWithCondition(at = At(value = InjectionPoint.SWITCH))`。普通 `@AsmInject(THROW)` 只观察抛异常位置，不接收异常对象；需要直接替换异常对象时使用 `@Redirect(at = At(value = InjectionPoint.THROW, target = "..."))`，需要保留原 `ATHROW` 并改写异常对象时使用 `@ModifyExpressionValue(at = At(value = InjectionPoint.THROW, target = "..."))`，需要保留可调用原异常对象的操作句柄时使用 `@WrapOperation(at = At(value = InjectionPoint.THROW, target = "..."))`，只需要按条件决定是否保留原抛出时使用 `@WrapWithCondition(at = At(value = InjectionPoint.THROW, target = "..."))`。普通 `@AsmInject(CONSTANT)` 的 `BEFORE` / `AFTER` 只观察常量加载位置，不接收常量值；`Shift.REPLACE` 会删除原常量加载，并把 handler 返回值作为新的常量表达式值。`At.target` 可省略，也可写常量文本过滤。

### At

用于指定精确的注入位置。

**参数：**

- `value: InjectionPoint = InjectionPoint.HEAD` - 注入点类型
- `target: String = ""` - 目标方法、字段或类型签名
- `shift: Shift = Shift.BEFORE` - 偏移方向
- `by: Int = 0` - 额外偏移量；当前普通 `@AsmInject(INVOKE_STRING/FIELD/FIELD_ASSIGN/LOAD/STORE/CAST/INSTANCEOF/JUMP/SWITCH/CONSTANT/THROW/ARRAY_LENGTH)` 支持按真实字节码指令数正负移动锚点
- `args: Array<String> = []` - 附加定位参数；`@Redirect` 当前支持 `array=get`、`array=set`、
  `array=length`，以及 `LOAD` / `STORE` 的 `index=N`、`var=N` 与 `name=localName` 局部变量过滤，其中 `array=get` / `array=length` 需配合 `FIELD`，`array=set` 需配合 `FIELD_ASSIGN`；`@WrapOperation` 当前支持 `array=get`、`array=set`、`array=length`，以及 `LOAD` / `STORE` 的 `index=N`、`var=N` 与 `name=localName` 局部变量过滤；`@WrapWithCondition` 当前支持 `array=get`、`array=length`、`array=set` 与 `LOAD` / `STORE` 的 `index=N`、`var=N`、`name=localName` 局部变量过滤，其中 `array=get` / `array=length` 需配合 `FIELD`，`array=set` 需配合 `FIELD_ASSIGN`；`@ModifyExpressionValue` 当前支持 `array=get`、`array=set`
  与 `array=length`，以及 `LOAD` / `STORE` 的 `index=N`、`var=N` 与 `name=localName` 局部变量过滤，其中 `array=get` / `array=length` 需配合 `FIELD`，`array=set` 需配合 `FIELD_ASSIGN`，`ARRAY_LENGTH` 不需要附加参数；普通 `@AsmInject(ARRAY_LENGTH)` 不使用附加参数；普通 `@AsmInject(INVOKE_STRING)` 当前必须且只能声明一个 `ldc=<string>` 或 `string=<string>` 直接字符串常量实参过滤；`@ModifyArg(INVOKE)`、`@ModifyArgs(INVOKE)`、`@Redirect(INVOKE)`、`@WrapOperation(INVOKE)`、`@WrapWithCondition(INVOKE/INVOKE_ASSIGN)` 与 `@ModifyExpressionValue(INVOKE/INVOKE_ASSIGN)` 可选声明同样格式的直接字符串实参过滤；普通 `@AsmInject(LOAD/STORE)` 当前支持 `index=N`、`var=N` 与 `name=localName`

**`target` 格式：**

- `INVOKE`: `owner.name(desc)`、`owner/name(desc)` 或 `name(desc)`，owner 可使用 JVM internal name 或 Java binary name，例如 `java/lang/String.trim()Ljava/lang/String;` 或 `java.lang.String.trim()Ljava/lang/String;`
- `INVOKE_STRING`: `owner.name(desc)` 或 `owner/name(desc)`，并通过唯一一个 `args = ["ldc=value"]` 或 `["string=value"]` 匹配调用实参中的直接字符串常量；只支持普通方法调用，owner 必填
- `FIELD`: `owner.field:desc`、`field:desc` 或 `field`，字段名必填，例如 `com/example/Target.name:Ljava/lang/String;`
- `FIELD_ASSIGN`: 与 `FIELD` 相同，但只匹配 `PUTFIELD` / `PUTSTATIC`
- `NEW`: 类型 internal name 或 binary name，例如 `java/lang/StringBuilder` 或 `java.lang.StringBuilder`
- `CAST`: 类型 internal name 或 binary name，例如 `java/lang/String` 或 `java.lang.String`
- `INSTANCEOF`: 类型 internal name 或 binary name，例如 `java/lang/String` 或 `java.lang.String`
- `LOAD`: 不使用 `target`；可通过 `args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 名称过滤
- `STORE`: 不使用 `target`；可通过 `args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 按 JVM 局部变量槽位或 LocalVariableTable 名称过滤
- `JUMP`: 跳转操作码名或数字操作码，例如 `IFEQ`、`IF_ICMPGT` 或 `153`；普通 `@AsmInject(JUMP)` 省略时匹配所有跳转，`@Redirect(JUMP)`、`@ModifyExpressionValue(JUMP)`、`@WrapOperation(JUMP)` 与 `@WrapWithCondition(JUMP)` 省略时只匹配切片内全部条件跳转
- `SWITCH`: 不使用 `target`；匹配 `tableswitch` 与 `lookupswitch`
- `CONSTANT`: 常量文本；类字面量可写 internal name 或 binary name，方法类型常量写 JVM 方法描述符；普通 `@AsmInject(CONSTANT)`、`@Redirect(CONSTANT)`、`@WrapOperation(CONSTANT)`、`@WrapWithCondition(CONSTANT)` 与 `@ModifyExpressionValue(CONSTANT)` 可省略目标以匹配或推断常量
- `THROW`: 通常不需要 `target`，匹配 `ATHROW`；普通 `@AsmInject`、`@Redirect`、`@WrapOperation`、`@WrapWithCondition` 与 `@ModifyExpressionValue` 可用类型 internal name 或 binary name 只匹配直接构造后抛出的同类型异常
- `ARRAY_LENGTH`: 不使用 `target` 或 `args`；普通 `@AsmInject(ARRAY_LENGTH)`、`@Redirect(ARRAY_LENGTH)`、`@WrapOperation(ARRAY_LENGTH)`、`@WrapWithCondition(ARRAY_LENGTH)` 与 `@ModifyExpressionValue(ARRAY_LENGTH)` 直接匹配裸 `ARRAYLENGTH` 指令

`@Redirect` 可在 `FIELD` 目标上使用 `args = ["array=get"]` 或 `args = ["array=length"]`，在 `FIELD_ASSIGN` 目标上使用 `args = ["array=set"]`，
把目标字段解释为产生数组引用的字段，并重定向紧随其后的数组元素读取、`ARRAYLENGTH` 或数组元素写入。若不需要限定字段来源，`@Redirect(ARRAY_LENGTH)` 可直接匹配裸 `ARRAYLENGTH`，不使用 `At.target` 或 `At.args`，handler 接收 `Any` / `Object` 数组引用并返回 `Int`。`@Redirect(LOAD)` 可用 `args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 重定向指定 JVM 局部变量槽位或 LocalVariableTable 变量名的本次读取值，只替换这一次读取结果，不写回槽位；`@Redirect(STORE)` 可用同样的槽位或名称过滤改写 `xSTORE` 消费前的待写入栈顶值，返回值交给原 `xSTORE` 继续写入槽位。`@WrapOperation`
可使用 `FIELD + array=get` 包裹数组元素读取，使用 `FIELD_ASSIGN + array=set` 包裹数组元素写入，使用 `FIELD + array=length` 包裹字段来源数组长度读取；也可使用 `ARRAY_LENGTH` 包裹裸 `ARRAYLENGTH`，handler 接收 `Any` / `Object` 数组引用与 `Operation<Int>`，`operation.call(array)` 返回原始长度。也可使用 `LOAD` 与 `args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 包裹指定 JVM 局部变量槽位或 LocalVariableTable 变量名的本次读取值，handler 接收 `xLOAD` 读取出的栈顶表达式值与 `Operation<T>`，`operation.call(original)` 返回传入的原读取值，handler 返回值只替换这一次读取结果，不写回槽位；使用 `STORE` 与同样的槽位或名称过滤包裹 `xSTORE` 消费前的待写入栈顶值，handler 返回值交给原 `xSTORE` 继续写入槽位。名称过滤依赖目标 class 保留调试变量表，缺失时不会命中。
`@ModifyExpressionValue` 可在 `FIELD_ASSIGN` 目标上改写 `PUTFIELD` / `PUTSTATIC` 消费前的字段待写入值。也可在 `FIELD` 目标上使用 `args = ["array=get"]`，改写紧随目标数组字段后的数组元素读取值；在 `FIELD_ASSIGN` 目标上使用 `args = ["array=set"]`，改写紧随目标数组字段后的 `xASTORE` 待写入元素值；或使用 `FIELD + args = ["array=length"]`，改写紧随目标数组字段后的 `ARRAYLENGTH` 结果。若不需要限定字段来源，可使用 `At(value = InjectionPoint.ARRAY_LENGTH)` 改写任意裸 `ARRAYLENGTH` 的 `Int` 结果，不使用 `At.target` 或 `At.args`。`@ModifyExpressionValue(LOAD)` 可用 `args = ["index=N"]`、`["var=N"]` 或 `["name=localName"]` 改写指定槽位或 LocalVariableTable 变量名的本次 `xLOAD` 读取表达式值，不写回局部变量槽位；`@ModifyExpressionValue(STORE)` 可用同样的槽位或名称过滤改写 `xSTORE` 消费前的待写入栈顶值，返回值交给原 `xSTORE` 继续写入槽位。名称过滤依赖目标 class 保留调试变量表，缺失时不会命中。
普通 `@AsmInject(ARRAY_LENGTH)` 可观察裸 `ARRAYLENGTH` 指令，不接收数组引用或长度值，不替换长度结果，并且不使用 `At.target` 或 `At.args`；字段来源数组长度仍使用 `FIELD + args = ["array=length"]`。需要读取或改写裸数组长度时，应使用 `@Redirect`、`@WrapOperation`、`@WrapWithCondition` 或 `@ModifyExpressionValue`。
普通 `@AsmInject(LOAD/STORE)` 可使用 `args = ["index=N"]` 或 `args = ["var=N"]`，只在 JVM 局部变量槽位 `N`
的 `xLOAD` / `xSTORE` 指令附近插入 handler；也可使用 `args = ["name=localName"]` 按 LocalVariableTable 名称匹配变量生命周期内的读写点。名称过滤依赖目标 class 保留调试变量表，缺失时不会命中。这些普通观察 hook 不会自动把槽位值传入 handler，也不会写回槽位；只读读取同作用域局部变量时可在 handler 参数上显式使用 `@Local`。
普通 `@AsmInject(INVOKE_STRING)` 必须且只能使用一个 `args = ["ldc=value"]` 或 `args = ["string=value"]`。它只匹配直接加载的字符串常量，不追踪局部变量、拼接结果、方法返回值或 `invokedynamic` 生成的字符串。

字符串过滤在转换时选中整条调用指令。至少一个固定位置的实参必须在所有可达路径上都直接来自指定的 `LDC String`。例如两个分支共用 `send(if (flag) "a" else "b")` 的调用指令时，`ldc=a` 不会命中，也不会占用 `ordinal`。两条路径都直接加载 `"a"` 时可以命中。分析也将异常处理入口作为独立来源，不会把异常对象合流误认成该常量。与 [Mixin 0.8.7 的 BeforeStringInvoke](https://github.com/SpongePowered/Mixin/blob/0.8.7/src/main/java/org/spongepowered/asm/mixin/injection/points/BeforeStringInvoke.java) 对照，本框架通过 ASM 操作数栈来源判断，还支持多实参及非 void 调用。

`@ModifyArg(INVOKE)`、`@ModifyArgs(INVOKE)`、`@ModifyReceiver(INVOKE)`、`@Redirect(INVOKE)`、`@WrapOperation(INVOKE)`、`@WrapWithCondition(INVOKE/INVOKE_ASSIGN)` 与 `@ModifyExpressionValue(INVOKE/INVOKE_ASSIGN)` 的直接字符串实参过滤同样只检查调用参数来源，不匹配 receiver；过滤值按 `ldc=` / `string=` 后的完整文本精确匹配，前后空格不会被修剪；配置多个 `args` 或未知前缀会在转换阶段失败。

**示例：**

```kotlin
At(
    value = InjectionPoint.INVOKE,
    target = "java/lang/System.println(Ljava/lang/String;)V",
    shift = Shift.AFTER
)
```

### Shift

注入位置偏移枚举。

**值：**

- `BEFORE` - 在目标之前
- `AFTER` - 在目标之后
- `REPLACE` - 替换目标

### Slice

用于定义查找范围。当前普通 `@AsmInject(target = InjectionPoint.INVOKE / InjectionPoint.INVOKE_STRING / InjectionPoint.FIELD / InjectionPoint.FIELD_ASSIGN / InjectionPoint.LOAD / InjectionPoint.STORE / InjectionPoint.NEW / InjectionPoint.CAST / InjectionPoint.INSTANCEOF / InjectionPoint.JUMP / InjectionPoint.SWITCH / InjectionPoint.CONSTANT / InjectionPoint.ARRAY_LENGTH / InjectionPoint.THROW)`、`@Redirect(at.value = InjectionPoint.INVOKE / InjectionPoint.FIELD / InjectionPoint.FIELD_ASSIGN / InjectionPoint.ARRAY_LENGTH / InjectionPoint.LOAD / InjectionPoint.STORE / InjectionPoint.NEW / InjectionPoint.CAST / InjectionPoint.INSTANCEOF / InjectionPoint.JUMP / InjectionPoint.SWITCH / InjectionPoint.CONSTANT / InjectionPoint.THROW)`
以及 `@ModifyArg(at.value = InjectionPoint.INVOKE)`、`@ModifyArgs(at.value = InjectionPoint.INVOKE)`、
`@ModifyReceiver(at.value = InjectionPoint.INVOKE / InjectionPoint.FIELD / InjectionPoint.FIELD_ASSIGN)`、`@WrapOperation(at.value = InjectionPoint.INVOKE / InjectionPoint.FIELD / InjectionPoint.FIELD_ASSIGN / InjectionPoint.NEW / InjectionPoint.CAST / InjectionPoint.INSTANCEOF / InjectionPoint.ARRAY_LENGTH / InjectionPoint.LOAD / InjectionPoint.STORE / InjectionPoint.JUMP / InjectionPoint.SWITCH / InjectionPoint.CONSTANT / InjectionPoint.THROW)`、
`@WrapWithCondition(at.value = InjectionPoint.INVOKE / InjectionPoint.INVOKE_ASSIGN / InjectionPoint.FIELD / InjectionPoint.FIELD_ASSIGN / InjectionPoint.LOAD / InjectionPoint.STORE / InjectionPoint.NEW / InjectionPoint.CAST / InjectionPoint.INSTANCEOF / InjectionPoint.ARRAY_LENGTH / InjectionPoint.CONSTANT / InjectionPoint.JUMP / InjectionPoint.SWITCH / InjectionPoint.THROW)`、
`@ModifyExpressionValue(at.value = InjectionPoint.INVOKE / InjectionPoint.INVOKE_ASSIGN / InjectionPoint.FIELD / InjectionPoint.FIELD_ASSIGN / InjectionPoint.NEW / InjectionPoint.CAST / InjectionPoint.INSTANCEOF / InjectionPoint.ARRAY_LENGTH / InjectionPoint.LOAD / InjectionPoint.STORE / InjectionPoint.JUMP / InjectionPoint.SWITCH / InjectionPoint.CONSTANT / InjectionPoint.THROW)`、
`@ModifyVariable(at.value = InjectionPoint.LOAD / InjectionPoint.STORE)`、`@ModifyReturnValue`、`@ModifyConstant`
支持 `from` / `to` 为 `InjectionPoint.INVOKE`、`InjectionPoint.FIELD`、`InjectionPoint.FIELD_ASSIGN` 或 `InjectionPoint.CONSTANT` 的边界切片。未在上面列出的注解当前不使用 `slice`。

**参数：**

- `from: At = At()` - 起始位置；命中该边界之后开始查找候选注入点
- `to: At = At()` - 结束位置；命中该边界之前停止查找候选注入点
- `id: String = ""` - 切片标识符

边界本身不参与候选匹配，`ordinal` 会在切片范围内重新计数。默认 `At()` 表示未声明边界；
声明 `INVOKE`、`FIELD`、`FIELD_ASSIGN` 或 `CONSTANT` 边界时必须提供非空 `At.target`；字段边界还必须包含字段名。若指定的 `from` 或 `to`
未命中，切片按空范围处理。

**示例：**

```kotlin
Slice(
    from = At(value = InjectionPoint.INVOKE, target = "method1()V"),
    to = At(value = InjectionPoint.INVOKE, target = "method2()V")
)
```

## 高级用法

### 路径匹配器

```kotlin
AsmRegistry.registerWithPathMatcher(requireNotNull(source.read("com/example/MyMixin")), source) { className ->
    className.startsWith("com/example/")
}
```

### 多个 ASM 组合

```kotlin
AsmRegistry.register(requireNotNull(source.read("com/example/ModifyArgMixin")), source)
AsmRegistry.register(requireNotNull(source.read("com/example/ModifyReturnValueMixin")), source)
```

多个 ASM 的实际应用顺序由 `AsmRegistry.getForTarget(className)` 决定：路径匹配与精确注册统一按
`@AsmMixin(priority = ...)` 从高到低排序，priority 相同时保持注册顺序。

默认 priority 为 `-1`。同一次转换中，多个 Mixin 实际修改同一方法（名称及完整描述符）且任一方为 `-1` 时，
抛出 `AsmTransformException`，原因包含冲突方法、双方 Mixin 名称和 priority。需要叠加时，为所有参与者显式设置非 `-1` 的值。
同一 Mixin 的多个 handler、不同重载、仅改字段或未命中的可选注入不会构成方法冲突；移除、复制、覆盖和方法包装（含生成的辅助方法）也参与检查。
每次 `AsmProcessor` 调用独立检查，不跨多次转换缓存历史。直接调用单个 `TargetClassContext` 的工具需自行管理组合顺序。

```kotlin
@AsmMixin("example/Target", priority = 20)
object AddOne {
    @JvmStatic @ModifyReturnValue(method = "value()I")
    fun add(value: Int) = value + 1
}

@AsmMixin("example/Target", priority = 10)
object DoubleValue {
    @JvmStatic @ModifyReturnValue(method = "value()I")
    fun double(value: Int) = value * 2
}
```

原返回值为 `3` 时，结果为 `(3 + 1) * 2 = 8`。第二个 handler 接收第一个 handler 的结果。
priority 控制转换应用顺序；运行时调用顺序还取决于注入位置，例如后应用的 HEAD 注入可以先执行。
后续 Mixin 基于当前字节码继续匹配；`@Overwrite` 会替换整个方法体，已删除的方法则不能继续修改。
从旧版本升级时，请为已有的同方法组合明确设置 priority；路径匹配不再自动领先于精确注册。

### 内联代码注入

使用 `inline = true` 可以将字节码直接插入，而不是方法调用。handler 内部的普通 try/catch 异常表会随内联字节码一起复制；
异常处理范围只覆盖内联 handler 自身指令，不会把目标方法后续业务代码纳入 handler 的 catch 范围。

内联只支持 `HEAD`、`TAIL` 和 `RETURN`；其他注入点会在转换前报错。内联 `RETURN` 的 `ordinal`
按字节码返回指令顺序从 0 计数，默认 `-1` 处理所有返回点，超出范围视为零命中。显式指定 `method` 时，
`require` / `allow` / `Group` 校验筛选后的实际插入数；省略 `method` 时，自动推断会排除零命中候选。
可用于只在正常返回时清理状态、保留提前返回分支：

```kotlin
@AsmMixin("example/Target")
object ClearStateMixin {
    @JvmField @field:Shadow var lastUsed: Any? = null // 占位字段类型必须与目标字段一致

    @JvmStatic
    @AsmInject(method = "leave()V", target = InjectionPoint.RETURN, ordinal = 1,
        inline = true, require = 1, allow = 1)
    fun clearAfterRestore() { lastUsed = null }
}
```

此例假设目标有两个返回点，第二个才完成状态恢复；应先检查目标字节码。`InlineInjectionPointTest`
通过实际类加载验证分支选择、私有静态 Shadow 字段、返回值保留和零命中约束；同一组 Mixin
也应用到真实 Kotlin 编译的目标。Kotlin 标记与 JVM 签名规则见 [注解用途索引](ANNOTATION_USAGE.md#kotlin-写法与目标签名)。

### Transformer API

需要自定义基于 `ClassNode` 的转换逻辑时，可实现 `Transformer` 接口。接口方法、上下文参数与线程安全边界见上文 [Transformer](#transformer)。

## 类型映射参考

### 基本类型

| Java 类型 | JVM 描述符 |
|---------|---------|
| void    | V       |
| boolean | Z       |
| byte    | B       |
| short   | S       |
| int     | I       |
| long    | J       |
| float   | F       |
| double  | D       |
| char    | C       |

### 引用类型

| Java 类型           | JVM 描述符             |
|-------------------|---------------------|
| String            | Ljava/lang/String;  |
| Object            | Ljava/lang/Object;  |
| int[]             | [I                  |
| String[]          | [Ljava/lang/String; |
| com.example.Class | Lcom/example/Class; |

### 方法签名示例

```
()V                                    // void method()
(I)V                                   // void method(int)
(Ljava/lang/String;)V                  // void method(String)
(Ljava/lang/String;I)Ljava/lang/String; // String method(String, int)
([Ljava/lang/String;)V                 // void method(String[])
```

## 注意事项

1. **方法签名必须精确匹配**：包括参数类型和返回类型
2. **静态性只在目标成员需要时强制**：生成或覆盖静态目标成员、Accessor/Invoker 静态性匹配、构造器 Invoker 等需要静态入口的场景必须使用静态方法或 `@JvmStatic`；普通注入、Redirect、Wrap、Modify handler 可以是静态方法、`@JvmStatic` 方法，或 Kotlin `object` 实例方法
3. **Shadow 类型与静态性必须匹配目标**：引用类型可用 `null` 作占位，基本类型可用零值；初始值不复制
4. **区分实例与静态声明**：目标实例字段使用普通 class；object / companion 字段通常是静态字段，方法按实际 JVM static 属性匹配
5. **类型使用内部名称**：类名使用 `/` 分隔，如 `com/example/Class`
6. **错误处理**：建议在应用 ASM 时进行适当的错误处理

## 示例项目

完整的示例代码请参考 `src/test/kotlin/kim/der/relaycn/asm/` 目录下的测试用例。

