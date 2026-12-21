# cst-edit

Zero-dependency Java 17 lossless concrete syntax tree (CST) editors for documents that humans edit by hand and programs update.

## Modules

- **`pl.skidam:cst-edit`**: shared core (`Document`, `Value`, `DocPath`, `Comments`, `ReconcilePolicy`, `ValueReader`, `DocSchema`, `Lcs`, `Utf8`, positioned `ParseError`).
- **`pl.skidam:toml-edit`**: lossless TOML 1.1.0 CST editor verified against all 720 cases of the BurntSushi `toml-test` v1.1.0 suite, with TOML 1.0.0-compatible canonical writer.
- **`pl.skidam:json-edit`**: lossless JSON, JSONC, and JSON5 CST editor with minimal-dialect auto-detection (`JsonEdit.parseAuto`), style adaptation, and commit-time dialect verification.

## Installation

```kotlin
repositories {
    maven("https://skidamek.github.io/maven/")
}

dependencies {
    implementation("pl.skidam:toml-edit:0.5.0")
    implementation("pl.skidam:json-edit:0.5.0")
}
```

## Build and verify

```sh
./gradlew build
./gradlew :toml-edit:fuzz -Piters=50000
./gradlew :json-edit:fuzz -Piters=50000
./gradlew publishToMavenLocal
```

## License

Licensed under the [BSD 3-Clause License](LICENSE).
