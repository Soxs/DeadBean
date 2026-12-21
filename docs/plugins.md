# Plugins

A plugin can add to every part of DeadBean: decompilers, deobfuscation passes, file formats, mapping formats, tools for AI
agents, commands, menu entries and whole tool windows. Plugins are installed, updated and removed while DeadBean is
running.

## Using plugins

In the workbench, open *Plugins > Manage plugins*. In a terminal:

```
deadbean plugin search android          # what is in the catalog
deadbean plugin install android         # by name from the catalog
deadbean plugin install you/repository  # from the latest release of a GitHub repository
deadbean plugin install my-plugin.jar   # from a file
deadbean plugin list
deadbean plugin remove android
```

Plugins run with the same rights as DeadBean itself. Install only what you trust. Downloads from the catalog are checked
against the checksum that was reviewed when the plugin was added.

## Writing one

```
deadbean plugin new my-plugin
cd my-plugin
deadbean plugin build . --install
```

This creates a small working plugin and installs it. Run the last command again after every change; the running plugin is
replaced. You need nothing but DeadBean for this. The project also contains a Gradle build, for use in an IDE.

A plugin is one class:

```java
import dev.deadbean.plugin.*;
import dev.deadbean.search.SearchService;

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

and a file named `deadbean-plugin.json` at the root of the jar:

```json
{
  "id": "todo-finder",
  "name": "TODO finder",
  "version": "1.0.0",
  "main": "TodoPlugin",
  "api": 1,
  "description": "Finds notes the developers left behind",
  "author": "You",
  "homepage": "https://github.com/you/todo-finder",
  "license": "MIT",
  "requires": []
}
```

`requires` lists the ids of plugins that must be started first; their classes can then be used. Jars in the project's `lib`
folder are packed into the plugin.

## What can be added

Everything goes through the `PluginContext` that `start` receives, and is taken back automatically when the plugin stops.

| `context.add(...)` | Adds |
|---|---|
| `Decompiler` | Another way to turn bytecode into source. It appears wherever a decompiler can be chosen |
| `Transformer` | A deobfuscation pass |
| `Importer` | A kind of file DeadBean can open |
| `MappingFormat` | A file format for names |
| `Tool` | Something AI agents can do, offered through the [MCP server](agents.md) |
| `Command` | `deadbean <name>` in a terminal, and an entry in the command palette |
| `MenuAction` | An entry in the Plugins menu, or in the context menu of classes or members |
| `Panel` | A tool window in the workbench |

The context also offers `settings()` for preferences, `dataFolder()` for files, `onWorkspaceOpened(...)`, `log(...)`, and
`app()`, which leads to everything else. Classes and methods are described where they are defined, in
[`deadbean-core`](https://github.com/Soxs/DeadBean/tree/main/deadbean-core/src/main/java/dev/deadbean).

### A tool for agents

```java
Tool.named("largest_methods", "Lists the methods with the most code. Useful to find where the real work happens")
        .number("limit", "How many to list; 10 by default", false)
        .readOnly()
        .run(call -> {
            int limit = call.number("limit", 10);
            return "...";
        })
```

The description is all an agent knows about the tool, so say what it is good for. State how far its effects reach:
`readOnly()` for tools that only look, nothing for tools that edit the open program, and `reachesHost()` for tools that
run code or talk to other programs. Agents get only the tools their access level allows. Throw an
`IllegalArgumentException` when an argument is wrong; its message goes to the agent.

### A deobfuscation pass

```java
public final class RemoveNops implements Transformer {
    public String id() { return "remove-nops"; }
    public String displayName() { return "Remove nops"; }
    public String description() { return "Deletes instructions that do nothing"; }
    public Category category() { return Category.CLEANUP; }

    public int transform(ClassNode node, TransformContext context) {
        int count = 0;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn.getOpcode() == Opcodes.NOP) {
                    method.instructions.remove(insn);
                    context.changed(method);
                    count++;
                }
            }
        }
        return count;
    }
}
```

Return the number of changes, and 0 once there is nothing left to do: passes are repeated until none of them finds
anything.

## Sharing a plugin

1. Put the project on GitHub, create a release and attach the jar. Everyone can now install it with
   `deadbean plugin install you/repository`.
2. To have it listed in the catalog, add an entry to
   [`registry/plugins.json`](https://github.com/Soxs/DeadBean/blob/main/registry/plugins.json) with a pull request.

## Compatibility

`api` is the version of the plugin interface the plugin was made for, currently 1. It grows only when something is added,
so a plugin works with every later DeadBean. A plugin that needs a newer DeadBean is not started, and says so.
