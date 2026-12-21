# Contributing

Thank you for wanting to help. Bug reports, plugins, fixes and better explanations are all welcome.

## Reporting a problem

[Open an issue](https://github.com/Soxs/DeadBean/issues/new/choose) and say what you did, what you expected, and what happened.
The most useful thing is a small file that shows the problem. If you may not share the program, the output of
`deadbean disassemble app.jar The.method` for the method in question often says enough. The *Log* tab in the
lower panel of the workbench shows what went wrong, and so does `.deadbean/logs/deadbean.log` in your home folder.

Something that puts users at risk belongs in a [private report](SECURITY.md) instead.

## Sharing a plugin

Many ideas work best as a [plugin](docs/plugins.md), and you can share one without asking anybody. To add it to the catalog, send
a pull request that adds an entry to [`registry/plugins.json`](registry/plugins.json):

```json
{
  "id": "my-plugin",
  "name": "My plugin",
  "description": "What it does, in one sentence",
  "author": "You",
  "version": "1.0.0",
  "api": 1,
  "url": "https://github.com/you/my-plugin/releases/download/v1.0.0/my-plugin-1.0.0.jar",
  "sha256": "checksum of that jar",
  "homepage": "https://github.com/you/my-plugin",
  "tags": ["what", "it", "is", "about"]
}
```

The source has to be public. Reviewers read it, build it, and compare; after that, the checksum makes sure that users get exactly
the file that was reviewed. The entries for `android` and `secrets` are written by the release build.

## Changing DeadBean

```
./gradlew build
```

compiles everything and runs all tests, in about a minute. Gradle downloads JDK 21 if you have a different one. The tests of the
workbench open real windows outside the screen, and are skipped where there is no display.

Some things to know before you start:

- **Everything lives in the core.** The workbench, the command line and the MCP tools only present what `deadbean-core` can do.
  A new ability goes there first, so that people and agents both get it.
- **Input is hostile.** Programs are opened that were made to break tools like this one. Nothing in a file may crash DeadBean, make
  it hang, or make it write somewhere it should not.
- **Changes can be undone.** Everything that changes a program goes through `Workspace.edit`.
- **The guides are tested.** Examples in `docs` are compiled and run, and every command and tool has to be mentioned there.
- **Plugins keep working.** Everything public in `dev.deadbean.plugin`, and what it leads to, is an interface others rely on. Add to
  it, but do not change what is there.
- **No copied code.** DeadBean is written from scratch. Learn from other projects, but do not paste from them.

Write tests for what you add, keep to the style of the code around it, and describe in the pull request what changes for the user.

## Releasing

1. Raise the version in `gradle.properties`, and describe the changes in `CHANGELOG.md`.
2. Push a tag such as `v1.1.0`. The release workflow runs the tests, builds the installers for all systems, publishes the release, and
   updates the plugin catalog.
