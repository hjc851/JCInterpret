package jcinterpret.core.memory.stack

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import java.io.Serializable

//
//  Compound Value
//

@JsonSubTypes (
    JsonSubTypes.Type(NotValue::class),
    JsonSubTypes.Type(CastValue::class),
    JsonSubTypes.Type(BinaryOperationValue::class)
)
@JsonTypeInfo(use= JsonTypeInfo.Id.CLASS, include= JsonTypeInfo.As.PROPERTY, property="@class")
abstract class ComputedValue: StackValue()

@JsonTypeInfo(use=JsonTypeInfo.Id.CLASS, include=JsonTypeInfo.As.PROPERTY, property="@class")
data class NotValue (val value: StackValue): ComputedValue() {
    override val type: StackType get() = value.type

    override fun label(): String {
        return "!${value.label()}"
    }

//    override fun <T, U> accept(visitor: StackValueVisitor<T, U>, arg: T): U {
//        return visitor.visit(this, arg)
//    }
}

@JsonTypeInfo(use=JsonTypeInfo.Id.CLASS, include=JsonTypeInfo.As.PROPERTY, property="@class")
data class CastValue (val value: StackValue, override val type: StackType): ComputedValue() {
    override fun label(): String {
        return "(${type.name}) ${value.label()}"
    }

//    override fun <T, U> accept(visitor: StackValueVisitor<T, U>, arg: T): U {
//        return visitor.visit(this, arg)
//    }
}

@JsonTypeInfo(use=JsonTypeInfo.Id.CLASS, include=JsonTypeInfo.As.PROPERTY, property="@class")
data class BinaryOperationValue (val lhs: StackValue, val rhs: StackValue, override val type: StackType, val operator: BinaryOperator): ComputedValue() {
    override fun label(): String {
        return "${operator.op} ${type.name}"
    }

    // Values are deeply nested and often looked up, so the hash is only computed once
    @Transient private var hash = 0

    override fun hashCode(): Int {
        if (hash == 0) hash = ((lhs.hashCode() * 31 + rhs.hashCode()) * 31 + operator.name.hashCode()) * 31 + type.name.hashCode()
        return hash
    }

    override fun equals(other: Any?): Boolean = this === other || (
        other is BinaryOperationValue && hashCode() == other.hashCode() &&
        operator == other.operator && type == other.type && lhs == other.lhs && rhs == other.rhs
    )

//    override fun <T, U> accept(visitor: StackValueVisitor<T, U>, arg: T): U {
//        return visitor.visit(this, arg)
//    }
}

interface Operator: Serializable

object NotOperator: Operator { private fun readResolve(): Any = NotOperator }
object ConcatOperator: Operator { private fun readResolve(): Any = ConcatOperator }
object CastOperator: Operator { private fun readResolve(): Any = CastOperator }
object StringifyOperator: Operator { private fun readResolve(): Any = StringifyOperator }

enum class BinaryOperator(val op: String): Operator {
    ADD("+"),
    SUB("-"),
    MUL("*"),
    DIV("/"),
    MOD("%"),

    LSHIFT("<<"),
    RSHIFT(">>"),
    RSHIFT_UNSIGNED(">>>"),

    EQUALS("=="),
    NOTEQUALS("!="),

    AND("&&"),
    OR("||"),
    XOR("^"),

    LESS("<"),
    GREATER(">"),
    LESSEQUALS("<="),
    GREATEREQUALS(">="),

    INSTANCEOF("instanceof"),

    // Three-way comparison: of longs, and of floating point where NaN is taken as less or greater
    COMPARE("cmp"),
    COMPARE_LESS("cmpl"),
    COMPARE_GREATER("cmpg");

    val isComparison: Boolean
        get() = this in EQUALS..NOTEQUALS || this in LESS..GREATEREQUALS || this == INSTANCEOF

//    CONCAT("CONCAT")
}