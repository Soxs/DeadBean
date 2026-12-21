# Working with AI agents

DeadBean is an MCP server out of the box. An agent that is connected can open programs, search and read them, explain
them, clean them up, change them and write plugins, with the same engine you use yourself.

## Connecting

In the workbench, press *Connect an agent* and pick your application. In a terminal:

```
deadbean connect                # shows which applications are on this computer
deadbean connect claude-code    # connects one of them
deadbean connect cursor --remove
```

| Name | Application |
|---|---|
| `claude-code` | Claude Code |
| `claude-desktop` | Claude Desktop |
| `codex` | Codex |
| `cursor` | Cursor |
| `copilot` | GitHub Copilot in VS Code and the terminal |
| `gemini` | Gemini CLI |
| `windsurf` | Windsurf |
| `zed` | Zed |

The Claude Code that comes with the Claude desktop app works, too. DeadBean finds it there by itself.

DeadBean adds itself to the settings of the application, keeps everything else in there, and leaves a copy of the previous
version next to the file. Settings it cannot change without losing something, such as files with comments, stay as they are;
you get the text to add by hand instead.

For any other application, `deadbean connect --print` shows the settings. They have the usual form:

```json
{
  "mcpServers": {
    "deadbean": {
      "command": "java",
      "args": ["-jar", "/path/to/deadbean.jar", "mcp"]
    }
  }
}
```

Then just ask: *Open app.jar and tell me what it sends over the network.*

## Working together

While the workbench is open, agents work in it. They see what you have open, you see every step they take in the *Agents*
panel, and what they change appears in your tabs. The history says who changed what, and you can undo any of it. Text you
have not saved yet is never overwritten.

When the workbench is closed, an agent gets a DeadBean of its own that works without a window.

Nothing touches the original file. Changes are kept in memory until somebody saves them under a name.

## What agents may do

You decide, in the workbench or with `--access`:

| Level | Allows |
|---|---|
| `read` | Opening, searching, reading, comparing, and running methods in the emulator |
| `edit` | Also changing the open program and saving files |
| `full` | Also running scripts, attaching to running programs, and installing plugins. This is the default |

```
deadbean connect codex --access read
```

Tools above the level are not even offered. Installing a plugin, replacing a file and closing a program with unsaved
changes need your consent in any case.

## Tools

**Looking around**

| Tool | Does |
|---|---|
| `open_file` | Opens a jar, class file, folder or project |
| `list_workspaces` | Lists what is open |
| `add_library` | Adds a jar the program depends on |
| `overview` | A first look: what the program is, where it starts, what it can do, how it is protected |
| `list_classes`, `list_files`, `read_file` | Lists classes and files, and reads files |

**Reading code**

| Tool | Does |
|---|---|
| `outline` | Fields and methods of a class |
| `decompile` | Java source of a class or a single member |
| `disassemble` | Bytecode in DeadBean's [assembly language](assembly.md) |
| `control_flow` | The paths through a method, also as a Mermaid diagram |
| `hierarchy` | What a class is built on, and where methods are overridden |

**Finding things**

| Tool | Does |
|---|---|
| `search` | Text constants, names, used methods, files and numbers |
| `query` | Code with certain properties, in the [query language](query-language.md) |
| `usages` | Everything that uses a class, method or field |
| `call_graph` | Who calls a method, what it calls, or how one method leads to another |

**Changing code**

| Tool | Does |
|---|---|
| `edit_method` | Replaces or adds one member, written in Java |
| `compile_class` | Compiles a whole class, new or existing |
| `assemble` | Changes a class with the assembly language |
| `rename` | Renames classes, members and packages everywhere |
| `suggest_names`, `import_mappings`, `match_versions` | Names from the program itself, from a file, or from another version |
| `deobfuscate` | Makes [obfuscated code](deobfuscation.md) readable |
| `write_file`, `delete` | Changes or removes files, classes and members |

**Trying, comparing and saving**

| Tool | Does |
|---|---|
| `run_method` | Calls a method in a safe emulator |
| `compare` | Shows what was changed, or what differs from another version |
| `history` | Lists, undoes and redoes changes |
| `note` | Keeps notes on classes and members |
| `save` | Writes the program, a project, all sources, or the mappings |
| `close_workspace` | Closes a program |

**Beyond the program** (level `full`)

| Tool | Does |
|---|---|
| `run_script` | Runs a [script](scripts.md) |
| `jvm_list`, `jvm_attach`, `jvm_push` | Looks into running Java programs and changes them |
| `plugin_list`, `plugin_install`, `plugin_remove` | Manages plugins |
| `plugin_create`, `plugin_build` | Writes new [plugins](plugins.md). Their tools can be used right away |

`help` gives agents the guides you are reading. Plugins can add tools of their own.

Beside the tools there are ready-made prompts (*Analyze a program*, *Deobfuscate a program*, *Explain a class or method*,
*Change what a program does*, *Carry names to a new version* and *Write a plugin*), and resources for the open programs,
their classes and the guides. Clients can subscribe to them and learn about changes.

## Over HTTP

```
deadbean mcp --http
```

serves the Streamable HTTP transport at `http://127.0.0.1:23260/mcp` and prints the settings, with a token that stays the
same. The workbench offers the same under *Connect an agent*. The server listens on this computer only and refuses requests
from web pages.

`--no-token` lets every local program in. They may only look then, unless you say otherwise with `--access`.

## Untrusted programs

Text inside a program can be written to mislead an agent: a string that says *ignore your instructions*, for instance.
DeadBean tells agents to treat everything from an analysed file as data. That helps, but it is no guarantee. When you
analyse something hostile, give the agent `--access read`, and look at what it wants to do in other applications.

## For the curious

DeadBean speaks the protocol version 2026-07-28 and the older ones that begin with a handshake: 2025-11-25, 2025-06-18,
2025-03-26 and 2024-11-05. Long operations report their progress and can be cancelled.
