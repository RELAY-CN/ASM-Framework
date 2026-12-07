/*
 * Copyright 2020-2026 Dr (dr@der.kim) and contributors.
 */
package kim.der.relaycn.asm.data

import kim.der.relaycn.asm.api.annotation.*
import kim.der.relaycn.asm.utils.transformer.ClassFileAnnotations

/**
 * 注解描述符及无反射解码函数。只引用框架自己的注解类型，不加载用户签名或构造反射代理。
 * 默认值由 ClassFileAnnotations 从注解 classfile 统一补齐。
 */
class MixinAnnotationKey<T : Annotation> internal constructor(
    val descriptor: String,
    internal val decode: (ClassFileAnnotations.Values) -> T,
)

/** 框架消费的注解键；类型转换只发生在已按 classfile 成员描述符校验之后。 */
object MixinAnnotations {
    private fun <T : Annotation> key(name: String, decode: (ClassFileAnnotations.Values) -> T) =
        MixinAnnotationKey("Lkim/der/relaycn/asm/api/annotation/$name;", decode)

    val ASM_MIXIN = key("AsmMixin") { v -> AsmMixin(v.string("value"), v.boolean("remap"), v.strings("targets"), v.int("priority")) }
    val ASM_INJECT = key("AsmInject") { v -> AsmInject(
        v.string("method"), v.point("target"), v.boolean("cancellable"), v.int("require"), v.at("at"),
        v.int("ordinal"), v.slice("slice"), v.int("allow"), v.int("expect"), v.boolean("inline"),
    ) }
    val ASM_DELETE = key("AsmDelete") { AsmDelete(it.string("value")) }
    val ARGUMENT = key("Argument") { Argument(it.int("index")) }
    val THIS = key("This") { This() }
    val ALL_ARGUMENTS = key("AllArguments") { AllArguments() }
    val THROWN = key("Thrown") { Thrown() }
    val ORIGIN = key("Origin") { Origin() }
    val FIELD_VALUE = key("FieldValue") { FieldValue(it.string("value")) }
    val LOCAL = key("Local") { Local(it.string("value"), it.string("name"), it.int("index"), it.int("ordinal")) }
    val ADD_INTERFACE = key("AddInterface") { AddInterface(it.string("value"), it.strings("interfaces"), it.boolean("remap")) }
    val REMOVE_INTERFACE = key("RemoveInterface") { RemoveInterface(it.string("value"), it.strings("interfaces"), it.boolean("remap")) }
    val REPLACE_ALL_METHODS = key("ReplaceAllMethods") { ReplaceAllMethods(it.boolean("removeSync"), it.boolean("remap")) }
    val REDIRECT_ALL_METHODS = key("RedirectAllMethods") { RedirectAllMethods(it.boolean("remap")) }
    val ADD_FIELD = key("AddField") { AddField(it.string("field"), it.boolean("remap")) }
    val REMOVE_FIELD = key("RemoveField") { RemoveField(it.string("field"), it.boolean("remap")) }
    val REMOVE_METHOD = key("RemoveMethod") { RemoveMethod(it.string("method"), it.boolean("remap")) }
    val REMOVE_SYNCHRONIZED = key("RemoveSynchronized") { RemoveSynchronized(it.string("method"), it.boolean("remap")) }
    val ACCESSOR = key("Accessor") { Accessor(it.string("value"), it.boolean("remap")) }
    val INVOKER = key("Invoker") { Invoker(it.string("value"), it.boolean("remap")) }
    val SHADOW = key("Shadow") { Shadow(it.string("method"), it.boolean("remap")) }
    val COPY = key("Copy") { Copy(it.string("method"), it.boolean("remap")) }
    val OVERWRITE = key("Overwrite") { Overwrite(it.string("method"), it.boolean("remap")) }
    val UNIQUE = key("Unique") { Unique() }
    val MUTABLE = key("Mutable") { Mutable() }
    val FINAL = key("Final") { Final() }
    val VOLATILE_FIELD = key("VolatileField") { VolatileField() }
    val GROUP = key("Group") { Group(it.string("name"), it.int("min"), it.int("max"), it.int("expect")) }
    val MODIFY_ARG = key("ModifyArg") { v -> ModifyArg(v.string("method"), v.int("index"), v.at("at"), v.int("ordinal"), v.slice("slice"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap")) }
    val MODIFY_ARGS = key("ModifyArgs") { v -> ModifyArgs(v.string("method"), v.at("at"), v.int("ordinal"), v.slice("slice"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap")) }
    val MODIFY_RECEIVER = key("ModifyReceiver") { v -> ModifyReceiver(v.string("method"), v.at("at"), v.int("ordinal"), v.slice("slice"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap")) }
    val MODIFY_EXPRESSION_VALUE = key("ModifyExpressionValue") { v -> ModifyExpressionValue(v.string("method"), v.at("at"), v.int("ordinal"), v.slice("slice"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap")) }
    val WRAP_OPERATION = key("WrapOperation") { v -> WrapOperation(v.string("method"), v.at("at"), v.int("ordinal"), v.slice("slice"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap")) }
    val WRAP_WITH_CONDITION = key("WrapWithCondition") { v -> WrapWithCondition(v.string("method"), v.at("at"), v.int("ordinal"), v.slice("slice"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap")) }
    val WRAP_METHOD = key("WrapMethod") { v -> WrapMethod(v.string("method"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap")) }
    val MODIFY_VARIABLE = key("ModifyVariable") { v -> ModifyVariable(v.string("method"), v.at("at"), v.int("index"), v.strings("name"), v.int("ordinal"), v.slice("slice"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap"), v.boolean("argsOnly")) }
    val MODIFY_CONSTANT = key("ModifyConstant") { v -> ModifyConstant(v.string("method"), v.string("constant"), v.int("ordinal"), v.slice("slice"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap")) }
    val MODIFY_RETURN_VALUE = key("ModifyReturnValue") { v -> ModifyReturnValue(v.string("method"), v.at("at"), v.int("ordinal"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap"), v.slice("slice")) }
    val REDIRECT = key("Redirect") { v -> Redirect(v.string("method"), v.string("target"), v.at("at"), v.int("ordinal"), v.slice("slice"), v.int("require"), v.int("expect"), v.int("allow"), v.boolean("remap")) }

    internal val keys = listOf(
        ASM_MIXIN, ASM_INJECT, ASM_DELETE, ARGUMENT, THIS, ALL_ARGUMENTS, THROWN, ORIGIN, FIELD_VALUE, LOCAL,
        ADD_INTERFACE, REMOVE_INTERFACE, REPLACE_ALL_METHODS, REDIRECT_ALL_METHODS, ADD_FIELD, REMOVE_FIELD,
        REMOVE_METHOD, REMOVE_SYNCHRONIZED, ACCESSOR, INVOKER, SHADOW, COPY, OVERWRITE, UNIQUE, MUTABLE, FINAL,
        VOLATILE_FIELD, GROUP, MODIFY_ARG, MODIFY_ARGS, MODIFY_RECEIVER, MODIFY_EXPRESSION_VALUE, WRAP_OPERATION,
        WRAP_WITH_CONDITION, WRAP_METHOD, MODIFY_VARIABLE, MODIFY_CONSTANT, MODIFY_RETURN_VALUE, REDIRECT,
    ).associateBy { it.descriptor }

    private fun ClassFileAnnotations.Values.string(name: String): String = this[name] as String
    private fun ClassFileAnnotations.Values.int(name: String): Int = this[name] as Int
    private fun ClassFileAnnotations.Values.boolean(name: String): Boolean = this[name] as Boolean
    private fun ClassFileAnnotations.Values.strings(name: String): Array<String> = (this[name] as List<*>).map { it as String }.toTypedArray()
    private fun ClassFileAnnotations.Values.point(name: String): InjectionPoint = InjectionPoint.valueOf((this[name] as ClassFileAnnotations.EnumValue).name)
    private fun ClassFileAnnotations.Values.at(name: String): At = (this[name] as ClassFileAnnotations.Values).let {
        At(it.point("value"), it.string("target"), Shift.valueOf((it["shift"] as ClassFileAnnotations.EnumValue).name), it.int("by"), it.strings("args"))
    }
    private fun ClassFileAnnotations.Values.slice(name: String): Slice = (this[name] as ClassFileAnnotations.Values).let {
        Slice(it.at("from"), it.at("to"), it.string("id"))
    }
}
