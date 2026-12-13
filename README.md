# JCInterpret

An interpreter that explores the paths of Java programs and records what they do. Code that is pr*ovided
is executed, as source or bytecode. Calls to anything else, such as the JDK, are recorded and return
symbolic values. The recorded traces are turned into graphs, by which programs can be compared.

## Running

`pidgeon` generates the tr*aces and graphs of a directory of projects. It needs JDK 25.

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

With `"compare": true` the projects are also compared, as submissions for the same task, and the pairs written to
`similarity.csv`. How similar independent solutions are differs greatly between tasks, so there is no similarity
that is suspicious in itself. `standOut` is how far a pair is above what either of the two has in common with the
other submissions, by which it is `unusual` from 3.5. It takes at least 7 projects, most of them independent, and of
fewer than about 15 a pair has to stand out further, as what the others have in common is less certain.

With `"fragments": true`, projects may be fragments of larger programs, such as single methods, that use types,
fields and methods that are not there. Those are taken to be of a library: what a method that is not there returns is
not known, other than by the type that where it is used asks for, and fields that are not there have values that are
not known until they are set.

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
How many are built at a time depends on the size of the heap. Traces are written as paths end, each by
itself, and read as they are needed (`TraceStore`).

If there are more paths than can be explored, those are preferred that start with a way of a branch that was taken
the least, where a branch is told apart by the calls that lead to it. Otherwise all are spent on what comes first,
such as the reading of input.

Nodes match if they are of the same `Kinds`: operators and methods by what they are called, values by what they
are, and objects by their class if it is of the library, or otherwise by what they consist of. Names chosen by the
program make no difference.

How a program reads and writes is not compared (`InputOutput`). Readers, writers and calls that only pass on what
is read are dropped, so are whether there is more to read and what follows only from that. What is read comes
from calls of one kind, as does what is written. Numbers and characters that a program parses from bytes itself
are taken as read (`Bytes`). Otherwise the template that contest submissions read with decides how alike they are.

Objects of the heap are shared by paths until used, so nothing may hold on to one across a fork. Expressions are
decoded once for all paths. As values are told apart by identity, decoded instructions must not contain any.

## Limits

- There is no solver. A path knows the conditions it decided and no more, so may be infeasible.
- Arrays keep elements by index expression, where different expressions are taken to be different elements.
- Library calls do not throw, call back, or change the objects passed to them. Arrays are an exception: those that
  a call takes as such become unknown, unless it is known to only read them. So are calls that `Library` models: of arrays, of lists, stacks and queues, and functions of values that are known. Where what a modelled
  call does is uncertain, what it could have changed becomes unknown. A library object that keeps an array is
  not followed, so later calls on it do not change the array.
- Other collections are taken to hold what the program is seen to add to them, or else their contents are symbolic.
- Iterating does not notice that a collection was changed meanwhile.
- Threads, `monitorenter` and assertions have no effect.
- Pidgeon takes input to never run out (`endlessInput`): there is always more to read, and a buffer read into is
  filled. A line or token read is never null. Paths in which input ends are not explored, as they would otherwise be
  at each read.
- Pidgeon also takes input to be as it usually is (`typicalInput`): numbers of two digits, one to a line. A program
  that reads bytes itself, from a buffer or one at a time, so takes one path for each number it reads, rather than
  forking at each byte. Only how a single byte is classified, as white space, a sign, a digit or the end, is decided so. What it
  reads remains symbolic, and what the program does with it forks as usual. A program that expects other input, such
  as a line of fields split by a character, is so explored less.
- Loops, recursion, instructions and paths are limited. Paths cut short contain a `Truncated` record.
- What is not supported, or cannot be resolved, ends the path that gets to it with a `Truncated` record. An entry
  point only fails if that is so of all of its paths.
- Source up to Java 25 is supported, other than preview features. The language level is that of `jdkHome`,
  unless `languageLevel` says otherwise. From Java 25, instance `main` methods are entry points.
- `module-info.java` is parsed, but modules do not restrict what can be accessed.
- A dynamic constant of a class file that code of the program computes is not supported.
- In fragments, what is not there is opaque: its methods do not throw, so code that catches what they throw is not
  reached, and a collection that is not known is gone through by an iterator of what is not known.

## Evaluation

Of `dd5edfc`, with `maxLoopExecutions` 3, `maxPaths` 200 and `maxRecursiveCalls` 2. AUC is how often a copy scores
higher than a pair that is not one. Tokens are the plain alternative: sequences of 5, without names and literals.

| Data | Programs run | Copies / others | AUC | Before `InputOutput` | Tokens |
|---|---|---|---|---|---|
| [IR-Plag](https://github.com/oscarkarnalim/sourcecodeplagiarismdataset) (Apache-2.0), exercises | 467 of 467 | 355 / 105 | 0.851 | 0.849 | 0.687 |
| [Criminal Minds](https://zenodo.org/records/19115559) (CC BY 4.0), disguised by students | 37 of 45 | 27 / 261 | 0.992 | 0.993 | 0.975 |
| The same, with its package names repaired | 43 of 45 | 33 / 342 | 0.993 | 0.994 | 0.982 |
| [ConPlag](https://zenodo.org/records/7332790) (CC BY 4.0), contests, as submitted | 985 of 985 | 251 / 660 | 0.855 | 0.765 | 0.799 |

Those that were not run do not compile. One of each of the latter two only ran in part, as some of its paths get to
something that is not resolved. The package names of Criminal Minds were only partly anonymised, which is repaired
by replacing `edu.kit.kastel` with `edu.uni1.group` throughout.

95% intervals of the difference, by resampling exercises, programs or problems:

- Better than tokens beyond doubt on IR-Plag (0.079 to 0.283). Likely on ConPlag (-0.004 to 0.115) and on the repaired
  Criminal Minds (0.000 to 0.023). JPlag has an AUC of 0.966 on the latter, by the scores that are published with it.
- Better than before on ConPlag (0.058 to 0.126), where copies that read input in another way than the original were
  scored as if they were not copies. The others do not change (IR-Plag -0.029 to 0.037, Criminal Minds -0.004 to 0.001).
- Since then, on ConPlag, following more ways of reading bytes and taking input as it usually is (`typicalInput`) raised
  the AUC from 0.855 to 0.873. Copies of which one reads bytes itself and the other uses a `Scanner` went from a median
  of 0.52 to 0.76. Both changes were made looking at ConPlag, so this is not a result on unseen data.

By a fixed similarity of 0.55, and by `standOut` from 3.5. There is one copy at a time among the independent
solutions, other than for ConPlag, where all there are for a problem are compared. Before `InputOutput` in brackets.
ConPlag's are of when more ways of reading bytes were followed, which changed nothing else:

| Data | 0.55 catches / flags others | `unusual` catches / flags others |
|---|---|---|
| IR-Plag | 97% / 57% (93% / 61%) | 34% / 2.7% (33% / 3.0%) |
| Criminal Minds, repaired | 85% / 2.2% (88% / 2.2%) | 88% / 2.2% (97% / 2.2%) |
| ConPlag | 95% / 61% (76% / 46%) | 37% / 0.9% (29% / 2.7%) |

So what is `unusual` is rarely wrong, but much is missed. Of the 7 exercises of IR-Plag there are 4 of which no copies
are found at all, as independent solutions to them are as alike as the copies. Scores rank pairs to be looked at, and
are no proof of copying. Criminal Minds has 10 independent solutions, so `standOut` depends on how they spread: they
now differ a little more from each other, which halves how far 3 of its copies stand out.

- These are not results on unseen data. ConPlag is what led to arrays being forgotten, to how paths are chosen and to
  `InputOutput`, and scores for all three had been seen before `standOut` was designed, the limit of which was not
  fitted to them.
- Criminal Minds is small, and one of 45 pairs is 2.2%.
- How much further a pair has to stand out among few others was measured by taking 3 to 14 others at random from
  IR-Plag and ConPlag, which agree on it. Before it, with 5 others 4.9% and 7.9% of independent pairs were `unusual`,
  against 2.9% and 3.0% with 14. With it they are as few with 5 as with 14, and 24% and 35% of copies are found, against
  28% and 40% with 14. Criminal Minds, where it removes one of two independent pairs, was not used to choose it.
- Of ConPlag, most programs have more than 200 paths, and 61% of all paths are cut short by a limit.

### Copies made by a tool

[SPPlagiarise](https://github.com/hjc851/SPPlagiarise) generated copies of 272 of the programs above: all of IR-Plag, the
10 originals of Criminal Minds and 150 of ConPlag. Each was made in three ways, twice: renaming only, changing
structure (declarations, loops, switches, extracting methods, expressions) at random, and every change everywhere. Every
copy compiled, and each printed the same as its original and ended the same way for four inputs. Of 1,632 copies, 40
of the last kind could not be made. Each is compared with its original, against the original and other independent
solutions to the same task:

| Data | Renamed | Changed | Everything | Tokens of everything |
|---|---|---|---|---|
| IR-Plag | 0.916 | 0.900 | 0.898 | 0.014 |
| Criminal Minds | 1.000 | 1.000 | 1.000 | 0.738 |
| ConPlag | 0.999 | 0.998 | 0.998 | 0.574 |

These are AUCs. Every copy scores at least 0.84, and the median is 1.0 but for Criminal Minds with everything changed
(0.92). On IR-Plag it is not 1, as 141 of 840 pairs of independent solutions score 1 as well: the exercises are small,
and since `InputOutput` those that only differ in how they read are the same (102 before). Tokens find renamed copies
as well, but by everything changed are worse than guessing.

### BigCloneBench

BigCloneBench, as [CodeXGLUE](https://github.com/microsoft/CodeXGLUE) gives it: 9,126 methods without their classes
or imports, and 415,416 pairs to test with, of which 56,820 are clones. Each method was put in a class of its own, with
the packages of the JDK it most often uses imported, and traced from that method. It had not been looked at before it
was scored, other than to find what could not be traced.

| Methods | Traced | Pairs | AUC | Tokens |
|---|---|---|---|---|
| Those that resolve on their own | 1,511 | 11,935 | 0.830 | 0.804 |
| All, as `fragments` | 8,855 | 392,055 | 0.635 | 0.610 |

Most clones are methods that only do the same thing: 62% have less than 30% of their tokens in common, so neither does
well. Of clones with between 10% and 30% in common, the most numerous, JCInterpret ranks 0.554 above others and tokens
0.446; from 30% tokens do better. The difference to tokens is 0.010 to 0.042, by resampling methods.
The labels of BigCloneBench are known to be noisy for clones that only do the same thing.

## Tests

    ./gradlew build

Most are programs that are run by the interpreter, as source and as bytecode, and by the JVM. Symbolic
ones check that each input satisfies exactly one path, which ends as the JVM does. `RandomProgramTest`
generates programs. `OpcodeCoverageTest` and `SourceCoverageTest` have every opcode, operator and kind of
syntax, and fail if one is missing. Known failures are tagged, and fail once they pass.
