# The workbench

Drop a jar, a class file or a folder on the window. On the left you see what is in it, in the middle what you opened, on the
right the members of the current class. Pressing *Shift* twice finds any class, method, field, file or command.

## Reading

A class opens as Java. The buttons above the text show the same class in other forms:

| View | Key | Shows |
|---|---|---|
| Java | Ctrl+1 | Decompiled source. *Automatic* takes the first decompiler that succeeds; you can also choose one |
| Assembly | Ctrl+2 | Bytecode in the [assembly language](assembly.md). The line below shows what is on the stack |
| Graph | Ctrl+3 | The paths through a method |
| Structure | Ctrl+4 | The parts of the class file next to its bytes |

Names lead somewhere: hold *Ctrl* and click, or press *F12*. On a declaration this lists its usages. The right mouse button
offers everything else you can do with a name.

| Key | Does |
|---|---|
| Ctrl+N | Go to a class |
| Alt+Left, Alt+Right | Back and forward |
| Alt+F7 | Find usages |
| Ctrl+Alt+H | Call graph of the method |
| Ctrl+H | Class hierarchy |
| Ctrl+F | Find in this text |
| Ctrl+Shift+F | Search the program, for text or with the [query language](query-language.md) |
| Ctrl+I | Overview of the program |

## Changing

Just edit the text, as Java or as assembly. Mistakes are marked while you type. *Ctrl+S* puts the change into the program:
only the members you touched are compiled, so the rest of the class does not have to decompile cleanly.

| Key | Does |
|---|---|
| F2 | Rename a class, member or package, everywhere it is used |
| Ctrl+Alt+Z, Ctrl+Alt+Y | Undo and redo changes to the program |
| Ctrl+Shift+D | [Deobfuscate](deobfuscation.md), with a preview if you like |
| Ctrl+R | Run the method in an emulator |
| Ctrl+Shift+S | Save the program under a new name |

*History*, in the lower panel (Ctrl+J), lists every change and who made it, and goes back to any point. *Show all changes*
compares the program with how it was when you opened it.

A project (*File > Save project*) keeps the changes, names and notes, to continue another day or on another computer.

## Together with an agent

*Connect an agent* lets an [AI application](agents.md) work in this window with you. The *Agents* panel shows what it does.

## Running programs

*File > Attach to a running program* opens the classes a Java program on this computer has loaded, including those it
decrypted or created while running. *File > Send changes to the running program* replaces method bodies while it runs.

## More

*Tools > New script* runs [Java against the open program](scripts.md). *Plugins* adds [new abilities](plugins.md); the catalog
has support for Android apps, for example.
