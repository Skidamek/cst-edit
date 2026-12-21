package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Public entry point for parsing and canonical TOML writing. */
public final class TomlEdit {
	private TomlEdit() {}

	/**
	 * Parses a UTF-8 TOML 1.1.0 document. Fail-fast; returns either a {@link TomlDocument} or a {@link ParseError}.
	 *
	 * @param bytes raw UTF-8 TOML bytes
	 * @return a {@link TomlDocument} on success or a positioned {@link ParseError} on syntax/UTF-8 failure
	 */
	public static ParseResult<TomlDocument> parse(byte[] bytes) {
		Objects.requireNonNull(bytes, "bytes");
		return parseOwned(bytes.clone());
	}

	/**
	 * Parses a TOML 1.1.0 document from a Java {@link String}. Rejects unpaired UTF-16 surrogates as
	 * {@link ErrorKind#INVALID_UTF8} rather than silently replacing them.
	 *
	 * @param text TOML source text
	 * @return a {@link TomlDocument} on success or a positioned {@link ParseError} on syntax/UTF-8 failure
	 */
	public static ParseResult<TomlDocument> parse(String text) {
		Objects.requireNonNull(text, "text");
		int bad = Utf8.firstUnpairedSurrogate(text);
		if (bad >= 0) {
			return ParseResult.err(Utf8.unpairedSurrogateError(text, bad));
		}
		return parseOwned(text.getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Canonical TOML serialization (1.0.0-compatible subset, UTF-8, no BOM, LF).
	 *
	 * @param root root table to serialize
	 * @return UTF-8 canonical TOML bytes
	 */
	public static byte[] canonical(Value.Obj root) {
		return CanonicalWriter.write(root, Comments.NONE);
	}

	/**
	 * Canonical TOML serialization with banner and per-path comments at any depth.
	 *
	 * @param root root table to serialize
	 * @param comments banner and per-path comment declarations
	 * @return UTF-8 canonical TOML bytes
	 */
	public static byte[] canonical(Value.Obj root, Comments comments) {
		return CanonicalWriter.write(root, comments);
	}

	/**
	 * Canonical TOML serialization as a {@link String} (1.0.0-compatible subset, LF).
	 *
	 * @param root root table to serialize
	 * @return canonical TOML text
	 */
	public static String canonicalString(Value.Obj root) {
		return CanonicalWriter.writeString(root, Comments.NONE);
	}

	/**
	 * Canonical TOML serialization as a {@link String} with banner and per-path comments at any depth.
	 *
	 * @param root root table to serialize
	 * @param comments banner and per-path comment declarations
	 * @return canonical TOML text
	 */
	public static String canonicalString(Value.Obj root, Comments comments) {
		return CanonicalWriter.writeString(root, comments);
	}

	private static ParseResult<TomlDocument> parseOwned(byte[] owned) {
		try {
			Cst.Doc doc = TomlParser.parse(owned);
			return ParseResult.ok(new TomlDocument(doc, owned));
		} catch (ParseFailure failure) {
			return ParseResult.err(failure.toParseError());
		}
	}

}
