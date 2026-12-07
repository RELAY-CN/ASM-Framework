/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */

package kim.der.relaycn.asm.injector

import kim.der.relaycn.asm.data.AsmInfo
import kim.der.relaycn.asm.injector.util.HandlerInstances
import kim.der.relaycn.asm.data.MixinMethod
import kim.der.relaycn.asm.data.MixinAnnotations
import kim.der.relaycn.asm.utils.transformer.ClassHierarchy

/**
 * ASM 注入器基类。
 *
 * 持有 classfile 方法元数据和本次转换信息；只生成实例获取指令，不创建或读取 handler 实例。
 *
 * @author Dr (dr@der.kim)
 * @date 2025-11-24
 */
abstract class AbstractAsmInjector(
    /**
     * 当前 ASM 方法。
     *
     * 子类用它读取 handler 签名并生成调用字节码。
     */
    protected val asmMethod: MixinMethod,

    /**
     * 当前 ASM 类的注册信息。
     *
     * 包含 ASM 类、目标类与路径匹配上下文，子类据此解析目标类和 ASM 实例。
     */
    protected val asmInfo: AsmInfo,
    /** 共享入口的继承解析器，不从 handler 自选 ClassLoader。 */
    protected val hierarchy: ClassHierarchy,
) : AsmInjector {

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
