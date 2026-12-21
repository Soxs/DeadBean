# The query language

Queries find code by what it is and does, where a text search would not be precise enough.

```beanql
methods where calls ~ "Runtime\.exec" and strings has "cmd"
classes where extends = "java.lang.ClassLoader" and not is abstract
fields where type = "java.lang.String" and is static and not is final
methods where size > 300 and complexity > 20 limit 10
```

A query names what you want, `classes`, `methods` or `fields`, followed by `where` and conditions. Conditions are joined
with `and`, `or` and `not`, and grouped with parentheses. `limit` ends the search early.

## Comparing

| Operator | Meaning |
|---|---|
| `=` `!=` | The same, or not |
| `~` | Contains a match for this regular expression |
| `has` | Contains this text, ignoring upper and lower case |
| `like` | Matches this pattern: `*` stands for anything within one part of a name, `**` for any number of parts, `?` for one character |
| `<` `<=` `>` `>=` | For numbers |

Text goes in double or single quotes. Quotes around a single word can be left out.

## What something is

| Property | For | Meaning |
|---|---|---|
| `name` | all | Full name of a class, short name of a member |
| `class` | all | Full name of the class |
| `package` | all | Package of the class |
| `super` | all | Direct superclass |
| `interfaces` | all | Interfaces the class names itself |
| `extends` | all | Any class or interface above it, however far |
| `source` | all | Source file name |
| `signature` | all | Generic signature |
| `desc` | methods, fields | JVM descriptor |
| `type` | fields | Type of the field |
| `returns` | methods | Return type |
| `params` | methods | Type of any parameter |
| `opcodes` | methods | Any instruction, such as `monitorenter` |
| `size` | all | Number of instructions, or bytes for a class |
| `complexity` | all | Number of independent paths through the code |
| `arity` | methods | Number of parameters |
| `methods`, `fields` | classes | How many there are |
| `version` | all | Class file version: Java 8 is 52, 17 is 61, 21 is 65 |

`is` tests for a modifier or kind: `public`, `private`, `protected`, `static`, `final`, `abstract`, `synthetic`, `native`,
`synchronized`, `bridge`, `varargs`, `volatile`, `transient`, `interface`, `enum`, `annotation`, `record` or `nested`.

## What something does

Each of these is true when at least one use matches. Members are written `package.Class.name`, and with their descriptor
if you want to be exact: `java.lang.String.valueOf(I)Ljava/lang/String;`.

| Property | Matches |
|---|---|
| `calls` | Methods it calls, directly or through a method reference |
| `reads`, `writes` | Fields |
| `news` | Classes it creates objects of |
| `casts`, `instanceof` | Classes it converts to or tests for |
| `catches`, `throws` | Exceptions |
| `annotations` | Annotations it carries |
| `strings` | Text constants |
| `numbers` | Number constants, compared with `=`, `<` and so on |
| `uses` | Any of the above except text and numbers |

A class does whatever its members do.

## Looking inside

`method(...)`, `field(...)` and `class(...)` apply conditions to one and the same member, or to the class around it:

```beanql
classes where method(is native and is static)
classes where method(name = "decrypt" and params = "java.lang.String") and not is interface
methods where class(package like "com.example.**") and calls ~ "^java\.net\."
```

## Instruction patterns

`sequence` looks for instructions in a row, written as in the [assembly language](assembly.md). `*` stands for anything,
and `".."` skips up to 40 instructions.

```beanql
methods where sequence("ldc *", "invokestatic *.decrypt*")
methods where sequence("new java.io.File", "..", "invokevirtual java.io.File.delete*")
```
