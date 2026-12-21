package pl.skidam.cstedit;

import java.util.Objects;

/**
 * Outcome of parsing a document: either a parsed {@link Document} of type {@code D} or a
 * positioned {@link ParseError}.
 *
 * @param <D> concrete {@link Document} type
 */
public sealed interface ParseResult<D extends Document> permits ParseResult.Ok, ParseResult.Err {
	/**
	 * Returns {@code true} when parsing succeeded and {@link #document()} is available.
	 *
	 * @return {@code true} if parsing succeeded
	 */
	boolean isOk();

	/**
	 * Returns the parsed document.
	 *
	 * @return the parsed document
	 * @throws IllegalStateException if parsing failed
	 */
	D document();

	/**
	 * Returns the parse failure.
	 *
	 * @return the {@link ParseError}
	 * @throws IllegalStateException if parsing succeeded
	 */
	ParseError error();

	/**
	 * Wraps a parsed document in a successful {@link ParseResult}.
	 *
	 * @param <D> concrete {@link Document} type
	 * @param document parsed document
	 * @return successful {@link ParseResult}
	 */
	static <D extends Document> ParseResult<D> ok(D document) {
		return new Ok<>(document);
	}

	/**
	 * Wraps a {@link ParseError} in a failed {@link ParseResult}.
	 *
	 * @param <D> concrete {@link Document} type
	 * @param error positioned parse error
	 * @return failed {@link ParseResult}
	 */
	static <D extends Document> ParseResult<D> err(ParseError error) {
		return new Err<>(error);
	}

	/**
	 * Successful parse outcome holding a {@link Document}.
	 *
	 * @param <D> concrete {@link Document} type
	 * @param document parsed document
	 */
	record Ok<D extends Document>(D document) implements ParseResult<D> {
		/**
		 * Validates that {@code document} is non-null.
		 *
		 * @param document parsed document
		 */
		public Ok {
			Objects.requireNonNull(document, "document");
		}

		@Override
		public boolean isOk() {
			return true;
		}

		@Override
		public ParseError error() {
			throw new IllegalStateException("this document parsed successfully");
		}
	}

	/**
	 * Failed parse outcome holding a {@link ParseError}.
	 *
	 * @param <D> concrete {@link Document} type
	 * @param error positioned parse error
	 */
	record Err<D extends Document>(ParseError error) implements ParseResult<D> {
		/**
		 * Validates that {@code error} is non-null.
		 *
		 * @param error positioned parse error
		 */
		public Err {
			Objects.requireNonNull(error, "error");
		}

		@Override
		public boolean isOk() {
			return false;
		}

		@Override
		public D document() {
			throw new IllegalStateException("parse failed: " + error);
		}
	}
}
