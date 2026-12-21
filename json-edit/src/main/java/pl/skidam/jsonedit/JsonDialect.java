package pl.skidam.jsonedit;

/**
 * Capability profile governing which JSON / JSONC / JSON5 syntax features a parser accepts and a
 * lossless editor may emit.
 *
 * <p>Standard presets are {@link #STRICT} (RFC 8259), {@link #JSONC} (comments and trailing commas),
 * and {@link #JSON5} (full JSON5 specification). {@link JsonEdit#parseAuto(byte[])} detects the
 * minimal dialect required by an input document so strict JSON stays strict and JSONC/JSON5 files
 * retain their native syntax.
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

	/** Strict RFC 8259 JSON. */
	public static final JsonDialect STRICT =
			new JsonDialect(false, false, false, false, false, false, false);

	/** JSON with Comments and trailing commas (JSONC). */
	public static final JsonDialect JSONC =
			new JsonDialect(true, true, false, false, false, false, false);

	/** Full JSON5 specification. */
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
