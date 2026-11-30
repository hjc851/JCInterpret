package jcinterpret.core.ctx.frame.interpreted

import jcinterpret.core.descriptors.TypeDescriptor
import jcinterpret.core.memory.stack.StackValue
import java.util.*

class Locals (
    val scopes: Stack<Scope> = Stack()
) {
    init {
        if (scopes.isEmpty()) scopes.push(Scope(null))
    }

    private val currentScope: Scope
        get() = scopes.peek()

    fun allocate(name: String, type: TypeDescriptor) = currentScope.allocate(name, type)

    fun assign(name: String, value: StackValue) {
        val local = currentScope.find(name) ?: throw IllegalStateException("Variable $name is not allocated")
        local.value = value
    }

    fun resolve(name: String): StackValue =
        find(name) ?: throw IllegalStateException("Variable $name is not allocated")

    fun find(name: String): StackValue? = currentScope.find(name)?.value

    fun push() {
        scopes.push(Scope(currentScope))
    }

    fun pop() {
        scopes.pop()
    }

    class Scope(
        val parent: Scope?,
        val storage: MutableMap<String, Local> = mutableMapOf()
    ) {
        data class Local(val name: String, val type: TypeDescriptor, var value: StackValue)

        fun allocate(name: String, type: TypeDescriptor) {
            storage[name] = Local(name, type, type.defaultValue)
        }

        fun find(name: String): Local? = storage[name] ?: parent?.find(name)
    }
}
