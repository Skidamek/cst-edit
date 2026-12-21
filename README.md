# cst-edit

Zero-dependency Java 17 lossless concrete syntax tree (CST) editors for TOML, JSON, JSONC, JSON5, INI, and `.properties` files.

Most Java parsers rewrite the entire file on save, stripping comments, blank lines, and formatting. `cst-edit` keeps every input byte inside a typed CST. Programmatic edits touch only the targeted nodes and leave comments, blank lines, indentation, key order, quote style, and line endings intact.

## Artifacts

| Artifact | Purpose | Size |
| --- | --- | --- |
| `pl.skidam:cst-edit` | Shared core: `Document`, `Value`, `DocPath`, `Comments`, `ReconcilePolicy`, `ValueReader`, `DocSchema`, `ParseResult`, `ParseError`, and the `CstDocument` base for format modules. | ~63 KB |
| `pl.skidam:toml-edit` | Lossless TOML 1.1.0 CST editor (verified against all 720 BurntSushi `toml-test` v1.1.0 cases) and TOML 1.0.0-compatible canonical writer. | ~88 KB |
| `pl.skidam:json-edit` | Lossless JSON (RFC 8259), JSONC, and JSON5 CST editor with minimal-dialect detection (`JsonEdit.parseAuto`) and style adaptation. | ~42 KB |
| `pl.skidam:ini-edit` | Lossless editor for INI, `.properties`, and other `key=value` or `key:value` line files, such as Minecraft's `options.txt`. | ~17 KB |

## Installation

Add the Maven repository and depend on the format module you need. Each format module pulls in `cst-edit` transitively.

```kotlin
repositories {
    maven("https://skidamek.github.io/maven/")
}

dependencies {
    implementation("pl.skidam:toml-edit:0.6.0")
    implementation("pl.skidam:json-edit:0.6.0")
    implementation("pl.skidam:ini-edit:0.6.0")
}
```

## Quick start

### Editing TOML

```java
ParseResult<TomlDocument> result = TomlEdit.parse(bytes);
if (!result.isOk()) {
    throw new IllegalArgumentException(result.error().toString());
}
TomlDocument doc = result.document();

// Update a scalar in place; trailing comments and layout survive.
doc.set(DocPath.of("network", "bind-port"), Value.integer(25566));

// Add a missing key with a comment; no-op if already present.
doc.ensure(DocPath.of("secrets", "validate"), Value.bool(true), "require login-issued download secret");

// Rename a key while keeping its value CST and attached comments.
doc.rename(DocPath.of("legacy-flag"), DocPath.of("modern-flag"));

byte[] updated = doc.text();
```

### Editing JSON, JSONC, and JSON5

```java
// Detects the minimal dialect required by the input: strict JSON stays strict,
// while JSONC/JSON5 files keep their comments, quotes, unquoted keys, and trailing commas.
ParseResult<JsonDocument> result = JsonEdit.parseAuto(bytes);
if (!result.isOk()) {
    throw new IllegalArgumentException(result.error().toString());
}
JsonDocument doc = result.document();

doc.set(DocPath.of("quality", "clouds"), Value.bool(false));
doc.arrayInsert(DocPath.of("packs"), 0, Value.str("file/Base.zip"));

// Group multiple edits into one atomic transaction.
doc.atomic(d -> {
    d.ensure(DocPath.of("fps"), Value.integer(60), "target frame cap");
    d.remove(DocPath.of("deprecated"));
});

byte[] updated = doc.text();
```

Use `JsonEdit.parse(bytes)` for strict RFC 8259 parsing, or `JsonEdit.parse(bytes, JsonDialect.JSONC)` / `JsonDialect.JSON5` when you want to enforce a specific dialect.

### Editing INI and properties

```java
// Works out whether the file separates keys with '=' or ':'.
ParseResult<IniDocument> result = IniEdit.parse(bytes);
if (!result.isOk()) {
    throw new IllegalArgumentException(result.error().toString());
}
IniDocument doc = result.document();

doc.set(DocPath.of("gamma"), Value.floating(0.5));
doc.ensure(DocPath.of("video", "vsync"), Value.bool(true), null); // key "vsync" in section [video]

byte[] updated = doc.text();
```

## Core API (`pl.skidam.cstedit`)

- **Document (`Document`)**: Implemented by `TomlDocument`, `JsonDocument`, and `IniDocument`. Supports `text()`, `textString()`, `tree()`, `reader()`, `has(DocPath)`, `atomic(Consumer<Document>)`, `set`, `source`, `setSource`, `arrayInsert`, `arrayRemove`, `attachedComment`, `setComment`, `insertMember`, `removeMember`, `reconcile`, `ensure`, `materialize`, `rename`, and `remove`.
- **Exact spelling (`source`, `setSource`)**: Read one value as the text the file has (`0xFF`, `1.50`, a multi-line array) and write such text back. JSON text that needs a richer dialect than the document has is respelled in the document's dialect.
- **Values and paths (`Value`, `DocPath`)**: Sealed value tree (`Obj`, `Arr`, `Str`, `Int`, `Float`, `Bool`, `Null`, and RFC 3339 temporals) with source literal metadata and deep `copy()`. Format adapters reject unsupported value kinds with `EditException` (`Null` in TOML; temporal values and non-finite floats in strict JSON; arrays in line files).
- **Typed reading (`ValueReader`)**: Reflection-free typed reads for scalars, enums, collections, and nested objects, with path-aware `ValidationException` errors and recursive `unknownKeys()` reporting.
- **Schemas (`DocSchema`)**: Declarative defaults, comments, and dynamic sections for canonical generation (`canonical(CanonicalSerializer)`) and lossless convergence (`ensureDefaults`, `apply`).
- **Errors (`ParseResult`, `ParseError`, `CstException`)**: Positioned parse errors (`line`, `column`, `byteOffset`, `ErrorKind`) and sealed runtime exceptions (`EditException`, `ValidationException`) carrying the offending `DocPath`.

## Guarantees

- **Byte-exact roundtrip**: Parsing and rendering an unedited document returns the original bytes unchanged.
- **No-op preservation**: Setting a key to its current semantic value leaves the CST untouched.
- **Verified edits**: Every edit or `atomic(...)` block is parsed again before it is accepted. If the output does not parse or does not hold the data you wrote, the edit throws `EditException`.
- **Atomic transactions**: Any exception during an edit or `atomic(...)` block rolls back to the bytes from before it.
- **Dialect safety in `json-edit`**: Edits never emit syntax outside the document's active `JsonDialect`. Strict JSON never receives comments, trailing commas, single quotes, or unquoted keys.

## Build and verify

```sh
./gradlew build
./gradlew :toml-edit:fuzz -Piters=50000
./gradlew :json-edit:fuzz -Piters=50000
./gradlew :ini-edit:fuzz -Piters=50000
./gradlew publishToMavenLocal
```

## License

Licensed under the [BSD 3-Clause License](LICENSE).
