package pl.skidam.cstedit;

/** Positioned parse error taxonomy shared across CST format parsers. */
public enum ErrorKind {
	/** Input bytes are not valid UTF-8. */
	INVALID_UTF8,
	/** Unexpected character or token for the current grammatical construct. */
	UNEXPECTED_TOKEN,
	/** String literal reached end-of-line (single-line) or end-of-file without a closing delimiter. */
	UNTERMINATED_STRING,
	/** Container or header was not closed before end-of-file. */
	UNTERMINATED_CONTAINER,
	/** Unknown, incomplete, or out-of-range escape sequence in a string. */
	BAD_ESCAPE,
	/** Disallowed control character in string, comment, or whitespace. */
	CONTROL_CHARACTER,
	/** Malformed or out-of-range numeric literal. */
	INVALID_NUMBER,
	/** Malformed or out-of-range RFC 3339 date, time, or datetime literal. */
	INVALID_DATETIME,
	/** Duplicate key defined within the same object or table scope. */
	DUPLICATE_KEY,
	/** Illegal table or inline-table redefinition or reopening. */
	REDEFINED_TABLE,
	/** Container or key nesting exceeded the parser limit. */
	NESTING_OVERFLOW,
	/** Syntax valid in another dialect (for example comments or trailing commas) disallowed by the active dialect. */
	UNSUPPORTED_SYNTAX
}
