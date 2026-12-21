package pl.skidam.jsonedit;

/**
 * The syntax a JSON document may use, both when it is parsed and when it is edited.
 *
 * <p>{@link #STRICT}, {@link #JSONC}, and {@link #JSON5} cover the usual cases.
 * {@link JsonEdit#parse(byte[])} allows exactly the syntax it finds in a file.
 *
 * @param comments allow {@code //} line comments and {@code /* ... *\/} block comments
 * @param trailingCommas allow a trailing comma after the last object member or array element
 * @param singleQuotedStrings allow single-quoted ({@code '...'}) string and key literals
 * @param unquotedKeys allow ECMAScript / JSON5 unquoted identifier keys in objects
 * @param multilineStrings allow backslash line continuations inside strings
 * @param extendedNumbers allow hex integers, leading {@code +}, leading/trailing decimal dots, {@code Infinity}, and {@code NaN}
 * @param json5Whitespace allow JSON5 Unicode whitespace characters (VT, FF, NBSP, BOM, LS, PS, Zs)
 */
public record JsonDialect(
		boolean comments,
		boolean trailingCommas,
		boolean singleQuotedStrings,
		boolean unquotedKeys,
		boolean multilineStrings,
		boolean extendedNumbers,
		boolean json5Whitespace) {

	/** Plain JSON. */
	public static final JsonDialect STRICT =
			new JsonDialect(false, false, false, false, false, false, false);

	/** JSON with comments and trailing commas. */
	public static final JsonDialect JSONC =
			new JsonDialect(true, true, false, false, false, false, false);

	/** JSON5. */
	public static final JsonDialect JSON5 =
			new JsonDialect(true, true, true, true, true, true, true);

	boolean covers(JsonDialect other) {
		return (comments || !other.comments)
				&& (trailingCommas || !other.trailingCommas)
				&& (singleQuotedStrings || !other.singleQuotedStrings)
				&& (unquotedKeys || !other.unquotedKeys)
				&& (multilineStrings || !other.multilineStrings)
				&& (extendedNumbers || !other.extendedNumbers)
				&& (json5Whitespace || !other.json5Whitespace);
	}
}
