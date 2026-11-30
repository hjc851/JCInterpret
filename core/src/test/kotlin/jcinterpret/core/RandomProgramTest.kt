package jcinterpret.core

import jcinterpret.testkit.Programs
import org.junit.jupiter.api.TestFactory
import kotlin.random.Random

/** Generated programs, which combine features in ways that nobody thought to write a test for. */
class RandomProgramTest {

    /** Generates code over the `int` variables [names] and the array `z`, all of which are in scope. */
    private class Generator(private val random: Random, private val names: List<String>, private val symbolic: Boolean, private val modern: Boolean = false) {
        private var loops = 0
        private var depth = 0

        private fun pick(vararg options: () -> String) = options.random(random)()
        private fun name() = names.random(random)

        private fun fresh() = "v${loops++}"

        /** Uses records, patterns and switch expressions. */
        private fun modernExpression(d: Int): String {
            val x = fresh()
            val y = fresh()
            return pick(
                { "(switch (${expression(d - 1)} & 3) { case 0 -> ${expression(d - 1)}; case 1, 2 -> { ${statement(0)} yield 0 + ${expression(d - 1)}; } default -> ${expression(d - 1)}; })" },
                { "(switch (${expression(d - 1)} & 1) { case 0: ${statement(0)} default: yield 0 + ${expression(d - 1)}; })" },
                { "(box(${expression(d - 1)}) instanceof Integer $x && $x > ${expression(0)} ? $x : ${expression(d - 1)})" },
                { "(new P(${expression(d - 1)}, box(${expression(d - 1)})) instanceof P(int $x, Integer $y) ? $x ^ $y : ${expression(0)})" },
                { "(new P(${expression(0)}, null) instanceof P(var $x, Integer $y) ? $y : ${expression(d - 1)})" },
                { "(switch (box(${expression(d - 1)})) { case Integer $x when $x < ${random.nextInt(-5, 6)} -> ${expression(0)}; case Integer $y -> $y + ${expression(0)}; case P(var _, var _) -> 1; default -> 0; })" },
                { "(switch ((Object) new P(${expression(d - 1)}, \"s\")) { case P(int $x, Integer _) -> $x; case P(int $x, String _) when ($x & 3) != ${random.nextInt(0, 4)} -> $x; default -> ${expression(0)}; })" },
                { "(new P(${expression(d - 1)}, null).x())" }
            )
        }

        fun expression(d: Int): String = if (modern && d > 0 && random.nextInt(3) == 0) modernExpression(d) else if (d == 0) pick({ name() }, { random.nextInt(-9, 10).toString().let { if (it.startsWith("-")) "($it)" else it } })
        else pick(
            { expression(0) },
            { "(${expression(d - 1)} ${listOf("+", "-", "*", "&", "|", "^").random(random)} ${expression(d - 1)})" },
            { "(${expression(d - 1)} ${listOf("<<", ">>", ">>>").random(random)} ${random.nextInt(0, 5)})" },
            { "(${expression(d - 1)} ${listOf("/", "%").random(random)} ${random.nextInt(1, 6)})" },
            { "(${condition(d - 1)} ? ${expression(d - 1)} : ${expression(d - 1)})" },
            { "(${listOf("byte", "short", "char", "int").random(random)}) ${expression(d - 1)}".let { "($it)" } },
            { "(int) ((long) ${expression(d - 1)} * 3L)".let { "($it)" } },
            { "z[${random.nextInt(0, 3)}]" },
            { "(~${expression(d - 1)})" },
            { if (symbolic) name() else "(${name()}${listOf("++", "--").random(random)})" }
        )

        fun condition(d: Int): String = if (d <= 0) "(${expression(0)} ${listOf("<", ">", "<=", ">=", "==", "!=").random(random)} ${expression(0)})"
        else pick(
            { "(${expression(d - 1)} ${listOf("<", ">", "<=", ">=", "==", "!=").random(random)} ${expression(d - 1)})" },
            { "(${condition(d - 1)} && ${condition(d - 1)})" },
            { "(${condition(d - 1)} || ${condition(d - 1)})" },
            { "(!${condition(d - 1)})" }
        )

        fun block(d: Int) = "{ " + (1..random.nextInt(1, 4)).joinToString(" ") { statement(d) } + " }"

        fun statement(d: Int): String {
            if (d == 0) return "${name()} ${listOf("=", "+=", "-=", "*=", "^=").random(random)} ${expression(if (symbolic) 1 else 2)};"
            return pick(
                { statement(0) },
                { statement(0) },
                { "z[${random.nextInt(0, 3)}] = ${expression(1)};" },
                { "if (${condition(1)}) ${block(d - 1)}" },
                { "if (${condition(1)}) ${block(d - 1)} else ${block(d - 1)}" },
                { loop(d) },
                { "switch (${expression(1)} & 3) { case 0: ${statement(d - 1)} ${jump()} case 1: ${statement(d - 1)} break; default: ${statement(d - 1)} ${jump()} case 2: ${statement(d - 1)} }" },
                { "try { ${statement(d - 1)} if (${condition(0)}) throw new RuntimeException(); ${statement(d - 1)} } catch (RuntimeException e${loops++}) ${block(d - 1)}" },
                { "try { ${statement(d - 1)} if (${condition(0)}) throw new IllegalStateException(); } catch (IllegalStateException e${loops++}) ${block(d - 1)} finally ${block(0)}" }
            )
        }

        private fun jump() = if (random.nextBoolean()) "if (${condition(0)}) break;" else ""

        private fun loop(d: Int): String {
            if (depth >= 2) return statement(0)
            val i = "i${loops++}"
            val bound = random.nextInt(1, 4)
            depth++
            val leave = if (random.nextBoolean()) "if (${condition(0)}) ${listOf("break", "continue").random(random)};" else ""
            val body = "${statement(d - 1)} $leave ${statement(d - 1)}"
            depth--
            return pick(
                { "for (int $i = 0; $i < $bound; $i++) { $body }" },
                { "for (int $i : z) { $body }" },
                { "{ int $i = 0; while ($i++ < $bound) { $body } }" },
                { "{ int $i = 0; do { $body } while (++$i < $bound); }" }
            )
        }
    }

    @TestFactory
    fun concrete() = (1..300).map { seed ->
        val random = Random(seed)
        val names = listOf("p", "q", "s")
        val generator = Generator(random, names, false)
        val body = (1..6).joinToString("\n") { generator.statement(3) }
        val init = names.joinToString(" ") { "int $it = ${random.nextInt(-9, 10)};" }
        Programs.concrete("seed $seed", "public class T { static int r; public static void main(String[] a) { $init int[] z = {1, -2, 3};\n$body\nr = p ^ q * 31 ^ s * 17 ^ z[0] + z[1] + z[2]; } }")
    }

    @TestFactory
    fun symbolic() = (1..200).map { seed ->
        val generator = Generator(Random(seed), listOf("p", "q", "s"), true)
        val body = (1..3).joinToString("\n") { generator.statement(2) }
        val int = Int::class.javaPrimitiveType!!
        val values = listOf(-7, 0, 1, 5)
        Programs.symbolic(
            "seed $seed",
            "public class T { static int r; public static void main(int p, int q) { int s = 3; int[] z = {1, p, 3};\n$body\nr = p ^ q * 31 ^ s * 17 ^ z[0] + z[1] + z[2]; } }",
            listOf(int, int),
            values.flatMap { p -> values.map { q -> listOf<Any?>(p, q) } },
            config = ExecutionConfig(maxPaths = 4000)
        )
    }

    private val helpers = "record P(int x, Object y) { } static Object box(Object o) { return o; }"

    @TestFactory
    fun modernConcrete() = (1..200).map { seed ->
        val random = Random(seed)
        val names = listOf("p", "q", "s")
        val generator = Generator(random, names, false, modern = true)
        val body = (1..5).joinToString("\n") { generator.statement(3) }
        val init = names.joinToString(" ") { "int $it = ${random.nextInt(-9, 10)};" }
        Programs.concrete("seed $seed", "public class T { static int r; $helpers public static void main(String[] a) { $init int[] z = {1, -2, 3};\n$body\nr = p ^ q * 31 ^ s * 17 ^ z[0] + z[1] + z[2]; } }", release = 25)
    }

    @TestFactory
    fun modernSymbolic() = (1..150).map { seed ->
        val generator = Generator(Random(seed), listOf("p", "q", "s"), true, modern = true)
        val body = (1..3).joinToString("\n") { generator.statement(2) }
        val int = Int::class.javaPrimitiveType!!
        val values = listOf(-7, 0, 1, 5)
        Programs.symbolic(
            "seed $seed",
            "public class T { static int r; $helpers public static void main(int p, int q) { int s = 3; int[] z = {1, p, 3};\n$body\nr = p ^ q * 31 ^ s * 17 ^ z[0] + z[1] + z[2]; } }",
            listOf(int, int), values.flatMap { p -> values.map { q -> listOf<Any?>(p, q) } },
            config = ExecutionConfig(maxPaths = 4000), release = 25
        )
    }
}
