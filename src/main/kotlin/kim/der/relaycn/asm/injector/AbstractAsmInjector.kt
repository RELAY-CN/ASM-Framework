/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector

import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.injector.util.HandlerInstances
import java.lang.reflect.Method

/**
 * ASM 注入器基类。
 *
 * 持有当前 ASM 方法与注册信息，并在构造时放开反射访问权限。
 * 子类可复用实例获取逻辑处理 Kotlin `object` 与普通类两种 ASM 声明方式。
 *
 * 构造阶段只修改 [asmMethod] 的反射可访问性，不会创建 ASM 实例；普通类实例会在 [getAsmInstance]
 * 被调用时按需创建。子类应避免长期缓存由 [getAsmInstance] 创建的普通类实例，除非能明确目标 ASM 类没有状态污染风险。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
abstract class AbstractAsmInjector(
    /**
     * 当前 ASM 方法。
     *
     * 子类用它读取 handler 签名并生成调用字节码；构造阶段会将其设为可反射访问。
     */
    protected val asmMethod: Method,

    /**
     * 当前 ASM 类的注册信息。
     *
     * 包含 ASM 类、目标类与路径匹配上下文，子类据此解析目标类和 ASM 实例。
     */
    protected val asmInfo: AsmInfo,
) : AsmInjector {
    init {
        asmMethod.isAccessible = true
    }

    /**
     * 获取 ASM 实例。
     *
     * 优先读取公开、静态且类型为声明类自身的 `INSTANCE`；其他类调用无参构造器创建新实例。
     * 只有实际获取实例时才触发类初始化，生成调用指令时仅检查字段元数据。
     *
     * @return ASM 实例
     * @throws RuntimeException `INSTANCE` 为空，或普通类无法通过无参构造器创建实例时抛出
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    protected fun getAsmInstance(): Any {
        HandlerInstances.singletonField(asmInfo.asmClass)?.let { field ->
            // 保留受保护反射入口对非公开声明类的兼容；生成的运行期调用仍遵守 JVM 访问规则。
            field.isAccessible = true
            return field.get(null) ?: throw RuntimeException("${asmInfo.asmClass.name}.INSTANCE is null")
        }
        return try {
            asmInfo.asmClass.getDeclaredConstructor().newInstance()
        } catch (failure: ReflectiveOperationException) {
            throw RuntimeException("Cannot create instance of asm class: ${asmInfo.asmClass.name}", failure)
        }
    }

    /**
     * 检查当前 ASM 类是否是 Kotlin `object`。
     *
     * @return 存在满足生成字节码访问契约的 `INSTANCE` 字段时返回 `true`，不读取字段值
     *
     * @author Dr (dr@der.kim)
     * @date 2025-11-24
     */
    protected fun isKotlinObject(): Boolean = HandlerInstances.singletonField(asmInfo.asmClass) != null
}
