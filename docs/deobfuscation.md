# Making obfuscated code readable

Work from the outside in: clean up the code first, then the names, then read. Every step can be undone, and nothing
touches the original file until you save.

## 1. Look at it

The overview says how a program is protected: meaningless names, hidden strings, flattened control flow, or tricks that
make tools fail. Files that were damaged on purpose are repaired while they are opened, and the overview lists what was
repaired.

## 2. Clean up the code

Deobfuscation runs a series of passes, again and again until nothing changes any more. Each one leaves code alone that is
fine already, so running all of them on ordinary programs does no harm.

| Pass | What it does |
|---|---|
| `remove-junk` | Drops broken generic signatures, unusable variable names, repeated annotations and unknown attributes |
| `reveal-hidden` | Clears the synthetic flag from ordinary code, which decompilers would otherwise leave out |
| `inline-subroutines` | Replaces the outdated `jsr` and `ret` instructions |
| `inline-constants` | Shows the value of numbers and texts that are set once at start-up instead of the field that holds them |
| `resolve-calls` | Finds out where obfuscated dynamic calls lead and replaces them with ordinary ones |
| `decrypt-strings` | Runs the program's string decryption in the emulator and shows the text instead of the call |
| `fold-constants` | Replaces calculations on known values with their result |
| `tidy-stack` | Removes values that are loaded only to be thrown away, and arithmetic that changes nothing |
| `fold-predicates` | Resolves branches and switches that always go the same way |
| `unflatten` | Connects code blocks directly that were hidden behind a central switch or a chain of checks |
| `remove-fake-catches` | Deletes handlers that only throw the same exception again, or that guard code which cannot fail |
| `remove-dead-code` | Deletes instructions that can never run |
| `simplify-flow` | Removes detours and puts code that was moved around back in reading order |
| `remove-dead-stores` | Deletes constants that are stored in variables nobody reads |

Plugins can add more passes. A result that would no longer pass the JVM's checks is thrown away, and you are told which
class was left alone.

## 3. Ask the program

Some code is easier to run than to read. The emulator runs one method of a program without loading it into the JVM.
It interprets the bytecode step by step and refuses anything that reaches outside: files, network, processes, reflection
on the platform. Malicious code can be run this way too.

Arguments are written as in Java:

| Type | Examples |
|---|---|
| Numbers | `42`, `-1`, `0xFF`, `3.5` |
| `boolean`, `char` | `true`, `'x'` |
| `String` | `"text"`, or just `text` |
| Arrays | `{1, 2, 3}`, `{"a", "b"}` |
| `byte[]` | `hex:cafe`, `base64:yv4=` |
| Any object | `null` |

If a string decryption method is too unusual for the `decrypt-strings` pass, call it yourself with the values you find at
its call sites.

## 4. Names

Suggested names come from what the program still reveals: source file names, enum constants, `toString` texts, loggers and
Kotlin metadata. Everything else gets a unique, pronounceable name that says what kind of thing it is.

Then rename what you understand. Methods that override each other are renamed together, and methods that implement
something from a library keep their name, because the program would break otherwise. Strings and resource files that name
a class follow along.

Names can be saved and loaded as mappings, in the formats Tiny (v1 and v2), Enigma, ProGuard, SRG, TSRG and a simple one
of DeadBean's own.

## 5. The next version

When a new version of the program comes out, its obfuscated names are different again. Version matching recognizes classes,
fields and methods by what they do, and carries your names over.
