# JCInterpret

An interpreter that explores the paths of Java programs and records what they do. Code that is provided
is executed, as source or bytecode. Calls to anything else, such as the JDK, are recorded and return
symbolic values. The recorded traces are turned into graphs, by which programs can be compared.

## Running

`pidgeon` generates the traces and graphs of a directory of projects. It needs JDK 25.

    ./gradlew :pidgeon:run --args=/path/to/config.json

```json
{
  "projectsRoot": "sources",
  "output": "traces",
  "globalLibraries": ["lib/some.jar"],
  "maxLoopExecutions": 3,
  "jdkHome": "/path/to/jdk8",
  "languageLevel": "1.8",
  "mode": "source"
}
```

Paths are relative to the configuration. Only `projectsRoot` and `output` are required. The others are
described in `ConfigDocument`. Graphs are written to `graphs`, next to the output. Projects that already
have output are skipped. The exit code is 0 if all succeeded, 1 if some failed (the rest are still
processed), and 2 if the configuration cannot be used.

## Modules

| Module | Purpose |
|---|---|
| `signatures`, `algorithms`, `documents` | Type and method signatures, optimal assignment, configuration and storage |
| `parser`, `entry` | Parsing source and finding entry points, with JDT |
| `core` | The interpreter |
| `graph`, `graph-serialization`, `comparison` | Graphs of traces, their analysis and their similarity |
| `pipeline`, `pidgeon` | From traces to condensed graphs, and the command line |
| `testkit` | Checks interpreted programs against the real JVM |
| `feature`, `testconsole`, `GraphStudio` | Experiments, and an unfinished viewer. Kept compiling, but not maintained |

## How it works

`ExecutionContext` is a small virtual machine whose state is all data, so a path forks by copying it.
Its frames are of three kinds: `InterpretedExecutionFrame` executes JDT syntax trees, decoded as they are
reached; `BytecodeExecutionFrame` executes class files; `SyntheticExecutionFrame` starts entry points and
loads classes. Instructions are shared between paths, so must be immutable. One that needs a class to be
loaded throws a `RetryFault` before taking operands, and is executed again afterwards.

Forks share the records made before them, and method tables are shared by all paths. Graphs are large, so
the pipeline builds them as needed and compares `PreparedGraph`s, which are small and do not refer to them.
How many are built at a time depends on the size of the heap.

## Limits

- There is no solver. A path knows the conditions it decided and no more, so may be infeasible.
- Arrays keep elements by index expression, where different expressions are taken to be different elements.
- Library calls do not throw, call back, or change the objects passed to them.
- A collection is taken to hold what the program is seen to add to it. Otherwise its contents are symbolic.
- Threads, `monitorenter` and assertions have no effect.
- Loops, recursion, instructions and paths are limited. Paths cut short contain a `Truncated` record.
- Source up to Java 25 is supported, other than preview features. The language level is that of `jdkHome`,
  unless `languageLevel` says otherwise. From Java 25, instance `main` methods are entry points.
- `module-info.java` is parsed, but modules do not restrict what can be accessed.
- A dynamic constant of a class file that code of the program computes is not supported.

## Tests

    ./gradlew build

Most are programs that are run by the interpreter, as source and as bytecode, and by the JVM. Symbolic
ones check that each input satisfies exactly one path, which ends as the JVM does. `RandomProgramTest`
generates programs. `OpcodeCoverageTest` and `SourceCoverageTest` have every opcode, operator and kind of
syntax, and fail if one is missing. Known failures are tagged, and fail once they pass.
