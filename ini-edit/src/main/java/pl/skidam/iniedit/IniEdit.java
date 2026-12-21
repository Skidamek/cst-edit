package pl.skidam.iniedit;

import pl.skidam.cstedit.ParseResult;

import java.util.Objects;

/**
 * Public entry point for lossless parsing of INI, {@code .properties}, and other
 * one-entry-per-line files, such as Minecraft's {@code options.txt}.
 */
public final class IniEdit {
	private IniEdit() {}

	/**
	 * Parses a UTF-8 line file, working out whether it separates keys with {@code =} or {@code :}.
	 *
	 * @param bytes raw UTF-8 bytes
	 * @return parsed {@link IniDocument} or positioned parse error
	 */
	public static ParseResult<IniDocument> parse(byte[] bytes) {
		byte[] owned = Objects.requireNonNull(bytes, "bytes").clone();
		return ParseResult.of(() -> new IniDocument(IniParser.parse(owned), owned));
	}

	/**
	 * Parses a line file from a Java {@link String}, working out its separator.
	 *
	 * @param text source text
	 * @return parsed {@link IniDocument} or positioned parse error
	 */
	public static ParseResult<IniDocument> parse(String text) {
		return ParseResult.ofText(text, IniEdit::parse);
	}

	/**
	 * Parses a UTF-8 line file whose separator is already known. Use it for a fragment that belongs to
	 * another document, where too few lines are left to tell the separator.
	 *
	 * @param bytes raw UTF-8 bytes
	 * @param separator {@code '='} or {@code ':'}
	 * @return parsed {@link IniDocument} or positioned parse error
	 */
	public static ParseResult<IniDocument> parse(byte[] bytes, char separator) {
		IniDocument.checkSeparator(separator);
		byte[] owned = Objects.requireNonNull(bytes, "bytes").clone();
		return ParseResult.of(() -> new IniDocument(IniParser.parse(owned, separator), owned));
	}
}
