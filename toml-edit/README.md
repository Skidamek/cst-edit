# toml-edit

Zero-dependency Java 17 lossless TOML 1.1.0 concrete syntax tree (CST) editor built on `cst-edit`.

## Example

```toml
# AutoModpack server configuration
modpack-host = true
legacy-flag = false # migrated below

[network]
bind-port = 25565 # custom port

[secrets]
lifetime-hours = 336

[modpack]
name = "My Pack"

[modpack.groups.General.main]
selection = "REQUIRED"
# extra paths from the server root
from-server = [
  # core mods
  'mods/*.jar',
  'kubejs/**',
]
```

```java
ParseResult<TomlDocument> result = TomlEdit.parse(bytes);
if (!result.isOk()) {
    throw new IllegalArgumentException(result.error().toString());
}
TomlDocument doc = result.document();

// Update a scalar in place; trailing comment and layout survive.
doc.set(DocPath.of("network", "bind-port"), Value.integer(25566));

// Materialize a new option once with its comment; no-op if already present.
doc.ensure(DocPath.of("secrets", "validate"), Value.bool(true), "require login-issued download secret");

// Reconcile arrays with full LCS diff (keeps existing elements' layout and comments).
Value.Obj model = doc.tree();
Value.Obj mainGroup = model.getObject("modpack").orElseThrow()
        .getObject("groups").orElseThrow()
        .getObject("General").orElseThrow()
        .getObject("main").orElseThrow();
mainGroup.put("from-server", Value.arr(
        Value.str("mods/*.jar"),
        Value.str("kubejs/**"),
        Value.str("emotes/*")));
doc.reconcile(model, ReconcilePolicy.SYNC);

// Rename an option across releases, carrying its value and trailing comment.
doc.rename(DocPath.of("legacy-flag"), DocPath.of("modern-flag"));

byte[] updated = doc.text();
```
