package pl.skidam.cstedit.internal;

import pl.skidam.cstedit.ErrorKind;
import pl.skidam.cstedit.ParseError;

/** Fail-fast parse abort thrown inside format parsers and reported to callers as a {@link ParseError}. */
public final class ParseFailure extends RuntimeException {
	private static final long serialVersionUID = 1L;
	private final transient ParseError error;

	/**
	 * Creates a parse abort at an exact input position.
	 *
	 * @param kind error category
	 * @param message human-readable error description
	 * @param line 1-based line number
	 * @param column 1-based UTF-8 code-point column
	 * @param byteOffset 0-based byte offset in the input buffer
	 */
	public ParseFailure(ErrorKind kind, String message, int line, int column, int byteOffset) {
		super(message, null, false, false);
		this.error = new ParseError(kind, message, line, column, byteOffset);
	}

	/**
	 * Returns the positioned error.
	 *
	 * @return positioned {@link ParseError}
	 */
	public ParseError error() {
		return error;
	}
}
