# The assembly language

DeadBean shows bytecode in a form that reads like Java, and turns the same text back into a class. What you see is
what you can write: copy any part of a listing, change it, and assemble it again.

```asm
.version 52
public class com.example.Greeter {
    private final java.lang.String name

    public <init>(java.lang.String name) {
        aload this
        invokespecial java.lang.Object.<init>() : void
        aload this
        aload name
        putfield com.example.Greeter.name : java.lang.String
        return
    }

    public java.lang.String greet(int times) {
        push 0
        istore i
      next:
        iload i
        iload times
        if_icmpge done
        getstatic java.lang.System.out : java.io.PrintStream
        ldc "Hello"
        invokevirtual java.io.PrintStream.println(java.lang.String) : void
        iinc i 1
        goto next
      done:
        aload this
        getfield com.example.Greeter.name : java.lang.String
        areturn
    }
}
```

## The rules in short

- One instruction per line. `//` starts a comment.
- Names of classes use dots or slashes, whichever you like: `java.lang.String` and `java/lang/String` are the same.
- Fields are written `owner.name : type`, methods `owner.name(types) : type`. JVM descriptors work too:
  `owner.name(ILjava/lang/String;)V`.
- Labels end with a colon and can have any name.
- Local variables go by name. A name that has not been used before gets a free slot. `this` is slot 0 of an instance
  method, parameters go by their declared names, and `v3` always means slot 3.
- You never count anything. Stack size, number of locals and stack map frames are worked out for you.
- Names Java would not allow go in backticks: `` `a b` ``.

You can also assemble only the fields and methods you want to replace or add. Everything else in the class then stays as
it is. The text of a whole class, on the other hand, stands for all of it: a member you leave out is removed.

```asm
public static boolean isLicensed() {
    push true
    ireturn
}
```

## Classes

The file may start with `.version` (the class file version: Java 8 is 52, 11 is 55, 17 is 61, 21 is 65), `.source` (the
source file name) and `.debug`.

The declaration works as in Java: `class`, `interface`, `@interface`, `enum`, `record` or `module`, with modifiers,
`extends`, `implements` and `permits`. Everything Java has no word for is a directive inside the class:

| Directive | Meaning |
|---|---|
| `.signature "..."` | Generic signature |
| `.inner private static class a.B$C in a.B as C` | One entry of the InnerClasses attribute |
| `.enclosing a.B.run() : void` | Method or class around a local class |
| `.nest-host a.B`, `.nest-member a.B$C` | Nest membership |
| `.permits a.C` | Subclasses of a sealed class |
| `.component int size` | Record component |
| `.super none` | No superclass at all |
| `.access 0x21` | Raw access flags |

Annotations look like Java. `@~` instead of `@` marks one that is stored in the class but not visible to reflection.

## Modules

The `module-info` class describes a module, in the words of Java:

```asm
open module com.example.app {
    .module-version "1.2"
    .main-class com.example.app.Main
    requires mandated java.base "21"
    requires transitive java.desktop
    exports com.example.app
    exports com.example.app.internal to com.example.tests, com.example.tools
    uses com.example.app.Plugin
    provides com.example.app.Plugin with com.example.app.DefaultPlugin
}
```

A text after `requires` is the version the module was compiled against. `.package a.b` lists a package that is not exported.

## Fields

```asm
private static final int LIMIT = 100
protected java.util.List items {
    .signature "Ljava/util/List<Ljava/lang/String;>;"
}
```

## Methods

`throws` works as in Java, `<init>` is a constructor, and `static { ... }` the class initializer. Abstract and native
methods have no body.

| Directive | Meaning |
|---|---|
| `.catch java.io.IOException A..B -> H` | Exceptions of this type between labels A and B go to H. `any` catches everything |
| `.line 42` | Source line of what follows |
| `.var count : int A..B` | Name and type of a variable, for debuggers. The range is optional |
| `.signature "..."` | Generic signature |
| `.parameter final name` | An entry of the MethodParameters attribute |
| `.annotable visible 2` | Only the last two parameters have a place for annotations. Compilers write this for enums and inner classes |

Handlers are tried in the order in which they are written.

```asm
public static int parse(java.lang.String text) {
    .catch java.lang.NumberFormatException begin..end -> failed
  begin:
    aload text
    invokestatic java.lang.Integer.parseInt(java.lang.String) : int
  end:
    ireturn
  failed:
    pop
    push -1
    ireturn
}
```

## Instructions

All JVM instructions go by their usual names. A few shortcuts make writing easier:

- `push 5`, `push 100000L`, `push 1.5f`, `push "text"`, `push true` and `push null` pick the best instruction for the
  constant.
- `iload_0` and similar short forms are accepted.
- `ldc` takes numbers, `"text"`, `type a.B`, `methodtype (int) : void`, `handle ...` and `dynamic ...`.
- `invokestatic interface a.B.c() : void` calls a method that belongs to an interface. `invokeinterface` needs no extra
  word.

Switches list their cases:

```asm
public static java.lang.String size(int n) {
    iload n
    lookupswitch {
        case 1 -> ONE
        case 1000 -> MANY
        default -> OTHER
    }
  ONE:
    ldc "one"
    areturn
  MANY:
    ldc "many"
    areturn
  OTHER:
    ldc "something else"
    areturn
}
```

`invokedynamic` names its bootstrap method. The usual ones have short names: `LambdaMetafactory.metafactory`,
`LambdaMetafactory.altMetafactory`, `StringConcatFactory.makeConcatWithConstants`, `StringConcatFactory.makeConcat`,
`ObjectMethods.bootstrap`, `SwitchBootstraps.typeSwitch` and `SwitchBootstraps.enumSwitch`.

```asm
public static java.lang.String describe(int n) {
    iload n
    invokedynamic makeConcatWithConstants(int) : java.lang.String {
        bootstrap StringConcatFactory.makeConcatWithConstants
        "n is \u0001"
    }
    areturn
}
```

A method handle consists of its kind and the member: `handle invokestatic a.B.c(int) : void`,
`handle getfield a.B.count : int`, `handle newinvokespecial a.B.<init>() : void`.

## When something is wrong

Before anything changes, the assembler runs the same type checks as the JVM. Each problem comes with its line, what was
expected and what is there, and often a suggestion. Code that is meant to be invalid can be written anyway with the
*force* option.

Methods you did not touch keep their original bytes, so a small edit stays a small edit.
