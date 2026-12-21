package pl.skidam.tomledit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.ParseResult;
import pl.skidam.cstedit.Value;
import pl.skidam.cstedit.internal.Parsing;

/** Reads and writes TOML 1.1 files. */
public final class TomlEdit {
	private TomlEdit() {}

	/**
	 * Parses a TOML file.
	 *
	 * @param bytes UTF-8 file content
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<TomlDocument> parse(byte[] bytes) {
		return Parsing.bytes(bytes, TomlEdit::document);
	}

	/**
	 * Parses TOML text.
	 *
	 * @param text TOML text
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<TomlDocument> parse(String text) {
		return Parsing.text(text, TomlEdit::document);
	}

	private static TomlDocument document(byte[] bytes) {
		return new TomlDocument(TomlParser.parse(bytes), bytes);
	}

	/**
	 * Creates an empty document.
	 *
	 * @return document without any keys
	 */
	public static TomlDocument empty() {
		return document(new byte[0]);
	}

	/**
	 * Writes a new TOML file.
	 *
	 * @param tree values to write
	 * @return UTF-8 file content that TOML 1.0 parsers can read too
	 */
	public static byte[] write(Value.Obj tree) {
		return write(tree, Comments.NONE);
	}

	/**
	 * Writes a new TOML file with comments.
	 *
	 * @param tree values to write
	 * @param comments banner and comments to write along
	 * @return UTF-8 file content that TOML 1.0 parsers can read too
	 */
	public static byte[] write(Value.Obj tree, Comments comments) {
		return TomlWriter.write(tree, comments);
	}
}
