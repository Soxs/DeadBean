<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/lockup-dark.png">
  <img src="assets/lockup-light.png" alt="DeadBean" width="460">
</picture>

**Takes compiled Java apart, makes sense of it, and puts it back together.**

[![Build](https://github.com/Soxs/DeadBean/actions/workflows/build.yml/badge.svg)](https://github.com/Soxs/DeadBean/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/Soxs/DeadBean?color=93c8b4)](https://github.com/Soxs/DeadBean/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-93c8b4)](LICENSE)

[Download](https://github.com/Soxs/DeadBean/releases/latest) ·
[The workbench](docs/workbench.md) ·
[The command line](docs/command-line.md) ·
[AI agents](docs/agents.md) ·
[Plugins](docs/plugins.md)

</div>

![A decompiled class in the workbench](assets/screenshots/java.png)

DeadBean is a toolkit for reverse engineering Java programs. It decompiles, edits, searches, deobfuscates, runs and compares
them, in one application with three ways in: a desktop workbench, a command line, and an MCP server for AI agents. All three
use the same engine, and you and an agent can work on the same open program at the same time.

## What it does

**Read.** Vineflower, CFR and Procyon are built in, and the next one steps in when one fails. The same class is also there as
[assembly](docs/assembly.md) that reads like Java, as a graph of its control flow, and as raw bytes.

**Edit.** Change a class as Java or as assembly and save. Only the members you touched are compiled, so editing works even
where a class does not decompile cleanly. Stack sizes and frames are worked out for you.

**Find.** Search texts, names, numbers and references, follow usages and call graphs, or ask for code by what it does with a
[query language](docs/query-language.md): `methods where calls ~ "Runtime\.exec" and strings has "cmd"`.

**Clean up.** Fourteen [deobfuscation passes](docs/deobfuscation.md) decrypt strings, straighten flattened control flow,
resolve hidden calls and remove junk, with a preview. Files that were damaged to break tools are repaired while they open.

**Name.** Rename anything and it changes everywhere. Let DeadBean suggest names from what the program still reveals, load and
save mappings (Tiny, Enigma, ProGuard, SRG, TSRG), and carry your names over to the program's next version.

**Run.** Call any method in an emulator that cannot reach files, the network or other programs. Attach to a running JVM to see
the classes it really loaded, and replace methods while it runs.

**Extend.** Automate with [scripts](docs/scripts.md) in plain Java, or add [plugins](docs/plugins.md). Support for Android apps
is one of them.

Class files up to Java 28 are supported. Every change can be undone, and the original file is never touched.

<table>
  <tr>
    <td width="50%"><img src="assets/screenshots/deobfuscate.png" alt="Preview of a deobfuscated class"><br>Encrypted strings and a flattened method, before and after</td>
    <td width="50%"><img src="assets/screenshots/agents.png" alt="Tool calls of an agent in the workbench"><br>An AI agent at work, with everything it did</td>
  </tr>
  <tr>
    <td><img src="assets/screenshots/assembly.png" alt="Bytecode in the assembly editor"><br>The assembly editor knows what is on the stack</td>
    <td><img src="assets/screenshots/graph.png" alt="Control flow graph of a method"><br>The paths through a method</td>
  </tr>
</table>

## Install

Get it from the [latest release](https://github.com/Soxs/DeadBean/releases/latest):

| System | File |
|---|---|
| Windows | `DeadBean-<version>.msi` |
| macOS | `DeadBean-<version>-arm64.dmg` for Apple silicon, `DeadBean-<version>-x64.dmg` for Intel |
| Debian, Ubuntu | `deadbean_<version>_amd64.deb` |
| Any system with Java 21 or newer | `deadbean-<version>.zip` with start scripts, or just `deadbean-<version>.jar` |

The installers bring their own Java. They are not signed, so Windows and macOS warn you before the first start. You can check that a
file was built from this repository with `gh attestation verify <file> --repo Soxs/DeadBean`.

The jar alone is the whole application. A double click opens the workbench, and `java -jar deadbean-<version>.jar` does everything the
`deadbean` command does. [Where to find that command](docs/command-line.md#where-the-command-is) depends on what you installed.

## Start

**In the workbench**, drop a jar on the window. Press *Shift* twice to find anything, *Ctrl* and click to follow a name,
*F2* to rename, *Ctrl+S* to put a change into the program. The [guide](docs/workbench.md) has the rest.

**In a terminal**:

```
deadbean info app.jar                              # what is this, and what can it do?
deadbean decompile app.jar -o src                  # source of everything
deadbean search app.jar "https?://" --regex        # texts, names, references
deadbean usages app.jar License.check              # who uses it?

deadbean decompile app.jar License -o License.java # take a class out, edit it,
deadbean patch app.jar License.java -o patched.jar # and put it back

deadbean deobfuscate app.jar --names -o clean.jar  # make it readable
deadbean run app.jar Strings.decrypt "x7f"         # call a method, safely
```

`deadbean --help` and the [guide](docs/command-line.md) list all commands.

**With an AI agent**: DeadBean is an MCP server out of the box.

```
deadbean connect              # shows which applications are on this computer
deadbean connect claude-code  # connects one of them
```

This knows Claude Code, Claude Desktop, Codex, Cursor, GitHub Copilot, Gemini CLI, Windsurf and Zed. Any other MCP client works
as well, over stdio or HTTP. Then ask: *Open app.jar and tell me what it sends over the network.*

Agents get about 40 tools that cover everything above: reading, searching, editing, renaming, deobfuscating, emulating,
attaching, even writing plugins. While the workbench is open they work in it, and you see every step. You decide whether they
may only look, also edit, or do everything. [More about agents](docs/agents.md)

## Plugins

```
deadbean plugin search                 # what is in the catalog
deadbean plugin install android        # by name, from a GitHub repository, or from a file
deadbean plugin new my-plugin          # start your own
```

Plugins can add decompilers, deobfuscation passes, file formats, tools for AI agents, commands, menu entries and tool windows.
They are loaded, replaced and removed while DeadBean is running, and to write one you need nothing but DeadBean:

```java
public final class TodoPlugin implements Plugin {
    @Override
    public void start(PluginContext context) {
        context.add(Tool.named("find_todos", "Lists leftover TODO notes in string constants")
                .readOnly()
                .run(call -> SearchService.strings(call.workspace(), text -> text.contains("TODO"),
                        SearchService.Scope.ALL, 100, call.work()).hits().toString()));
    }
}
```

| In the catalog | |
|---|---|
| [`android`](plugins/android) | Opens APK and DEX files, with a readable manifest |
| [`secrets`](plugins/secrets) | Finds passwords, API keys and tokens left in a program |

[How to write and share a plugin](docs/plugins.md)

## Building it yourself

You need a JDK; Gradle downloads version 21 if yours is a different one.

```
./gradlew build                    # everything, with all tests
./gradlew :deadbean-app:shadowJar  # deadbean-app/build/libs/deadbean-1.0.0.jar
./gradlew :deadbean-app:appImage   # a program with its own Java, for the system you are on
```

| Module | Contains |
|---|---|
| `deadbean-core` | The engine and the plugin interface |
| `deadbean-mcp` | The MCP server and its tools |
| `deadbean-cli` | The command line |
| `deadbean-ui` | The workbench |
| `deadbean-boot` | A launcher that finds a suitable Java, and the agent that runs inside other JVMs |
| `deadbean-app` | Everything in one jar, start scripts and installers |

Contributions are welcome; [CONTRIBUTING.md](CONTRIBUTING.md) says how things are done here.

## Thanks

The idea comes from two projects that are well worth a look: [Recaf](https://github.com/Col-E/Recaf), the bytecode editor that
showed how pleasant this kind of work can be, and [YABR](https://github.com/Tonic-Box/YABR), a framework that takes Java from
bytecode to source and back. DeadBean is written from scratch and shares no code with them.

It stands on the shoulders of [ASM](https://asm.ow2.io), [Vineflower](https://github.com/Vineflower/vineflower),
[CFR](https://github.com/leibnitz27/cfr), [Procyon](https://github.com/mstrobel/procyon),
[ECJ](https://github.com/eclipse-jdt/eclipse.jdt.core), [FlatLaf](https://github.com/JFormDesigner/FlatLaf),
[RSyntaxTextArea](https://github.com/bobbylight/RSyntaxTextArea), [picocli](https://github.com/remkop/picocli) and
[Gson](https://github.com/google/gson). Their licences are listed in [THIRD_PARTY.md](THIRD_PARTY.md).

## License

DeadBean is available under the [MIT License](LICENSE). Please respect the licences of the programs you look into.
