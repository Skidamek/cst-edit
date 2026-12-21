package pl.skidam.cstedit.internal;

import pl.skidam.cstedit.Document;
import pl.skidam.cstedit.ErrorKind;
import pl.skidam.cstedit.ParseResult;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Function;

/** Turns format parsers into the public {@code parse} methods. */
public final class Parsing {
	private Parsing() {}

	/**
	 * Parses a private copy of {@code bytes} and reports a {@link ParseFailure} as a failed {@link ParseResult}.
	 *
	 * @param <D> concrete {@link Document} type
	 * @param bytes UTF-8 source
	 * @param parser parser that may keep the array it is given
	 * @return parse outcome
	 */
	public static <D extends Document> ParseResult<D> bytes(byte[] bytes, Function<byte[], D> parser) {
		byte[] owned = Objects.requireNonNull(bytes, "bytes").clone();
		try {
			return ParseResult.ok(parser.apply(owned));
		} catch (ParseFailure failure) {
			return ParseResult.err(failure.error());
		}
	}

	/**
	 * Works like {@link #bytes(byte[], Function)} for text. Text with unpaired surrogates has no UTF-8
	 * form and fails with {@link ErrorKind#INVALID_UTF8}.
	 *
	 * @param <D> concrete {@link Document} type
	 * @param text source text
	 * @param parser parser that may keep the array it is given
	 * @return parse outcome
	 */
	public static <D extends Document> ParseResult<D> text(String text, Function<byte[], D> parser) {
		int bad = Utf8.firstUnpairedSurrogate(Objects.requireNonNull(text, "text"));
		if (bad >= 0) return ParseResult.err(Utf8.unpairedSurrogateError(text, bad));
		return bytes(text.getBytes(StandardCharsets.UTF_8), parser);
	}
}
