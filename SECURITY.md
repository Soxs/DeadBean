# Security

## Reporting a problem

Please report vulnerabilities [privately on GitHub](https://github.com/Soxs/DeadBean/security/advisories/new), not in a public issue.
Fixes go into the latest version.

## What DeadBean promises

These are security problems if they turn out to be wrong:

- **Opening, decompiling, searching and editing a program never runs its code.** Nothing it contains can write outside the folders you
  choose, whatever its files are called.
- **The emulator keeps programs inside.** Code that runs in it cannot reach files, the network, other processes, or DeadBean itself, and
  it stops at its limits for time and memory. The `decrypt-strings` and `resolve-calls` passes use it, too.
- **Other users and web pages cannot use the MCP server.** The server listens on this computer only, requires a token over HTTP, and
  refuses requests that come from web pages.
- **Agents stay within the access level you gave them.**
- **Plugins from the catalog are the files that were reviewed.** Downloads are compared with a checksum.

## What it does not promise

- **Scripts and plugins can do everything you can do.** Only run what you trust.
- **Attaching to a JVM runs a small agent inside it,** and *Send changes to the running program* changes what that program does.
- **A program you save and start is as dangerous as it was before.** Deobfuscating malware does not make it harmless.
- **An agent can be misled by text inside a program.** Give it `--access read` when you analyse something hostile.
