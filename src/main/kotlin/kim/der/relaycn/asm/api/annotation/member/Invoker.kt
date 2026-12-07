/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.api.annotation

/**
 * Invoker 注解。
 *
 * ```kotlin
 * @Invoker("privateMethod")
 * fun callPrivate(): String = error("占位")
 * ```
 * 上例位于 [AsmMixin] 普通 class 内，按原方法签名生成调用桥接；它不覆盖原方法实现，
 * 也不像 [Accessor] 直接读写字段。构造器工厂使用 `@Invoker("<init>")` 并声明静态方法。
 * 行为测试：`FrameworkReliabilityTest.accessorAndInvokerBridgePrivateMembersInTestClass`、`invokerCanGenerateConstructorFactoryMethod`。
 *
 * ```kotlin
 * @JvmStatic @Invoker("<init>")
 * fun create(): Any = error("占位")
 * ```
 * 上述工厂放在 Mixin object 中；通过转换后的目标类调用生成工厂，直接调用 Mixin 上的占位方法仍会抛异常。
 * 返回 `Any` 可避免隔离 ClassLoader 场景把新实例强转为原加载器的同名目标类型。
 * 可执行示例：`AnnotationUsageDifferencesTest.invokerBridgesPrivateMethodAndConstructor`。
 *
 * 用于生成“私有/受保护方法或构造器的调用器”（语义参考 Mixin 的 `@Invoker`）。
 *
 * 普通方法调用器会在目标类中生成一个同签名桥接方法，优先匹配目标类自身方法；若不存在，
 * 会沿可从来源读取 classfile 的父类查找非 `private` 继承方法，再查找可从来源读取 classfile 的接口中的默认方法。生成调用时按目标方法的静态性选择
 * `INVOKEVIRTUAL`、`INVOKESPECIAL`、`INVOKESTATIC` 或 `INVOKEINTERFACE`。当 [value] 为空时，
 * 会从 `callXxx` 或 `invokeXxx` 方法名推断目标方法名；若后缀前两个字符均为大写，会保留原后缀，
 * 例如 `callURL` 或 `invokeURL` 会推断为 `URL`。接口私有方法会使用 `INVOKESPECIAL`
 * 生成桥接调用，接口默认方法使用 `INVOKEINTERFACE`。
 *
 * 构造器调用器使用 `@Invoker("<init>")` 声明。此时 ASM 方法必须是静态方法，
 * 参数用于匹配目标构造器，返回类型必须是目标类、`Any` / `java.lang.Object`，或目标类声明
 * 父类型继承链中可从来源读取 classfile 的父类/接口，转换后会生成创建目标类实例的静态工厂方法。
 *
 * ## 使用边界
 *
 * - 目标类自身、可从来源读取 classfile 的父类或可从来源读取 classfile 的接口中均找不到目标方法时转换失败。
 * - 普通调用器的参数与返回值必须与目标方法描述符一致。
 * - 普通调用器的静态性必须与目标方法一致。
 * - 接口 `private` 或 `static` 方法不会作为继承默认方法匹配。
 * - 接口私有方法可被普通调用器桥接，调用点会保持 JVM 要求的 special 调用语义。
 * - 构造器调用器只接受目标类、`Object`，或目标类声明父类型继承链中可从来源读取 classfile 的父类/接口作为返回类型。
 * - 生成的方法若与目标类已有同名同描述符方法冲突，转换会失败。
 *
 * @param value 目标方法名；为空时从方法名推断
 * @param remap 是否启用重映射（当前实现未启用，字段仅作为元数据保留）
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Invoker(
    /**
     * 目标方法名或构造器标记。
     *
     * 为空时按 `callXxx` 或 `invokeXxx` 方法名推断；`"<init>"` 表示生成构造器工厂。
     * 后缀前两个字符均为大写时保留原后缀，例如 `callURL` 推断为 `URL`。
     */
    val value: String = "",

    /**
     * 是否启用名称重映射。
     *
     * 当前转换流程暂未消费该字段，仅作为兼容 Mixin 风格配置的元数据保留。
     */
    val remap: Boolean = false,
)
