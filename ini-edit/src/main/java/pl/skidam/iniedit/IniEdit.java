package pl.skidam.iniedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.ParseResult;
import pl.skidam.cstedit.Value;
import pl.skidam.cstedit.internal.Parsing;

import java.util.Objects;

/** Reads and writes INI files, Java properties, and other {@code key=value} or {@code key:value} files. */
public final class IniEdit {
	private IniEdit() {}

	/**
	 * Parses a file, working out whether it separates keys and values with {@code =} or {@code :}.
	 *
	 * @param bytes UTF-8 file content
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<IniDocument> parse(byte[] bytes) {
		return Parsing.bytes(bytes, owned -> new IniDocument(IniParser.parse(owned), owned));
	}

	/**
	 * Parses text, like {@link #parse(byte[])}.
	 *
	 * @param text file content
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<IniDocument> parse(String text) {
		return Parsing.text(text, owned -> new IniDocument(IniParser.parse(owned), owned));
	}

	/**
	 * Parses a file whose separator is known, for example because the file may be too short to tell.
	 *
	 * @param bytes UTF-8 file content
	 * @param separator {@code '='} or {@code ':'}
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<IniDocument> parse(byte[] bytes, char separator) {
		checkSeparator(separator);
		return Parsing.bytes(bytes, owned -> document(owned, separator));
	}

	/**
	 * Parses text whose separator is known, like {@link #parse(byte[], char)}.
	 *
	 * @param text file content
	 * @param separator {@code '='} or {@code ':'}
	 * @return the document, or the position and reason of the first error
	 */
	public static ParseResult<IniDocument> parse(String text, char separator) {
		checkSeparator(separator);
		return Parsing.text(text, owned -> document(owned, separator));
	}

	/**
	 * Creates an empty document that separates keys and values with {@code =}.
	 *
	 * @return document without any keys
	 */
	public static IniDocument empty() {
		return empty('=');
	}

	/**
	 * Creates an empty document.
	 *
	 * @param separator {@code '='} or {@code ':'}
	 * @return document without any keys
	 */
	public static IniDocument empty(char separator) {
		checkSeparator(separator);
		return document(new byte[0], separator);
	}

	/**
	 * Writes a new file with {@code =} between keys and values.
	 *
	 * @param tree values to write
	 * @return UTF-8 file content
	 */
	public static byte[] write(Value.Obj tree) {
		return write(tree, Comments.NONE);
	}

	/**
	 * Writes a new file with comments and {@code =} between keys and values.
	 *
	 * @param tree values to write
	 * @param comments banner and comments to write along
	 * @return UTF-8 file content
	 */
	public static byte[] write(Value.Obj tree, Comments comments) {
		return write(tree, comments, '=');
	}

	/**
	 * Writes a new file.
	 *
	 * @param tree values to write
	 * @param comments banner and comments to write along
	 * @param separator {@code '='} or {@code ':'}
	 * @return UTF-8 file content
	 */
	public static byte[] write(Value.Obj tree, Comments comments, char separator) {
		Objects.requireNonNull(tree, "tree");
		IniDocument doc = empty(separator);
		doc.writeBanner(comments.banner());
		doc.merge(DocPath.root(), tree, comments);
		return doc.bytes();
	}

	private static IniDocument document(byte[] bytes, char separator) {
		return new IniDocument(IniParser.parse(bytes, separator), bytes);
	}

	private static void checkSeparator(char separator) {
		if (separator != '=' && separator != ':') throw new IllegalArgumentException("separator must be '=' or ':'");
	}
}
