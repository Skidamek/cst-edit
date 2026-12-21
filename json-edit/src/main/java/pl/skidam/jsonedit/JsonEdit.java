package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.ParseResult;
import pl.skidam.cstedit.Value;
import pl.skidam.cstedit.internal.Parsing;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Reads and writes JSON files, with or without comments, and JSON5 files. */
public final class JsonEdit {
	private JsonEdit() {}

	/**
	 * Parses a JSON, JSONC, or JSON5 file. The document allows what the file already uses: a file with
	 * comments may get more of them, and a plain JSON file stays plain JSON.
	 *
	 * @param bytes UTF-8 file content
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<JsonDocument> parse(byte[] bytes) {
		return Parsing.bytes(bytes, JsonEdit::detect);
	}

	/**
	 * Parses JSON, JSONC, or JSON5 text, like {@link #parse(byte[])}.
	 *
	 * @param text JSON text
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<JsonDocument> parse(String text) {
		return Parsing.text(text, JsonEdit::detect);
	}

	/**
	 * Parses a file that must follow {@code dialect}. Use {@link JsonDialect#STRICT} to refuse comments,
	 * or {@link JsonDialect#JSONC} to allow adding comments to a file that has none yet.
	 *
	 * @param bytes UTF-8 file content
	 * @param dialect syntax the file and later edits may use
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<JsonDocument> parse(byte[] bytes, JsonDialect dialect) {
		Objects.requireNonNull(dialect, "dialect");
		return Parsing.bytes(bytes, owned -> document(owned, dialect));
	}

	/**
	 * Parses text that must follow {@code dialect}, like {@link #parse(byte[], JsonDialect)}.
	 *
	 * @param text JSON text
	 * @param dialect syntax the text and later edits may use
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<JsonDocument> parse(String text, JsonDialect dialect) {
		Objects.requireNonNull(dialect, "dialect");
		return Parsing.text(text, owned -> document(owned, dialect));
	}

	private static JsonDocument detect(byte[] bytes) {
		JsonParser.Parsed parsed = JsonParser.detect(bytes);
		return new JsonDocument(parsed.doc(), parsed.detectedDialect(), bytes);
	}

	private static JsonDocument document(byte[] bytes, JsonDialect dialect) {
		return new JsonDocument(JsonParser.parse(bytes, dialect), dialect, bytes);
	}

	/**
	 * Creates an empty plain JSON object.
	 *
	 * @return document holding {@code {}}
	 */
	public static JsonDocument empty() {
		return empty(JsonDialect.STRICT);
	}

	/**
	 * Creates an empty JSON object.
	 *
	 * @param dialect syntax later edits may use
	 * @return document holding {@code {}}
	 */
	public static JsonDocument empty(JsonDialect dialect) {
		return document("{}".getBytes(StandardCharsets.UTF_8), Objects.requireNonNull(dialect, "dialect"));
	}

	/**
	 * Writes a new plain JSON file, indented by two spaces.
	 *
	 * @param tree values to write
	 * @return UTF-8 file content
	 */
	public static byte[] write(Value.Obj tree) {
		return write(tree, Comments.NONE);
	}

	/**
	 * Writes a new JSON file with comments. Without any comments it is plain JSON.
	 *
	 * @param tree values to write
	 * @param comments banner and comments to write along
	 * @return UTF-8 file content
	 */
	public static byte[] write(Value.Obj tree, Comments comments) {
		boolean plain = (comments.banner() == null || comments.banner().isEmpty()) && comments.byPath().isEmpty();
		return write(tree, comments, plain ? JsonDialect.STRICT : JsonDialect.JSONC);
	}

	/**
	 * Writes a new file in the given dialect.
	 *
	 * @param tree values to write
	 * @param comments banner and comments to write along, left out if {@code dialect} has no comments
	 * @param dialect syntax the file may use
	 * @return UTF-8 file content
	 */
	public static byte[] write(Value.Obj tree, Comments comments, JsonDialect dialect) {
		return JsonFormatter.write(tree, comments, dialect);
	}
}
