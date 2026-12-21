# @NAME@

A plugin for [DeadBean](https://github.com/Soxs/DeadBean).

## Build and try it

DeadBean can build the plugin itself. No other tools are needed:

```
deadbean plugin build . --install
```

Run the command again after every change. To build with Gradle instead, run `gradle build`; the jar ends up in
`build/libs`.

## Share it

1. Create a release on GitHub and attach the jar.
2. Others can install it with `deadbean plugin install <you>/<repository>`.
3. To have it listed in DeadBean's catalog, add it to `registry/plugins.json` with a pull request.
