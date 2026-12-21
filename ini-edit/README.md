# ini-edit

Zero-dependency Java 17 lossless editor for INI, `.properties`, and other files that hold one entry per line, built on `cst-edit`.

## Supported syntax

```ini
; a comment starts with '#', ';', '!' or '//'
language = en

[video]
vsync = true
```

- **Entries**: `key=value` or `key:value`. `IniEdit.parse(byte[])` picks the separator that fits every line. Pass it yourself with `IniEdit.parse(byte[], char)` when you parse a fragment of a file whose separator you know.
- **Sections**: `[name]` headers. Entries above the first header belong to the root, so the example holds `DocPath.of("language")` and `DocPath.of("video", "vsync")`. A repeated header reopens its section.
- **Values**: Text without surrounding spaces, always read as `Value.Str`. Numbers and booleans you write are stored as text.

Every line must be blank, a comment, a header, or an entry with a key that is unique in its section. Files in richer formats (JSON, YAML, Forge 1.12 `.cfg`) return a positioned `ParseError`.

Backslash escapes and line continuations of `.properties` files stay plain text: `a\=b` is not decoded.
