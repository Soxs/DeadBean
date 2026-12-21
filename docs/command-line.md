# The command line

`deadbean` without anything opens the workbench, and so does `deadbean app.jar`. Everything else is a command.
`deadbean <command> --help` explains one in detail.

Wherever a command takes a class, `Main` is enough when only one class is called that. Members are written `Main.run`, or
`"Main.run(int)"` when there are several. The file can be a jar, a class file, a folder or a `.bean` project. No command
changes the file you give it, and none replaces an existing file without `--force`.

## The command

DeadBean is a single jar, so `deadbean` stands for `java -jar deadbean.jar` in all examples. You can really write it like that if you
define the short form once, with the path to where you keep the jar:

| Terminal | Add this line | To this file |
|---|---|---|
| PowerShell | `function deadbean { java -jar C:\Tools\deadbean.jar @args }` | The one that `$PROFILE` names |
| bash | `alias deadbean='java -jar ~/deadbean.jar'` | `~/.bashrc` |
| zsh, as on macOS | `alias deadbean='java -jar ~/deadbean.jar'` | `~/.zshrc` |

## Looking

| Command | Does |
|---|---|
| `info app.jar` | What the program is, where it starts and what it can do |
| `list app.jar` | Classes. `--packages` and `--files` list those instead |
| `outline app.jar Main` | Fields, methods and hierarchy of a class |
| `decompile app.jar` | Java source of all classes, into a folder. With a class or method: to the terminal |
| `disassemble app.jar Main.run` | Bytecode in the [assembly language](assembly.md) |
| `search app.jar "https?://" --regex` | Text constants, names, used methods and files |
| `query app.jar "methods where size > 500"` | Code with certain properties, in the [query language](query-language.md) |
| `usages app.jar Main.run` | Everything that uses a class, method or field |
| `calls app.jar Main.run` | Who calls a method. `--callees` for the other way, `--to` for the way to another method |
| `compare old.jar new.jar` | What changed between two versions. With a class: the changed lines |

`search`, `query` and `compare --exit-code` set the exit code, so they can be used in scripts and builds.

## Changing

Each of these writes a new file; `-o` says where.

| Command | Does |
|---|---|
| `patch app.jar Main.java Other.jasm` | Puts changed source or assembly back into the program |
| `assemble Tiny.jasm` | Turns assembly into class files |
| `deobfuscate app.jar` | Makes [obfuscated code](deobfuscation.md) readable. `--names` replaces meaningless names as well |
| `rename app.jar --mappings names.txt` | Applies a mapping file, or suggests names with `--suggest` |
| `match old.jar new.jar` | Gives a new version the names of an old one |
| `export work.bean` | Saves a project as a program, or a program as a project |

To change a class, take it out, edit it and put it back:

```
deadbean decompile app.jar Main -o Main.java
deadbean patch app.jar Main.java -o patched.jar
```

Only what you changed is compiled. The rest of the class keeps its original bytecode.

## Running

| Command | Does |
|---|---|
| `run app.jar Secrets.decrypt "abc"` | Calls a method in an emulator that cannot reach files, the network or other programs |
| `script clean.java --file app.jar -o out.jar` | Runs a [script](scripts.md) on a program |
| `jvm list`, `jvm dump <pid>` | Lists running Java programs, and saves the classes one of them has loaded |

## Agents and plugins

| Command | Does |
|---|---|
| `connect` | Connects an [AI application](agents.md) |
| `mcp` | The server such applications start |
| `plugin search`, `install`, `list`, `update`, `remove`, `enable`, `disable` | Manages [plugins](plugins.md) |
| `plugin new`, `plugin build` | Creates and builds one |
| `docs` | Shows these guides |
| `open` | Opens files in the workbench |

Plugins can add commands. They take the program with `--file` and are listed by `deadbean --help`.

## Settings

| Variable | Meaning |
|---|---|
| `DEADBEAN_HOME` | Folder for settings, plugins and logs, instead of `.deadbean` in your home folder |
| `DEADBEAN_JAVA_HOME` | The Java to use. By default DeadBean looks for one that is new enough |
| `NO_COLOR` | Turns colours off |
