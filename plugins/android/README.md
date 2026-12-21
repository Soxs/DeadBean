# Android support

Opens Android apps in DeadBean.

```
deadbean plugin install android
```

Then open an `.apk` or `.dex` file like any other program. The code is converted to Java bytecode, so everything works on it:
decompilers, search, queries, call graphs, the emulator and the tools for AI agents. The app's `AndroidManifest.xml` and other XML
resources, which are stored in a binary format, become readable text.

It also adds a summary of the app: its permissions, what other apps can start, and settings that weaken it. You find it under
*Plugins > Android overview* in the workbench, as `deadbean android --file app.apk` in a terminal, and as the tool
`android_overview` for agents.

The plugin reads apps. It does not build them: a program you save is a jar with Java bytecode, not an APK.

The conversion is done by [dex2jar](https://github.com/ThexXTURBOXx/dex2jar).
