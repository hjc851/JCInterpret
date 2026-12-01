package jcinterpret.core

import jcinterpret.core.memory.stack.StackReference
import jcinterpret.core.trace.RecordList
import jcinterpret.core.trace.TraceRecord
import jcinterpret.signature.SignatureParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.random.Random

class RecordListTest {
    private val method = SignatureParser("LT;m()V").parseQualifiedMethodSignature()

    /** Paths that fork at random do not see what the others go on to do. */
    @Test
    fun `behaves as copying would`() = repeat(200) { seed ->
        val random = Random(seed)
        val paths = mutableListOf(RecordList() to mutableListOf<TraceRecord>())
        repeat(150) { i ->
            val (list, expected) = paths[random.nextInt(paths.size)]
            when (random.nextInt(5)) {
                0 -> paths.add(list.fork() to expected.toMutableList())
                1 -> TraceRecord.InstanceLibraryMethodCall(method, StackReference(random.nextInt(3)), emptyArray(), null).let { list.add(it); expected.add(it) }
                else -> TraceRecord.Halt("$i").let { list.add(it); expected.add(it) }
            }
        }
        for ((list, expected) in paths.shuffled(random)) {
            for (ref in 0..2) assertEquals(
                expected.filterIsInstance<TraceRecord.InstanceLibraryMethodCall>().filter { it.scope == StackReference(ref) },
                list.callsOn(StackReference(ref))
            )
            assertEquals(expected.size, list.size)
            assertEquals(expected, list.seal().flatMap { it.records.asList() })
        }
    }
}
