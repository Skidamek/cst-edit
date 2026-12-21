# json-edit

Zero-dependency Java 17 lossless JSON, JSONC, and JSON5 concrete syntax tree (CST) editor built on `cst-edit`.

## Supported dialects

- `JsonDialect.STRICT`: RFC 8259 JSON. Rejects comments, trailing commas, single quotes, unquoted keys, and extended numeric literals.
- `JsonDialect.JSONC`: Allows `//` and `/* ... */` comments and trailing commas.
- `JsonDialect.JSON5`: Full JSON5 syntax (comments, trailing commas, single-quoted strings, unquoted identifier keys, line continuations, hex integers, leading `+`, leading/trailing decimal dots, `Infinity`, `NaN`, and JSON5 whitespace).
- `JsonEdit.parseAuto(byte[])`: Parses the input and selects the minimal `JsonDialect` required by its syntax so edits never introduce features the reader does not accept.
