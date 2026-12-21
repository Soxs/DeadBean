# Secret scanner

Finds passwords, API keys and tokens that were left in a program.

```
deadbean plugin install secrets
```

You find it under *Plugins > Find secrets* in the workbench, as `deadbean secrets --file app.jar` in a terminal, and as the tool
`find_secrets` for agents. It looks at text constants in the code and at text files, recognizes the keys and
tokens of common services, passwords in addresses, and settings such as `db.password=...`. Values are shortened in the results; add
`reveal` to the command to see them in full.

## As an example

This is also a complete example of a [plugin](../../docs/plugins.md). One class, [`SecretsPlugin`](src/main/java/dev/deadbean/secrets/SecretsPlugin.java),
adds a tool, a command and a menu entry, and all three use the same [`SecretScanner`](src/main/java/dev/deadbean/secrets/SecretScanner.java).
