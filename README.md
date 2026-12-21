# cst-edit

**cst-edit** changes values in config files without touching anything else. Comments, blank lines, key order, and formatting stay as they were. Java 17, no dependencies.

| Library | Files |
| --- | --- |
| `toml-edit` | TOML |
| `json-edit` | JSON, JSON with comments (JSONC), JSON5 |
| `ini-edit` | INI, Java properties, and other `key=value` files |

## Install

Add the repository and the libraries you need:

```kotlin
repositories {
    maven("https://skidamek.github.io/maven/")
}

dependencies {
    implementation("pl.skidam:toml-edit:0.7.0")
    implementation("pl.skidam:json-edit:0.7.0")
    implementation("pl.skidam:ini-edit:0.7.0")
}
```

## Edit a file

All three libraries work the same way. Take this TOML file:

```toml
[network]
port = 25565 # default

[packs]
# loaded from top to bottom
enabled = [
  'base', # always first
  'old',
]
```

Change it:

```java
TomlDocument doc = TomlEdit.parse(bytes).document();

doc.set(DocPath.of("network", "port"), Value.integer(25566));
doc.ensure(DocPath.of("network", "motd"), Value.str("Hello"), "Shown in the server list");
doc.append(DocPath.of("packs", "enabled"), Value.str("extra"));
doc.remove(DocPath.of("packs", "enabled", 1));

byte[] updated = doc.bytes();
```

And get this:

```toml
[network]
port = 25566 # default
# Shown in the server list
motd = "Hello"

[packs]
# loaded from top to bottom
enabled = [
  'base', # always first
  'extra',
]
```

`document()` throws if the file has a syntax error. To handle errors yourself, check `isOk()` on the result of `parse` first; `error()` then has the line, the column, and the reason.

### JSON

```java
JsonDocument doc = JsonEdit.parse(bytes).document();

doc.set(DocPath.of("render", "clouds"), Value.bool(false));
doc.insert(DocPath.of("packs", 0), Value.str("base"));

byte[] updated = doc.bytes();
```

A document allows what its file already uses, so plain JSON stays plain JSON and JSON5 keeps its single quotes. Pass a `JsonDialect` to decide yourself: `JsonEdit.parse(bytes, JsonDialect.STRICT)` refuses files with comments, and `JsonDialect.JSONC` lets you add comments to a file that has none.

### INI and properties

```java
IniDocument doc = IniEdit.parse(bytes).document();

doc.set(DocPath.of("gamma"), Value.floating(0.5));
doc.set(DocPath.of("video", "vsync"), Value.bool(true)); // vsync in the [video] section

byte[] updated = doc.bytes();
```

Files that use `:` instead of `=`, such as Minecraft's `options.txt`, are recognized. All values read as text, and backslash escapes are left as they are. Files with more structure, such as YAML or Forge 1.12 `.cfg` files, are refused.

### New files

`TomlEdit.empty()` starts an empty document. `TomlEdit.write(tree)` turns a tree of values into a file, with comments if you pass them. `JsonEdit` and `IniEdit` have the same methods.

## Methods

A path is made of keys and list positions: `DocPath.of("servers", 0, "port")`.

| Method | What it does |
| --- | --- |
| `get(path)` | Reads one value. `tree()` reads all of them. |
| `set(path, value)` | Changes a value, or adds it if it is missing. Lists and sections change only where they differ. |
| `ensure(path, value, comment)` | Adds a value only if it is missing. The comment is optional. |
| `merge(tree)` | Changes and adds many values at once and leaves all other keys alone. |
| `remove(path)` | Removes a key, a section, or a list item. |
| `rename(from, to)` | Renames or moves a key together with its comment. |
| `insert(path, value)`, `append(path, value)` | Add a list item at a position or at the end. |
| `comment(path)`, `setComment(path, text)` | Read and change the comment above a key. |
| `source(path)`, `setSource(path, text)` | Read and write a value the way the file spells it, such as `0xFF`. |
| `atomic(edits)` | Runs several edits as one: either all of them happen or none. |

For whole configs, `reader()` reads values as the types you ask for and reports wrong types and unknown keys. `DocSchema` holds the defaults and comments of a config, and uses them to write a new file or to add missing settings to an existing one.

## What you can rely on

- A file you do not change comes back byte for byte the same.
- An edit that fails throws `EditException` and changes nothing.
- Every edit is read back and compared with what you asked for before it is kept.

## Build

`./gradlew build` compiles and tests everything.

## License

[BSD 3-Clause](LICENSE)
