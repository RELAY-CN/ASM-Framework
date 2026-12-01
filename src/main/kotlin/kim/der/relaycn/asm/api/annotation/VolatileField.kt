package kim.der.relaycn.asm.api.annotation

/** 给目标类自己声明的字段加 ACC_VOLATILE。与 [Shadow] 组合时使用映射后的字段名。 */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
annotation class VolatileField
