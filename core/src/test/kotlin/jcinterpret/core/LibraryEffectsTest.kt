package jcinterpret.core

import jcinterpret.core.trace.TraceRecord
import jcinterpret.testkit.InterpreterHarness
import jcinterpret.testkit.Programs
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicNode
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import kotlin.random.Random

/** What library methods do to the objects they are given, compared with what the library does. */
class LibraryEffectsTest {

    private fun program(name: String, body: String, field: String = "int r") =
        Programs.concrete(name, "import java.util.*; public class T { static $field; public static void main(String[] a) { $body } }")

    private val digits = " r = 0; for (int i = 0; i < x.length; i++) r = r * 10 + x[i];"
    private val listed = " r = 0; for (int e : l) r = r * 10 + e;"

    @TestFactory
    fun arrays() = listOf(
        program("fill", "int[] x = new int[4]; Arrays.fill(x, 7);$digits"),
        program("fill of a range", "int[] x = new int[5]; Arrays.fill(x, 1, 3, 7);$digits"),
        program("fill narrows", "byte[] x = new byte[3]; Arrays.fill(x, (byte) 5);$digits"),
        program("fill beyond", "int[] x = new int[2]; try { Arrays.fill(x, 1, 3, 7); r = 1; } catch (ArrayIndexOutOfBoundsException e) { r = 2; }"),
        program("fill backwards", "int[] x = new int[2]; try { Arrays.fill(x, 2, 1, 7); r = 1; } catch (IllegalArgumentException e) { r = 2; }"),
        program("fill of objects", "String[] x = new String[2]; Arrays.fill(x, \"a\"); r = x[1] == x[0] ? 1 : 2;"),
        program("sort", "int[] x = { 3, 1, 2 }; Arrays.sort(x);$digits"),
        program("sort of a range", "int[] x = { 5, 4, 3, 2, 1 }; Arrays.sort(x, 1, 4);$digits"),
        program("sort of negatives", "int[] x = { 3, -1, 2 }; Arrays.sort(x); r = x[0] * 100 + x[1] * 10 + x[2];"),
        program("sort of characters", "char[] x = { 'c', 'a', 'b' }; Arrays.sort(x); r = \"\" + x[0] + x[1] + x[2];", "String r"),
        program("sort of doubles", "double[] x = { 0.0, -0.0, Double.NaN, -1 }; Arrays.sort(x); r = 1 / x[1] + \" \" + x[3] + x[0];", "String r"),
        program("sort of strings", "String[] x = { \"b\", \"a\", \"c\" }; Arrays.sort(x); r = x[0] + x[1] + x[2];", "String r"),
        program("sort of boxes", "Integer[] x = { 3, 1, 2 }; Arrays.sort(x);$digits"),
        program("sort of nothing", "int[] x = {}; Arrays.sort(x); r = 1;"),
        program("sort of null", "int[] x = null; try { Arrays.sort(x); r = 1; } catch (NullPointerException e) { r = 2; }"),
        program("sort through another name", "int[] x = { 2, 1 }; int[] y = x; Arrays.sort(y);$digits"),
        program("arraycopy", "int[] y = { 1, 2, 3, 4 }; int[] x = new int[5]; System.arraycopy(y, 1, x, 2, 3);$digits"),
        program("arraycopy onto itself, forwards", "int[] x = { 1, 2, 3, 4, 5 }; System.arraycopy(x, 0, x, 1, 4);$digits"),
        program("arraycopy onto itself, backwards", "int[] x = { 1, 2, 3, 4, 5 }; System.arraycopy(x, 1, x, 0, 4);$digits"),
        program("arraycopy of nothing", "int[] x = { 1, 2 }; System.arraycopy(x, 2, x, 0, 0);$digits"),
        program("arraycopy beyond", "int[] x = { 1, 2 }; try { System.arraycopy(x, 1, x, 0, 2); r = 1; } catch (ArrayIndexOutOfBoundsException e) { r = 2; }"),
        program("arraycopy of another type", "int[] x = { 1 }; try { System.arraycopy(x, 0, new long[1], 0, 1); r = 1; } catch (ArrayStoreException e) { r = 2; }"),
        program("arraycopy checks elements", "Object[] y = { \"a\", 1 }; String[] x = new String[2]; try { System.arraycopy(y, 0, x, 0, 2); r = 1; } catch (ArrayStoreException e) { r = x[0] == null ? 2 : 3; }"),
        program("copyOf shorter", "int[] x = Arrays.copyOf(new int[] { 1, 2, 3 }, 2);$digits"),
        program("copyOf longer", "int[] x = Arrays.copyOf(new int[] { 1, 2 }, 4);$digits"),
        program("copyOf is a copy", "int[] y = { 1, 2 }; int[] x = Arrays.copyOf(y, 2); y[0] = 9;$digits"),
        program("copyOf of objects", "String[] x = Arrays.copyOf(new String[] { \"a\" }, 2); r = x[1] == null ? x.length : 9;"),
        program("copyOf negative", "try { Arrays.copyOf(new int[1], -1); r = 1; } catch (NegativeArraySizeException e) { r = 2; }"),
        program("copyOfRange", "int[] x = Arrays.copyOfRange(new int[] { 1, 2, 3, 4 }, 1, 3);$digits"),
        program("copyOfRange beyond the end", "int[] x = Arrays.copyOfRange(new int[] { 1, 2 }, 1, 4);$digits"),
        program("copyOfRange backwards", "try { Arrays.copyOfRange(new int[3], 2, 1); r = 1; } catch (IllegalArgumentException e) { r = 2; }")
    )

    @TestFactory
    fun collections() = listOf(
        program("size", "List<Integer> l = new ArrayList<>(); l.add(5); l.add(6); r = l.size();"),
        program("empty", "List<Integer> l = new ArrayList<>(); r = (l.isEmpty() ? 1 : 2) * 10 + l.size();"),
        program("iterate over nothing", "List<Integer> l = new ArrayList<>(); r = 1; for (int x : l) r = 2;"),
        program("iterate after clear", "List<Integer> l = new ArrayList<>(); l.add(5); l.clear(); l.add(6);$listed"),
        program("get", "List<Integer> l = new ArrayList<>(); l.add(5); l.add(6); r = l.get(1) * 10 + l.get(0);"),
        program("get beyond", "List<Integer> l = new ArrayList<>(); try { l.get(0); r = 1; } catch (IndexOutOfBoundsException e) { r = 2; }"),
        program("set", "List<Integer> l = new ArrayList<>(); l.add(5); l.add(6); r = l.set(0, 7); for (int x : l) r = r * 10 + x;"),
        program("remove by index and by value", "List<Integer> l = new ArrayList<>(); for (int i = 1; i < 6; i++) l.add(i); l.remove(1); l.remove((Integer) 4); l.remove((Integer) 9);$listed"),
        program("remove a string", "List<String> l = new LinkedList<>(); l.add(\"a\"); l.add(\"b\"); boolean b = l.remove(\"a\"); r = (b ? 10 : 20) + l.size();"),
        program("insert", "List<Integer> l = new LinkedList<>(); l.add(0, 1); l.add(0, 2); l.add(1, 3);$listed"),
        program("copy of a collection", "List<Integer> m = new ArrayList<>(); m.add(4); m.add(2); List<Integer> l = new ArrayList<>(m); m.clear();$listed"),
        program("add all", "List<Integer> m = new ArrayList<>(); m.add(4); m.add(2); List<Integer> l = new ArrayList<>(); l.add(1); l.addAll(m);$listed"),
        program("sort", "List<Integer> l = new ArrayList<>(); l.add(3); l.add(1); l.add(2); Collections.sort(l);$listed"),
        program("reverse and swap", "List<Integer> l = new ArrayList<>(); for (int i = 1; i < 5; i++) l.add(i); Collections.reverse(l); Collections.swap(l, 0, 2);$listed"),
        program("add all of an array", "List<Integer> l = new ArrayList<>(); Collections.addAll(l, 4, 5, 6);$listed"),
        program("stack", "Stack<Integer> s = new Stack<>(); s.push(1); s.push(2); s.push(3); r = s.pop() * 100 + s.peek() * 10 + s.size();"),
        program("empty stack", "Stack<Integer> s = new Stack<>(); try { s.pop(); r = 1; } catch (EmptyStackException e) { r = s.empty() ? 2 : 3; }"),
        program("stack in order", "Stack<Integer> l = new Stack<>(); l.push(1); l.push(2);$listed"),
        program("deque as stack", "Deque<Integer> l = new ArrayDeque<>(); l.push(1); l.push(2); l.push(3); r = l.pop(); for (int x : l) r = r * 10 + x;"),
        program("deque as queue", "Queue<Integer> l = new ArrayDeque<>(); l.add(1); l.offer(2); l.add(3); r = l.poll() * 10 + l.peek();"),
        program("empty queue", "Queue<Integer> q = new LinkedList<>(); r = q.poll() == null && q.peek() == null ? 1 : 2; try { q.remove(); } catch (NoSuchElementException e) { r += 10; }"),
        program("null in a deque", "try { new ArrayDeque<Integer>().add(null); r = 1; } catch (NullPointerException e) { r = 2; }"),
        program("null in a list", "List<Integer> l = new ArrayList<>(); l.add(null); r = l.get(0) == null ? l.size() : 9;"),
        program("iterator", "List<Integer> l = new ArrayList<>(); l.add(5); l.add(6); r = 0; Iterator<Integer> i = l.iterator(); while (i.hasNext()) r = r * 10 + i.next();"),
        program("while not empty", "Queue<Integer> q = new LinkedList<>(); q.add(1); r = 0; while (!q.isEmpty()) { int x = q.remove(); r = r * 10 + x; if (x < 4) { q.add(x * 2); } }"),
        program("lists of lists", "List<List<Integer>> g = new ArrayList<>(); for (int i = 0; i < 3; i++) g.add(new ArrayList<>()); g.get(1).add(7); r = 0; for (List<Integer> n : g) r = r * 10 + n.size();"),
        program("negative capacity", "try { new ArrayList<Integer>(-1); r = 1; } catch (IllegalArgumentException e) { r = 2; }"),
        program("objects", "class P { int v; P(int v) { this.v = v; } } List<P> l = new ArrayList<>(); l.add(new P(3)); l.get(0).v = 5; r = l.get(0).v;")
    )

    /** Which source and bytecode have in common, as compilers replace them by their values. */
    @TestFactory
    fun constants() = listOf(
        program("of the library", "r = Integer.MAX_VALUE - 1;"),
        program("that are the least so far", "int least = Integer.MAX_VALUE; for (int x : new int[] { 3, 1, 2 }) if (x < least) least = x; r = least;"),
        program("of floating point", "r = Double.NaN == Double.NaN ? 1 : 2;"),
        program("of characters", "r = Character.MAX_VALUE;"),
        program("of the program do not initialise it", "class K { static final int C = 3; } class N { } r = K.C;"),
        Programs.concrete("that would initialise if they were not", "class K { static final int C = 3; static final Integer D = 4; static { T.r = 5; } } public class T { static int r; public static void main(String[] a) { r = 0; int x = K.C; r = r * 10 + x; x = K.D; r = r * 10 + x; } }")
    )

    @TestFactory
    fun functions() = listOf(
        program("Math", "r = Math.abs(-3) * 100 + Math.max(4, 5) * 10 + Math.min(1, 2);"),
        program("Math of doubles", "r = Math.sqrt(16.0) + Math.pow(2, 10) + Math.floor(-1.5) + Math.round(2.5);", "double r"),
        program("Math throws", "try { Math.addExact(Integer.MAX_VALUE, 1); r = 1; } catch (ArithmeticException e) { r = 2; }"),
        program("parse", "r = Integer.parseInt(\"12\") + Integer.parseInt(\"-5\");"),
        program("parse fails", "try { Integer.parseInt(\"x\"); r = 1; } catch (NumberFormatException e) { r = 2; }"),
        program("strings", "String s = \"hello\"; r = s.length() * 100 + s.indexOf(\"l\") * 10 + s.charAt(1) % 10;"),
        program("strings of strings", "r = \"hello\".substring(1, 3).toUpperCase() + \" x \".trim() + \"ab\".replace('a', 'c');", "String r"),
        program("string fails", "try { \"abc\".charAt(5); r = 1; } catch (StringIndexOutOfBoundsException e) { r = 2; }"),
        program("compare strings", "r = \"a\".compareTo(\"b\") + (\"abc\".startsWith(\"ab\") ? 10 : 20) + (\"\".isEmpty() ? 100 : 200);"),
        program("characters", "r = (Character.isDigit('5') ? 1 : 2) + Character.getNumericValue('7') * 10 + Character.toUpperCase('a');"),
        program("loop over characters", "String s = \"1+2\"; r = 0; for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (Character.isDigit(c)) r += c - '0'; }"),
        program("toString of numbers", "r = Integer.toString(5) + Double.toString(1.5) + Integer.toBinaryString(5);", "String r")
    )

    @TestFactory
    fun optionals() = listOf(
        program("of and get", "r = Optional.of(5).get() + Optional.of(Optional.of(2)).get().get() * 10;"),
        program("strings", "r = Optional.of(\"ab\").get() + Optional.ofNullable(\"c\").orElse(\"d\") + Optional.<String>empty().orElse(\"e\");", "String r"),
        program("whether there is one", "r = (Optional.of(1).isPresent() ? 1 : 2) + (Optional.empty().isPresent() ? 10 : 20) + (Optional.ofNullable(null).isPresent() ? 100 : 200);"),
        program("get of none", "try { Optional.empty().get(); r = 1; } catch (NoSuchElementException e) { r = 2; }"),
        program("of null", "try { Optional.of(null); r = 1; } catch (NullPointerException e) { r = 2; }")
    )

    @Test
    fun `what an optional gives back is what it was made of`() {
        val values = finalValues("Scanner s = new Scanner(System.in); int x = s.nextInt(); r = Optional.of(Optional.of(x)).get().get() - x;")
        val difference = values.single() as jcinterpret.core.memory.stack.BinaryOperationValue
        assertEquals(difference.rhs, difference.lhs)
    }

    //
    //  What is not known
    //

    private fun traces(body: String) = InterpreterHarness.run("T", "import java.util.*; public class T { static int r; int f; public static void main(String[] a) { $body } }")

    private fun finalValues(body: String) = traces(body).map { t -> t.records.filterIsInstance<TraceRecord.StaticFieldPut>().last().newValue }

    /** A stale answer would be a constant. */
    @Test
    fun `what may have changed is not known`() {
        val unknown = listOf(
            "int[] x = { 1, 2 }; Arrays.sort(x, a.length, 2); r = x[0];",
            "int[] x = { 1, a.length }; Arrays.sort(x); r = x[0];",
            "int[] x = { 1, 2 }; Arrays.fill(x, a.length, 2, 7); r = x[0];",
            "int[] x = { 1, 2 }; System.arraycopy(new int[2], 0, x, a.length, 1); r = x[0];",
            "int[] x = { 1, 2 }; Arrays.setAll(x, i -> i); r = x[0];",
            "List<Integer> l = new ArrayList<>(); l.add(1); l.add(a.length, 2); r = l.size();",
            "List<Integer> l = new ArrayList<>(); l.add(1); l.add(2); Collections.shuffle(l); r = l.get(0);",
            "List<Integer> l = new ArrayList<>(); l.add(1); l.add(2); l.removeIf(x -> x > 1); r = l.size();",
            "List<Integer> l = new ArrayList<>(); l.add(1); Iterator<Integer> i = l.iterator(); i.next(); i.remove(); r = l.size();",
            "List<Integer> l = new ArrayList<>(Arrays.asList(1, 2)); r = l.size();",
            "Integer[] x = { 1, 2 }; Arrays.sort(x, Collections.reverseOrder()); r = x[0];",
            "List<Integer> l = new ArrayList<>(); l.add(1); l.add(2); ListIterator<Integer> i = l.listIterator(); r = l.get(0);"
        )
        for (body in unknown) for (value in finalValues(body)) assertFalse(value is jcinterpret.core.memory.stack.ConcreteValue<*>, "$body: $value")
    }

    private val readFully = "java.io.DataInputStream d = new java.io.DataInputStream(System.in); "

    private fun runBoth(source: String): List<Pair<String, List<jcinterpret.core.trace.ExecutionTrace>>> {
        val directory = java.nio.file.Files.createTempDirectory("effects")
        try {
            val file = java.nio.file.Files.writeString(directory.resolve("T.java"), source)
            assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-nowarn", "-d", directory.toString(), file.toString()))
            return listOf("source" to InterpreterHarness.run("T", source), "bytecode" to InterpreterHarness.runBytecode("T", directory))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    /** As [finalValues], by either engine. */
    private fun valuesOfBoth(body: String): List<Pair<String, jcinterpret.core.memory.stack.StackValue>> {
        val source = "import java.util.*; public class T { static int r; interface P { void print(int[] x); } public static void main(String[] a) throws Throwable { $body } }"
        return runBoth(source).flatMap { (engine, traces) ->
            val values = traces.mapNotNull { t -> t.records.filterIsInstance<TraceRecord.StaticFieldPut>().lastOrNull()?.newValue }
            assertTrue(values.isNotEmpty(), "$engine: $body: ${traces.map { it.records.last() }}")
            values.map { engine to it }
        }
    }

    @Test
    fun `a library call may change an array that it is passed`() {
        for (body in listOf(
            "byte[] x = new byte[4]; System.in.read(x); r = x[0];",
            "byte[] x = new byte[4]; System.in.read(x, 0, 4); r = x[0];",
            "byte[] x = new byte[4]; x[1] = 5; byte[] y = x; System.in.read(y); r = x[1];",
            "${readFully}byte[] x = new byte[4]; d.readFully(x); r = x[3];",
            "char[] x = new char[2]; new java.io.InputStreamReader(System.in).read(x); r = x[0];",
            "char[] x = new char[2]; \"ab\".getChars(0, 2, x, 0); r = x[1];",
            "int[] x = { 1 }; java.lang.reflect.Array.set(x, 0, 2); r = x[0];",
            "Integer[] x = { 1 }; Integer[] y = new TreeSet<Integer>().toArray(x); r = x[0];",
            // Nothing is known of what it does, whatever it is called
            "int[] x = { 1 }; P p = (P) System.getProperties().get(a); p.print(x); r = x[0];"
        )) for ((engine, value) in valuesOfBoth(body)) assertFalse(value is jcinterpret.core.memory.stack.ConcreteValue<*>, "$engine: $body: $value")
    }

    @Test
    fun `the rows of an array may be changed as well`() {
        val rows = "int[] row = { 1 }; int[][] x = { row }; java.util.function.BiConsumer<Integer, Integer> c = null; Q q = (Q) System.getProperties().get(a); q.take(x); r = row[0];"
        val source = "public class T { static int r; interface Q { void take(int[][] x); } public static void main(String[] a) { $rows } }"
        for ((engine, traces) in runBoth(source)) for (t in traces) {
            val value = t.records.filterIsInstance<TraceRecord.StaticFieldPut>().last().newValue
            assertFalse(value is jcinterpret.core.memory.stack.ConcreteValue<*>, engine)
        }
    }

    @Test
    fun `an array that is only read is still known`() {
        for (body in listOf(
            "char[] x = { 5 }; System.out.println(x); r = x[0];",
            "byte[] x = { 5 }; System.out.write(x, 0, 1); r = x[0];",
            "char[] x = { 5 }; new StringBuilder().append(x); r = x[0];",
            "char[] x = { 5 }; String s = new String(x); r = x[0];",
            "char[] x = { 5 }; String s = String.valueOf(x); r = x[0];",
            "int[] x = { 5 }; String s = Arrays.toString(x); r = x[0];",
            "int[] x = { 5 }; boolean b = Arrays.equals(x, x); int h = Arrays.hashCode(x); r = x[0];",
            "int[] x = { 5 }; int i = Arrays.binarySearch(x, 4); r = x[0];",
            "int[] x = { 5 }; new HashMap<String, int[]>().put(\"a\", x); r = x[0];",
            "int[] x = { 5 }; new PriorityQueue<int[]>().add(x); r = x[0];",
            "int[] x = { 5 }; System.out.println(String.format(\"%s\", x)); r = x[0];",
            // It is the array of both that is passed, and not what is in it
            "int[] x = { 5 }; int[] y = { 6 }; Objects.hash(x, y); r = x[0];",
            "byte[] x = { 5 }; System.in.read(null); r = x[0];"
        )) for ((engine, value) in valuesOfBoth(body)) assertEquals("5", (value as? jcinterpret.core.memory.stack.ConcreteValue<*>)?.number()?.toString(), "$engine: $body: $value")
    }

    @Test
    fun `an array from a library call can be of a subtype`() {
        val known = mapOf(
            "String[] x = new TreeSet<String>().toArray(new String[0]); r = 5;" to "5",
            "Object o = new TreeSet<String>().toArray(); try { String[] s = (String[]) o; r = 5; } catch (ClassCastException e) { r = 6; }" to "5",
            "Object[] o = new TreeSet<int[]>().toArray(); try { int[][] s = (int[][]) o; r = 5; } catch (ClassCastException e) { r = 6; }" to "5",
            // Those that the program created are not, also once their elements are unknown
            "Object[] o = new Object[1]; try { String[] s = (String[]) o; r = 5; } catch (ClassCastException e) { r = 6; }" to "6",
            "Object[] o = new Object[1]; new TreeSet<String>().toArray(o); try { String[] s = (String[]) o; r = 5; } catch (ClassCastException e) { r = 6; }" to "6",
            "Object[] o = new String[1]; new TreeSet<String>().toArray(o); try { o[0] = 1; r = 5; } catch (ArrayStoreException e) { r = 6; }" to "6",
            "Object[] o = new String[1]; new TreeSet<String>().toArray(o); Object[] p = o.clone(); try { p[0] = 1; r = 5; } catch (ArrayStoreException e) { r = 6; }" to "6",
            "Object[] o = new String[1]; new TreeSet<String>().toArray(o); if (a.length > 3) o[0] = null; try { o[0] = 1; r = 5; } catch (ArrayStoreException e) { r = 6; }" to "6",
            // What it was cast to is what it is from then on
            "Object o = new TreeSet<String>().toArray(); String[] s = (String[]) o; try { Integer[] i = (Integer[]) o; r = 5; } catch (ClassCastException e) { r = 6; }" to "6"
        )
        for ((body, expected) in known) for ((engine, value) in valuesOfBoth(body)) assertEquals(expected, (value as? jcinterpret.core.memory.stack.ConcreteValue<*>)?.number()?.toString(), "$engine: $body: $value")
    }

    /** The size was decided before the cast, so is not to be made up again by it. */
    @Test
    fun `a cast array keeps what is known of it`() {
        val body = "Object o = new TreeSet<String>().toArray(); Object[] x = (Object[]) o; r = x.length; String[] s = (String[]) o; r = s.length;"
        for ((engine, traces) in runBoth("import java.util.*; public class T { static int r; public static void main(String[] a) { $body } }")) {
            val (before, after) = traces.single { t -> t.records.filterIsInstance<TraceRecord.StaticFieldPut>().size == 2 }.records.filterIsInstance<TraceRecord.StaticFieldPut>().map { it.newValue }
            assertEquals(before, after, engine)
        }
    }

    @Test
    fun `an array that was changed keeps its size`() {
        for ((engine, value) in valuesOfBoth("byte[] x = new byte[4]; System.in.read(x); r = x.length;")) assertEquals("4 INT", value.label(), engine)
    }

    @Test
    fun `changing an array in one path does not in another`() {
        val values = valuesOfBoth("byte[] x = { 5 }; if (a.length > 3) System.in.read(x); r = x[0];")
        for ((_, ofEngine) in values.groupBy { it.first }) assertEquals(1, ofEngine.count { it.second is jcinterpret.core.memory.stack.ConcreteValue<*> })
    }

    /** Values are told apart by identity in graphs, so code that is executed again has to make its own. */
    @Test
    fun `executing an expression again does not reuse its values`() {
        for (expression in listOf("-x", "~x", "x + 5", "x + 'a'", "x + (a == null ? 1 : 2)", "x++", "x += 3", "\"a\".length() + x")) {
            val operands = traces("int x = a.length; for (int i = 0; i < 4; i++) r = $expression;").first().records
                .filterIsInstance<TraceRecord.StackTransformation>()
                .flatMap { listOf(it.lhs, it.rhs) }
                .filterIsInstance<jcinterpret.core.memory.stack.ConcreteValue<*>>()
            val repeated = operands.filter { it.value != 0 }.groupBy { System.identityHashCode(it) }.filter { it.value.size > 2 }
            assertEquals(emptyMap<Int, Any>(), repeated, expression)
        }
    }

    /** Objects are copied when a path uses them, so what it does to one must not show in another. */
    @Test
    fun `paths do not share objects`() {
        val results = finalValues("int[] x = { 1 }; T t = new T(); t.f = 1; T u = t; if (a.length > 3) { t.f = 2; x[0] = 2; } else if (a.length > 1) { u.f = 3; x[0] = 3; } r = t.f * 10 + x[0];")
        assertEquals(listOf("11 INT", "22 INT", "33 INT"), results.map { it.label() }.sorted())
    }

    @Test
    fun `calls are still recorded`() {
        val calls = traces("List<Integer> l = new ArrayList<>(); l.add(1); r = l.size() + Math.abs(-1); int[] x = { 1 }; Arrays.sort(x);").single().records.mapNotNull {
            when (it) {
                is TraceRecord.InstanceLibraryMethodCall -> it.method.methodSignature.name
                is TraceRecord.StaticLibraryMethodCall -> it.method.methodSignature.name
                else -> null
            }
        }
        assertEquals(listOf("<init>", "add", "size", "abs", "sort"), calls)
    }

    @Test
    fun `paths do not share what a collection holds`() {
        val results = finalValues("List<Integer> l = new ArrayList<>(); l.add(1); if (a.length > 3) l.add(2); else l.clear(); r = l.size();")
        assertEquals(setOf("0 INT", "2 INT"), results.map { it.label() }.toSet())
    }

    @Test
    fun `a class of the program can extend a collection`() {
        val source = "import java.util.*; class L extends ArrayList<Integer> { public int size() { return 42; } } public class T { static int r; public static void main(String[] a) { L l = new L(); l.add(1); r = l.size(); } }"
        val value = InterpreterHarness.run("T", source).single().records.filterIsInstance<TraceRecord.StaticFieldPut>().single().newValue
        assertEquals("42 INT", value.label())
    }

    //
    //  Operations at random
    //

    private val operations = mapOf(
        "ArrayList" to listOf("c.add(%v)", "c.add(%i, %v)", "n = c.get(%i)", "n = c.set(%i, %v)", "n = c.remove(%i)", "n = c.remove((Object) %v) ? 1 : 0", "n = c.size()", "n = c.isEmpty() ? 1 : 2", "Collections.reverse(c)", "Collections.sort(c)", "Collections.swap(c, %i, %i)", "c.addAll(d)", "c.sort(null)", "Collections.fill(c, %v)"),
        "LinkedList" to listOf("c.add(%v)", "c.add(%i, %v)", "n = c.get(%i)", "c.addFirst(%v)", "c.addLast(%v)", "n = c.removeFirst()", "n = c.removeLast()", "c.push(%v)", "n = c.pop()", "q = c.poll()", "q = c.peek()", "q = c.pollLast()", "q = c.peekLast()", "n = c.getFirst()", "n = c.getLast()", "n = c.element()", "c.offerFirst(%v)", "n = c.size()"),
        "Vector" to listOf("c.add(%v)", "c.addElement(%v)", "n = c.elementAt(%i)", "n = c.firstElement()", "n = c.lastElement()", "c.insertElementAt(%v, %i)", "c.setElementAt(%v, %i)", "c.removeElementAt(%i)", "n = c.get(%i)", "n = c.size()"),
        "Stack" to listOf("c.push(%v)", "n = c.push(%v)", "n = c.pop()", "n = c.peek()", "n = c.empty() ? 1 : 2", "c.add(%v)", "n = c.get(%i)", "n = c.remove(%i)", "n = c.size()"),
        "ArrayDeque" to listOf("c.push(%v)", "n = c.pop()", "q = c.poll()", "q = c.peek()", "c.offer(%v)", "c.addFirst(%v)", "c.addLast(%v)", "q = c.pollLast()", "n = c.getFirst()", "n = c.removeLast()", "n = c.size()", "n = c.remove()", "n = c.remove((Object) %v) ? 1 : 0")
    )

    /** Each operation, failing ones included, contributes to a number, as does what is held at the end. */
    @TestFactory
    fun `operations at random`(): List<DynamicNode> = operations.flatMap { (type, operations) -> (0 until 25).map { seed ->
        val random = Random(seed * 31 + type.hashCode())
        var adds = 0
        val body = (0 until 14).joinToString(" ") {
            var operation = (operations + listOf("c.add(%v)", "c.add(%v)", if (random.nextInt(8) == 0) "c.clear()" else "c.add(%v)").filter { adds < 8 || "(%v)" !in it && ", %v" !in it && "%v," !in it && "addAll" !in it }).random(random)
            // No more elements than a loop will go around for
            if ("add" in operation || "offer" in operation || "push" in operation || "insert" in operation) adds += if ("addAll" in operation) 2 else 1
            while ("%v" in operation) operation = operation.replaceFirst("%v", "${random.nextInt(6)}")
            while ("%i" in operation) operation = operation.replaceFirst("%i", "${random.nextInt(-1, 5)}")
            "n = 0; q = null; try { $operation; } catch (IndexOutOfBoundsException e) { n = 7; } catch (NoSuchElementException e) { n = 8; } catch (EmptyStackException e) { n = 9; } if (q != null) n = q; r = r * 31 + n;"
        }
        program("$type $seed", "r = 0; int n; Integer q; $type<Integer> c = new $type<>(); List<Integer> d = new ArrayList<>(); d.add(4); d.add(2); $body for (int x : c) r = r * 31 + x;")
    } }

    @TestFactory
    fun `arrays at random`(): List<DynamicNode> = (0 until 60).map { seed ->
        val random = Random(seed)
        fun i() = random.nextInt(-1, 7)
        val body = (0 until 12).joinToString(" ") {
            val operation = when (random.nextInt(8)) {
                0 -> "Arrays.sort(x)"
                1 -> "Arrays.sort(x, ${i()}, ${i()})"
                2 -> "Arrays.fill(x, ${i()}, ${i()}, ${random.nextInt(9)})"
                3 -> "System.arraycopy(x, ${i()}, y, ${i()}, ${i()})"
                4 -> "System.arraycopy(y, ${i()}, y, ${i()}, ${i()})"
                5 -> "x = Arrays.copyOf(y, ${i()})"
                6 -> "y = Arrays.copyOfRange(x, ${i()}, ${i()})"
                else -> "x[${i()}] = ${random.nextInt(9)}"
            }
            "try { $operation; } catch (ArrayIndexOutOfBoundsException e) { r = r * 31 + 1; } catch (IllegalArgumentException e) { r = r * 31 + 2; } catch (NegativeArraySizeException e) { r = r * 31 + 3; }"
        }
        program("$seed", "r = 0; int[] x = { 5, 3, 8, 1, 9 }, y = { 2, 7, 4, 6 }; $body for (int v : x) r = r * 31 + v; for (int v : y) r = r * 31 + v;")
    }
}
