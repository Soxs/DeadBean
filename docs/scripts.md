# Scripts

A script is a piece of Java that works on the open program. Use one when a task repeats itself, or when nothing built in
does quite what you need. Scripts run in the workbench, with `deadbean script`, and through the `run_script` tool.

Most scripts are just statements. `ctx` is what you work with:

```java
for (ClassEntry entry : ctx.workspace().classes(false)) {
    if (entry.info().methods().size() > 20) {
        ctx.print(Names.dotted(entry.name()) + " has " + entry.info().methods().size() + " methods");
    }
}
```

| | |
|---|---|
| `ctx.workspace()` | The open program |
| `ctx.arguments()` | What was passed to the script |
| `ctx.print(...)` | Adds a line to the output |
| `ctx.app()` | Everything else: decompilers, compiler, passes, mappings, plugins |
| `ctx.work()` | Progress and cancellation. Call `ctx.work().check()` in long loops |

A script that needs methods or classes of its own is written as a class:

```java
public class Largest {
    public static void run(ScriptContext ctx) {
        ctx.workspace().classes(false).stream().sorted(Comparator.comparingInt(Largest::size).reversed()).limit(5)
                .forEach(entry -> ctx.print(Names.dotted(entry.name()) + " has " + size(entry) + " bytes"));
    }

    private static int size(ClassEntry entry) {
        return entry.bytes().length;
    }
}
```

The usual packages of Java, DeadBean and [ASM](https://asm.ow2.io) are imported already, in both forms.

Scripts are not sandboxed. They can do everything you can do on this computer, so read a script before you run it.

## Reading code

```java
// Decompile a class
String name = ctx.workspace().classes(false).get(0).name();
String source = ctx.app().decompilers().decompile(ctx.workspace(), name, "auto", ctx.work()).text();
ctx.print(source.lines().count() + " lines");
```

```java
// Every place that uses reflection
var hits = SearchService.references(ctx.workspace(), text -> text.startsWith("java.lang.reflect."), SearchService.Scope.ALL, 100, ctx.work());
hits.hits().forEach(ctx::print);
```

```java
// The same with the query language
BeanQuery.parse("methods where calls ~ 'java\\.lang\\.reflect\\.'").run(ctx.workspace(), SearchService.Scope.ALL, 100, ctx.work())
        .hits().forEach(ctx::print);
```

## Changing code

Everything a script changes in one `edit` becomes one step in the history. `ClassNode` is ASM's tree of a class;
`ClassNodes.write` turns it back into bytes and works out the frames.

```java
// Make every field public
ctx.workspace().edit("Open up fields", edit -> {
    for (ClassEntry entry : ctx.workspace().classes(false)) {
        ClassNode node = entry.node();
        for (FieldNode field : node.fields) {
            field.access = field.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED) | Opcodes.ACC_PUBLIC;
        }
        edit.putClass(ClassNodes.write(node, ctx.workspace().hierarchy()));
    }
});
```

```java
// Give a prefix to every class of a package
Mappings names = new Mappings();
for (ClassEntry entry : ctx.workspace().classes(false)) {
    if (entry.name().indexOf('$') < 0) {
        names.renameClass(entry.name(), "readable/" + Names.simple(entry.name()));
    }
}
var result = MappingApplier.apply(ctx.workspace(), names, "Move classes", MappingApplier.Options.DEFAULT, ctx.work());
ctx.print(result.classesChanged() + " classes changed");
```

## Running methods

```java
// Ask the program itself, safely in the emulator
Emulator emulator = new Emulator(ctx.workspace(), Emulator.Limits.DEFAULT);
Emulator.Outcome outcome = emulator.call("com/example/Strings", "decrypt", "(Ljava/lang/String;)Ljava/lang/String;", null, List.of("abc"));
ctx.print(outcome.returned() ? Values.describe(outcome.value(), 200) : outcome.problem());
```

When a script has become useful to others, turn it into a [plugin](plugins.md).
