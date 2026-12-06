# 注解使用与差异测试索引

下表按用途列出 `api/annotation` 的公开注解。测试中的 Mixin 和重定向规则可以直接作为 Kotlin 示例。

测试简称：

- **D**：[AnnotationUsageDifferencesTest](../src/test/kotlin/kim/der/relaycn/asm/AnnotationUsageDifferencesTest.kt)，对同一目标比较返回值、调用次数、槽位写回及结构差异；目标见 [Java 夹具](../src/test/resources/test/java/kim/der/relaycn/asm/fixture/AnnotationUsageFixtures.java) 与 [Kotlin 夹具](../src/test/resources/test/kotlin/kim/der/relaycn/asm/fixture/KotlinAnnotationUsageFixtures.kt)。13 种调用行为和 3 种 LOAD/Local 对照在两种语言编译的目标上各执行一次；每份成功产物都经 ASM 数据流校验和 JVM 加载验证。
- **R**：[FrameworkReliabilityTest](../src/test/kotlin/kim/der/relaycn/asm/FrameworkReliabilityTest.kt)，包含定位、签名、命中数、边界及异常路径；下表方法名可在该文件中直接定位，部分位于嵌套测试类。
- **M**：[MemberMappingContractTest](../src/test/kotlin/kim/der/relaycn/asm/MemberMappingContractTest.kt)，验证复制体的成员映射与普通 handler 的状态归属；私有成员在 Overwrite/Copy/inline 三条路径中同时检查 ASM owner、方法描述符、私有标志和实际结果，另覆盖 long/double/数组字段默认值与实例隔离。
- **V**：[HandlerValueContractTest](../src/test/kotlin/kim/der/relaycn/asm/api/annotation/HandlerValueContractTest.kt)，独立单测覆盖 CallbackInfo 取消状态、null 返回、泛型擦除，以及 Args 的实时数组/迭代器和空参数组。
- **B**：[ExplicitBindingTest](../src/test/kotlin/kim/der/relaycn/asm/ExplicitBindingTest.kt)，覆盖无调试信息取参、Java handler、宽类型、全类型装箱、调用点混排、槽位复用及 STORE 前后读取。
- **E**：[ExceptionExitTest](../src/test/kotlin/kim/der/relaycn/asm/ExceptionExitTest.kt)，验证真实异常传播、catch/finally 顺序、隐式异常、入口快照、多回调失败及后置 inline/string 匹配组合。
- **I**：[ExplicitBindingInferenceTest](../src/test/kotlin/kim/der/relaycn/asm/ExplicitBindingInferenceTest.kt)，验证省略 method 时的重载筛选、真实槽位兼容性及配置错误保留。
- **L**：[LocalInferenceTest](../src/test/kotlin/kim/der/relaycn/asm/LocalInferenceTest.kt)，验证 Java/Kotlin 精确类型捕获、同类型序号、作用域、宽槽位、重载筛选和非法选择器。
- **O**：[OriginBindingTest](../src/test/kotlin/kim/der/relaycn/asm/OriginBindingTest.kt)，验证 Java/Kotlin handler、多目标类、重载签名、调用前后、异常出口及无 LVT 的常量绑定。
- **F**：[FieldValueBindingTest](../src/test/kotlin/kim/der/relaycn/asm/FieldValueBindingTest.kt)，验证 Java/Kotlin 私有字段、静态与宽类型字段、无 LVT、异常出口 receiver 快照、FIELD_ASSIGN/TAIL 组合、跨 Mixin 删除冲突和 Shadow+inline 迁移等价性。

L / O / F 和 [HeadCancellationTest](../src/test/kotlin/kim/der/relaycn/asm/HeadCancellationTest.kt) 的测试驱动使用 [TestReflection](../src/test/kotlin/kim/der/relaycn/asm/support/TestReflection.kt)
跨 ClassLoader 调用转换产物。调用处显式写出完整 JVM 方法签名，异常消息保留被调用方法，
`InvocationTargetException.cause` 保留原异常对象；该工具不参与生产转换，也不替代 handler 的直接调用。

绑定边界回归：`B.permitsCastingAndRestoringTheOriginalReceiver` 验证 receiver 类型转换不改变身份；
`B.rejectsInterfaceParameterSlotsReusedForUnrelatedReferences` 拒绝接口及接口数组槽的非法复用；
`B.rejectsInvalidBindingsEvenWhenNoInstructionMatches` 验证零命中仍拒绝非法声明；
`E.observesHeadFailuresOnlyWhenTheObserverIsAppliedAfterTheHead` 验证跨 Mixin 的异常保护范围。
`F.rejectsFieldDeletionAcrossMixinsInEitherPriorityOrder` 验证字段绑定与删除无论优先级顺序都在转换期失败。

## 覆盖率与严格校验

Gradle 默认测试启用 JVM `-Xverify:all`；`jacocoTestReport` 使用 JaCoCo 0.8.16，保留完整 `main` 类分母并生成 HTML/XML 报告：

```bash
gradle jacocoTestReport
```

报告位于 `build/reports/jacoco/test/html/index.html` 和
`build/reports/jacoco/test/jacocoTestReport.xml`。使用 `TestBytecode.verifyAndLoad` 的测试先在独立
ClassLoader 中定义转换产物，再用同一加载器执行 `CheckClassAdapter.verify`，随后实际调用。
其他测试的 ASM 校验范围见各测试实现；`-Xverify:all` 覆盖 JVM 实际加载的类。
报告保留完整生产类分母，但不收集独立 agent 子 JVM 的覆盖率；数字以 XML 的真实计数为准，不能据此宣称 100%。

## 类与成员结构

`AsmMixin` 的 KDoc 位于 [AsmMixin.kt](../src/main/kotlin/kim/der/relaycn/asm/api/annotation/AsmMixin.kt)，`AsmDelete` 位于 [AsmDelete.kt](../src/main/kotlin/kim/der/relaycn/asm/api/annotation/AsmDelete.kt)。其他声明分布在 [structure](../src/main/kotlin/kim/der/relaycn/asm/api/annotation/structure)、[member](../src/main/kotlin/kim/der/relaycn/asm/api/annotation/member)、[injection](../src/main/kotlin/kim/der/relaycn/asm/api/annotation/injection) 和注解根目录的同名文件；源码目录拆分没有改变 `kim.der.relaycn.asm.api.annotation` 包名。

| 注解 | 可执行用法入口 | 断言的关键差异 |
| --- | --- | --- |
| `AsmMixin` | `R.registryOrdersExactMixinsByPriorityBeforeRegistrationOrder` | 规则容器按优先级再按注册顺序应用，本身不替换方法 |
| `Group` | `D.groupAcceptsMissingConstantCandidate`；`D.groupDoesNotMakeModifyConstantTargetMethodOptional` | 允许常量候选不命中，但 ModifyConstant 目标方法仍必须存在 |
| `AddInterface` | `D.interfaceDeclarationsDoNotCreateOrDeleteImplementation` | 添加类型关系，使用目标已有的实现方法 |
| `RemoveInterface` | `D.interfaceDeclarationsDoNotCreateOrDeleteImplementation` | 删除类型关系后，原实现方法仍能调用 |
| `ReplaceAllMethods` | `D.replaceAllWritesStructuralChangesWithoutOrdinaryMethods`；`R.overwriteCanReplaceMethodAfterReplaceAllMethodsInSameMixin` | 批量替换普通方法，构造器保留；仅类/字段标志变化也需写回，后续 Overwrite 可恢复局部实现 |
| `RedirectAllMethods` | `D.redirectAllAppliesRuleWithoutMethodSelector`；`R.redirectAllMethodsDoesNotRequireExplicitMethodTarget` | 在全部普通方法中寻找 Redirect 操作点，保留外围方法体 |
| `RedirectStaticOwner` | [StaticCallRedirectsTest](../src/test/kotlin/kim/der/relaycn/asm/StaticCallRedirectsTest.kt) | JAR 和 DEX 共用桥接方法签名，保留未匹配的重载 |
| `VolatileField` | `M.volatileFieldPreservesVisibilityAndRejectsFinal` | 给目标类的已有字段加 volatile，检测与 final 的冲突 |
| `Overwrite` | `D.copyUniqueAndOverwriteHandleConflictsDifferently` | 覆盖目标已有方法实现 |
| `Copy` | `D.copyUniqueAndOverwriteHandleConflictsDifferently` | 同签名冲突时保留已有方法，复制体调用已有实现 |
| `Unique` | `D.copyUniqueAndOverwriteHandleConflictsDifferently`；`D.uniqueWithoutConflictKeepsPublicCopy` | 与 Copy 组合时仅冲突方法改名并变为 private synthetic；无冲突仍 public |
| `Shadow` | `D.addedFieldAndShadowBelongToTargetInstance`；`M.copiedBodiesResolveExplicitShadowFieldAndMethodAliases` | 引用已有字段/方法并绑定别名，不创建新字段 |
| `Accessor` | `R.instanceFieldSetterUpdatesTargetState`；`D.interfaceAccessorGetterWorksButSetterFailsDuringTransform`；`D.removeFieldAndAccessorInferAcronymsDifferently` | 生成字段读写桥接；接口只允许 getter；名称推断保留 URL 等连续大写前缀 |
| `Invoker` | `D.invokerBridgesPrivateMethodAndConstructor`；`R.accessorAndInvokerBridgePrivateMembersInTestClass` | 生成方法调用或构造工厂桥接，不覆盖原实现 |
| `Mutable` | `M.reusedAddedFieldAppliesMutableBeforeWriting`；`D.mutableDoesNotInvalidateFieldsOnTargetInterface` | 移除目标自身字段 final，但保留接口字段必须的 final |
| `Final` | `D.finalWinsWhenCombinedWithMutable`；`M.finalRejectsVolatileFieldDuringTransform` | 添加 final；与 Mutable 同用时 Final 优先，与 volatile 冲突时拒绝 |
| `AddField` | `D.addedFieldAndShadowBelongToTargetInstance`；`M.ordinaryHandlerRetainsMixinState` | 复制字段声明而不复制初始化；复制体访问目标字段，普通 handler 使用 Mixin 状态 |
| `RemoveField` | `R.removeFieldInfersTargetFieldFromAccessorStyleMethodNames`；`D.removeFieldAndAccessorInferAcronymsDifferently` | 删除字段声明；removeURL 推断为 uRL，与 Accessor 的规则不同 |
| `RemoveMethod` | `D.deletionAnnotationsRemoveOnlySelectedMembers`；`R.asmDeleteRunsAfterInPlaceMethodTransformations` | 删除方法声明，区别于 Overwrite 替换实现及 AsmDelete 最后统一删除 |
| `RemoveSynchronized` | `D.removeSynchronizedPreservesBodyAndRemovesMonitors` | 保留业务逻辑，同时移除同步标志和 monitor 指令 |
| `AsmDelete` | `D.deletionAnnotationsRemoveOnlySelectedMembers`；`R.asmDeleteRunsAfterInPlaceMethodTransformations` | 预检删除冲突，同一 Mixin 的原位改写结束后统一删除；覆盖字段与方法删除 |

## 注入、值修改与定位

KDoc 位于 [injection 目录](../src/main/kotlin/kim/der/relaycn/asm/api/annotation/injection)的同名文件，以及 [AsmInject.kt](../src/main/kotlin/kim/der/relaycn/asm/api/annotation/AsmInject.kt)、[Local.kt](../src/main/kotlin/kim/der/relaycn/asm/api/annotation/Local.kt) 等注解根目录文件。

| 注解 | 可执行用法入口 | 断言的关键差异 |
| --- | --- | --- |
| `AsmInject` | `D.callAnnotationsHaveDifferentSideEffects`；`M.ordinaryHandlerRetainsMixinState` | 普通 RETURN handler 返回值被丢弃；CallbackInfo 可改目标返回值；普通 handler 保留 Mixin 状态 |
| `ModifyArg` | `D.callAnnotationsHaveDifferentSideEffects` | 只修改选中的一个调用实参，receiver 和其他实参不变 |
| `ModifyArgs` | `D.callAnnotationsHaveDifferentSideEffects` | Args 同时修改多个实参，不含 receiver，原调用仍执行 |
| `ModifyReceiver` | `D.callAnnotationsHaveDifferentSideEffects` | 实参不变，原操作在新 receiver 上执行 |
| `WrapOperation` | `D.callAnnotationsHaveDifferentSideEffects` | 可以跳过或重复执行一个操作，外围方法继续运行 |
| `WrapMethod` | `D.callAnnotationsHaveDifferentSideEffects`；`R.wrapMethodOperationCallReusesBoundReceiverAndDoesNotReenterWrapper` | 包裹整个方法；跳过原方法也跳过外围副作用；Operation 已绑定 this |
| `WrapWithCondition` | `D.callAnnotationsHaveDifferentSideEffects` | INVOKE false 跳过调用；INVOKE_ASSIGN false 只丢弃结果，调用副作用已经发生 |
| `ModifyExpressionValue` | `D.callAnnotationsHaveDifferentSideEffects`；`D.localAnnotationsDifferInSlotWriteback`；`D.storeAnnotationsObserveDifferentSlotTiming` | 保留原调用；LOAD 只改单次读取；STORE handler 在写入槽位前运行 |
| `ModifyVariable` | `D.localAnnotationsDifferInSlotWriteback`；`D.storeAnnotationsObserveDifferentSlotTiming` | LOAD 修改后写回槽位；STORE handler 在原写入之后运行 |
| `ModifyReturnValue` | `D.callAnnotationsHaveDifferentSideEffects` | 保留方法副作用，直接消费 handler 返回值 |
| `ModifyConstant` | `D.constantSlicePreservesOutsideValuesAndBoundaryCalls`；`R.modifyConstantInTestB0RewritesStaticFinalStringLiteralOnly` | 修改字节码常量加载，不按运行期相同值截获任意表达式 |
| `Redirect` | `D.callAnnotationsHaveDifferentSideEffects` | 替换原操作及其副作用；不提供 Operation 句柄 |
| `At` | `R.modifyArgAtInvokeArgsLdcFiltersDirectStringCallArgument`；`R.fieldInjectByMovesHandlerForwardFromMatchedFieldRead`；`D.unsupportedAtOffsetsFailDuringTransform` | 筛选候选操作；by 只在支持的普通指令点注入中移动，其他实际定位路径拒绝非零偏移 |
| `Slice` | `D.constantSlicePreservesOutsideValuesAndBoundaryCalls` | 限定候选搜索区间，区间外相同常量与边界调用保持原样 |
| `Local` | `D.localAnnotationsDifferInSlotWriteback`；`L.capturesUniqueWideTypeWithoutConsumingTheParameterPrefix`；`L.countsArgumentsAndLocalsInSlotOrder` | 只读捕获；可按唯一精确类型或同类型序号选择，依赖 LVT，形参参与排序 |
| `Argument` | `B.selectsAndRepeatsWideArgumentsWithoutConsumingThePrefix` | 按形参序号跳参、重排和重复读取，不依赖 LVT |
| `This` | `B.bindsReceiverAtAnExplicitPositionWithoutGuessingTheFirstArgument` | 显式读取目标实例，不消耗形参位置，静态目标拒绝 |
| `AllArguments` | `B.supportsJavaHandlersAllPrimitiveTypesNullArraysAndEmptyArguments` | 基础类型装箱，保留 null/数组引用，数组元素改动不写回形参 |
| `Thrown` | `E.observesExplicitCalledAndFinallyExceptionsAfterOriginalCleanup` | EXCEPTION_EXIT 观察逸出异常，原 finally 先执行，继续抛出同一个异常 |
| `Origin` | `O.bindsTheEnclosingMethodAtHeadReturnAndBeforeAfterInvocations`；`O.preservesTheEscapingExceptionAndDistinguishesOverloadDescriptors` | 转换时写入外围目标方法签名；不依赖 LVT，不抢占参数位置或改变异常对象 |
| `FieldValue` | `F.readsPrivateCurrentValuesAtHeadReturnAndBothCallSitesWithoutDebugInfo`；`F.preservesTheObservationWhenMigratingFromShadowAndInline` | 直接读取目标自身字段当前值，private 无需反射；不写回、不搜索继承字段，旧 Shadow/Accessor 写法继续支持 |

## Mixin 内部直接访问规则

新增和修改的成员映射示例通过 `@JvmField`、`@Shadow`、`@Copy`、`@Overwrite` 或内联 `@AsmInject` 产生真实字段与方法指令，不在 handler 中用反射绕过映射。测试驱动侧可以使用反射跨 ClassLoader 调用转换类或检查私有字段，但这不能替代 handler 本身的直接访问。

- [AccessorShadowMixin](../src/test/kotlin/kim/der/relaycn/asm/mixin/AccessorShadowMixin.kt)：Accessor 写入目标私有字段，内联 HEAD 直接读写同一字段；另一内联入口真正调用 Shadow 方法，占位实现若被误调用就抛异常。`TestMixin.testAccessorShadowCombined` 精确断言字段变化、原业务返回值与实例隔离。
- `M.copiedBodiesBindPrivateMembersWithDirectInstructions`：三种复制路径必须调用目标私有方法并写入目标私有字段；检查转换后没有残留 Mixin 调用 owner 或反射调用。
- `M.copiedBodiesPreserveWideAndArrayFieldDescriptors`：直接操作 J/D 宽类型和引用数组；初始化不迁移，重复调用累计，第二个实例保持默认值。
- `R.modifyReceiverFieldSliceLimitsFieldReadReceiversBetweenFromAndTo` / `modifyReceiverFieldAssignSliceLimitsFieldWriteReceiversBetweenFromAndTo`：动态夹具实现 `ReceiverReplacement` 接口，以直接 GETFIELD 返回替代 receiver；handler 通过接口调用读取，保留切片外原 receiver 的对照。

NEW 重定向测试涉及独立 ClassLoader 时，通过反射构造夹具实例。

## Kotlin 写法与目标签名

框架转换 JVM 字节码，Java 和 Kotlin 编译出的目标都可使用，目标源码不需要添加框架注解。
标记的作用是控制 Mixin 的 JVM 形态；`@AsmInject(inline = true)` 是框架的字节码复制选项，
与 Kotlin 源码中的 `inline fun` 无关，不需要把 handler 声明成 `inline fun`。

| Kotlin 写法 | 何时使用及约束 |
| --- | --- |
| `object` 内的 `@JvmStatic fun` | 生成静态 handler；本项目对静态目标的内联示例使用这种写法。普通非内联 handler 也支持 object 实例方法，无须一律加此标记 |
| `@JvmField @field:Shadow var` | 让占位属性生成直接字段访问；类型、static/instance 形态必须匹配目标字段。object 字段是静态字段，实例字段使用普通 Mixin class |
| `@JvmField @field:AsmDelete` | 将删除注解明确放到 JVM 字段；删除后其他方法不得再引用该字段 |
| 普通 Kotlin 属性 | 通常生成 getter/setter。`@Shadow` 不会自动把访问器调用改为字段访问；需要直接字段映射时采用 `@JvmField`，需要桥接时用普通函数配合 `@Accessor` |

单例识别只检查公开、静态、自身类型的 `INSTANCE` 字段，兼容 Kotlin object 和等价 Java 单例。
普通类的实例字段、错误类型字段或 private 同名字段不会被误当作 object；普通实例 handler 仍需可访问的无参构造器。
生成字节码遵守 JVM 可访问性，Mixin 类及被调用方法必须对目标类可访问。
注册和生成调用时不读取 `INSTANCE`，类初始化推迟到实际执行 handler；纯 inline 体若不再引用 Mixin，就不会初始化它。
这些边界由 `HandlerInstanceContractTest` 在 HEAD、INVOKE、ModifyReturnValue、WrapMethod 与 inline 路径验证。

`@AsmMixin` 填写目标类的 JVM internal name，`@AsmInject.method` 填写 JVM 方法名和描述符，不包含 owner。
顶层函数通常在 `文件名Kt`，属性对应 getter/setter，
`companion object` 的实例方法位于 `$Companion`；`@JvmName` 会改变名称，默认参数可能另生成 `$default`。
不要把这些入口当成同一个方法。用 `javap -p -s -c <class文件>` 确认签名和指令顺序；
`ordinal` 数的是字节码匹配点，Kotlin 的空值检查和编译器生成分支也可能改变它。
`suspend` 的 Continuation 签名与状态机需要按实际字节码定位，普通 RETURN 不等同于协程最终完成事件。

[`InlineInjectionPointTest`](../src/test/kotlin/kim/der/relaycn/asm/InlineInjectionPointTest.kt)
把 Kotlin 编写的静态 handler 应用到合成的私有字段目标和真实 Kotlin object 目标，执行后检查
早退分支、指定返回点清理、原返回值与零命中行为。现有 D 测试继续覆盖 Java/Kotlin 目标的调用类注解。

## 运行

测试自动执行 `prepareMixinFixtures`：Java/Kotlin 源码先编译到 build 暂存目录，再把原始 `.class` 复制到各自源码目录（保持包路径）。这样编译器清理输出时不会误删源码。

| 语言 | 源码与原始 class | ASM 转换产物 |
| --- | --- | --- |
| Java | `src/test/resources/test/java/` | `src/test/resources/out/java/<注解>/<场景>__<类名>.class` |
| Kotlin | `src/test/resources/test/kotlin/` | `src/test/resources/out/kotlin/<注解>/<场景>__<类名>.class` |

差异测试读取上述原始资源，用 `CheckClassAdapter.verify` 校验转换字节，写出产物，再读取产物字节定义 JVM 类并断言。按 Mixin 实际注解分类；联合用途在各相关注解目录保存同一份产物，显式嵌套 `At`/`Slice` 也会分类。失败场景不导出成功产物。原有 `Test.java` 由相同流程自动编译；`TestMixin` 的产物仍保存到 `out/java/Test_<场景>.class`。生成的 class 无需手工维护或提交。

例如 `out/java/Accessor/AcronymMembers__AnnotationUsageFixtures$Helpers.class` 直接位于注解目录下，不再包含 `AcronymMembers/kim/der/relaycn/asm/fixture` 子目录。扁平化只改变浏览路径，class 内部 JVM 包名保持不变，不能把此目录直接作为常规 classpath 使用；可通过 IDE 反编译或 `javap -c -p <文件路径>` 查看。

Kotlin LOAD 示例使用可空参数避免入口空值检查产生额外读取；STORE 对照保留 Java 参数写回场景。Kotlin 函数参数不可重新赋值，使用局部 `var` 会改变槽位，不能照搬 Java 的 index。本索引覆盖全部注解的核心用途，但不代表每个注入点、签名和参数组合都已穷举；细分边界继续见 R。

集中运行差异对照：

```bash
gradle test --tests kim.der.relaycn.asm.AnnotationUsageDifferencesTest --console=plain
```

验证本索引对应的全部既有行为与错误路径：

```bash
gradle test --console=plain
```

普通 `test` 不采集 Native Image 配置；如需采集，在 GraalVM 中显式执行 `gradle collectNativeImageConfig`。

新增注解或改变行为时，同时更新实际行为测试、注解 KDoc 和本索引。`remap`、`ModifyReturnValue.at` 等明确标为预留的参数仍以 KDoc 声明的实现范围为准。
