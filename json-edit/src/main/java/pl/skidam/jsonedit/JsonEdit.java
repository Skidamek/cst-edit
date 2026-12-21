package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.ParseResult;
import pl.skidam.cstedit.Value;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Public entry point for lossless JSON, JSONC, and JSON5 parsing and canonical serialization.
 */
public final class JsonEdit {
	private JsonEdit() {}

	/**
	 * Parses a strict RFC 8259 UTF-8 JSON document.
	 *
	 * @param bytes raw UTF-8 bytes
	 * @return parsed {@link JsonDocument} or positioned parse error
	 */
	public static ParseResult<JsonDocument> parse(byte[] bytes) {
		return parse(bytes, JsonDialect.STRICT);
	}

	/**
	 * Parses a strict RFC 8259 JSON document from a Java {@link String}.
	 *
	 * @param text JSON source text
	 * @return parsed {@link JsonDocument} or positioned parse error
	 */
	public static ParseResult<JsonDocument> parse(String text) {
		return parse(text, JsonDialect.STRICT);
	}

	/**
	 * Parses a UTF-8 JSON/JSONC/JSON5 document under an explicit {@link JsonDialect}.
	 *
	 * @param bytes raw UTF-8 bytes
	 * @param dialect capability profile
	 * @return parsed {@link JsonDocument} or positioned parse error
	 */
	public static ParseResult<JsonDocument> parse(byte[] bytes, JsonDialect dialect) {
		Objects.requireNonNull(bytes, "bytes");
		Objects.requireNonNull(dialect, "dialect");
		byte[] owned = bytes.clone();
		return ParseResult.of(() -> new JsonDocument(JsonParser.parse(owned, dialect), dialect, owned));
	}

	/**
	 * Parses a JSON/JSONC/JSON5 document from a Java {@link String} under an explicit
	 * {@link JsonDialect}.
	 *
	 * @param text source text
	 * @param dialect capability profile
	 * @return parsed {@link JsonDocument} or positioned parse error
	 */
	public static ParseResult<JsonDocument> parse(String text, JsonDialect dialect) {
		return ParseResult.ofText(text, bytes -> parse(bytes, dialect));
	}

	/**
	 * Parses a UTF-8 JSON, JSONC, or JSON5 document and automatically detects the minimal
	 * {@link JsonDialect} required by its syntax. Plain RFC 8259 JSON resolves to
	 * {@link JsonDialect#STRICT}; comments, trailing commas, single quotes, unquoted keys, and
	 * extended numbers are enabled only when present in the input.
	 *
	 * @param bytes raw UTF-8 bytes
	 * @return parsed {@link JsonDocument} with minimal detected dialect, or positioned parse error
	 */
	public static ParseResult<JsonDocument> parseAuto(byte[] bytes) {
		Objects.requireNonNull(bytes, "bytes");
		byte[] owned = bytes.clone();
		return ParseResult.of(() -> {
			JsonParser.Parsed parsed = JsonParser.parseAuto(owned);
			return new JsonDocument(parsed.doc(), parsed.detectedDialect(), owned);
		});
	}

	/**
	 * Parses a JSON, JSONC, or JSON5 document from a Java {@link String} and automatically detects
	 * the minimal {@link JsonDialect} required by its syntax.
	 *
	 * @param text source text
	 * @return parsed {@link JsonDocument} with minimal detected dialect, or positioned parse error
	 */
	public static ParseResult<JsonDocument> parseAuto(String text) {
		return ParseResult.ofText(text, JsonEdit::parseAuto);
	}

	/**
	 * Canonical strict RFC 8259 JSON serialization (2-space indented, UTF-8, LF).
	 *
	 * @param root root object to serialize
	 * @return UTF-8 canonical JSON bytes
	 */
	public static byte[] canonical(Value.Obj root) {
		return JsonFormatter.writeCanonical(root, Comments.NONE, JsonDialect.STRICT);
	}

	/**
	 * Canonical JSON serialization with optional comments. Comments are emitted only when non-empty
	 * (switching output dialect to {@link JsonDialect#JSONC}); when {@code comments} is empty, strict
	 * RFC 8259 JSON is emitted.
	 *
	 * @param root root object to serialize
	 * @param comments banner and per-path comment declarations
	 * @return UTF-8 canonical bytes
	 */
	public static byte[] canonical(Value.Obj root, Comments comments) {
		Objects.requireNonNull(comments, "comments");
		boolean hasComments = (comments.banner() != null && !comments.banner().isEmpty()) || !comments.byPath().isEmpty();
		return JsonFormatter.writeCanonical(root, comments, hasComments ? JsonDialect.JSONC : JsonDialect.STRICT);
	}

	/**
	 * Canonical JSON/JSONC/JSON5 serialization under an explicit {@link JsonDialect}.
	 *
	 * @param root root object to serialize
	 * @param comments banner and per-path comment declarations (omitted when dialect forbids comments)
	 * @param dialect target output dialect
	 * @return UTF-8 canonical bytes
	 */
	public static byte[] canonical(Value.Obj root, Comments comments, JsonDialect dialect) {
		return JsonFormatter.writeCanonical(root, comments, dialect);
	}

	/**
	 * Canonical strict RFC 8259 JSON serialization as a {@link String}.
	 *
	 * @param root root object to serialize
	 * @return canonical JSON text
	 */
	public static String canonicalString(Value.Obj root) {
		return new String(canonical(root), StandardCharsets.UTF_8);
	}

	/**
	 * Canonical JSON serialization with optional comments as a {@link String}.
	 *
	 * @param root root object to serialize
	 * @param comments banner and per-path comment declarations
	 * @return canonical JSON/JSONC text
	 */
	public static String canonicalString(Value.Obj root, Comments comments) {
		return new String(canonical(root, comments), StandardCharsets.UTF_8);
	}

	/**
	 * Canonical JSON/JSONC/JSON5 serialization under an explicit {@link JsonDialect} as a {@link String}.
	 *
	 * @param root root object to serialize
	 * @param comments banner and per-path comment declarations
	 * @param dialect target output dialect
	 * @return canonical text
	 */
	public static String canonicalString(Value.Obj root, Comments comments, JsonDialect dialect) {
		return new String(canonical(root, comments, dialect), StandardCharsets.UTF_8);
	}
}
