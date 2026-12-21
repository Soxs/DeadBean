# Changelog

## 1.0.1

- **Connecting Claude Code** works when it came with the Claude desktop app, which does not put the `claude` command on the search path
- **Connecting Claude Desktop** changes the right file on Windows. Newer versions of the app have moved their settings, and DeadBean
  still wrote to the old place

## 1.0.0

The first release.

- **Workbench** with Java, assembly, graph and structure views, search, call graphs, class hierarchies, comparison, history, projects, and
  light and dark themes
- **Decompiling** with Vineflower, CFR and Procyon, and automatic choice between them
- **Editing** as Java or as assembly, where only the members you changed are compiled
- **Searching** for texts, names, numbers and references, and a query language for everything else
- **Deobfuscation** with fourteen passes, name suggestions, mappings in seven formats, and matching of names between versions
- **Emulator** that runs single methods without touching the computer
- **Running JVMs**: open the classes a program has loaded, and replace methods while it runs
- **MCP server** with about 40 tools, prompts and resources, shared workspaces with the workbench, and setup for eight AI applications
- **Command line** for all of it
- **Plugins** that can be installed, updated and written while DeadBean is running, with a catalog and the first two plugins: support for Android
  apps, and a scanner for forgotten credentials
