package pl.skidam.jsonedit;

import java.util.Locale;
import java.util.Objects;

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
 * @param allowDuplicateKeys allow duplicate keys in objects (last wins on read; CST preserves all)
 */
public record JsonDialect(
		boolean comments,
		boolean trailingCommas,
		boolean singleQuotedStrings,
		boolean unquotedKeys,
		boolean multilineStrings,
		boolean extendedNumbers,
		boolean json5Whitespace,
		boolean allowDuplicateKeys) {

	/** Strict RFC 8259 JSON. */
	public static final JsonDialect STRICT =
			new JsonDialect(false, false, false, false, false, false, false, false);

	/** JSON with Comments and trailing commas (JSONC). */
	public static final JsonDialect JSONC =
			new JsonDialect(true, true, false, false, false, false, false, false);

	/** Full JSON5 specification (strict on duplicate keys). */
	public static final JsonDialect JSON5 =
			new JsonDialect(true, true, true, true, true, true, true, false);

	/**
	 * Returns a default dialect for a filename or extension: {@code .json5} -> {@link #JSON5},
	 * {@code .jsonc} -> {@link #JSONC}, everything else -> {@link #STRICT}.
	 *
	 * @param pathOrExtension file path or extension
	 * @return matching preset dialect
	 */
	public static JsonDialect forExtension(String pathOrExtension) {
		Objects.requireNonNull(pathOrExtension, "pathOrExtension");
		String lower = pathOrExtension.toLowerCase(Locale.ROOT);
		if (lower.endsWith(".json5") || lower.equals("json5")) return JSON5;
		if (lower.endsWith(".jsonc") || lower.equals("jsonc")) return JSONC;
		return STRICT;
	}

	/**
	 * Returns a copy of this dialect with {@link #allowDuplicateKeys} set to {@code allow}.
	 *
	 * @param allow whether duplicate object keys are permitted
	 * @return updated dialect
	 */
	public JsonDialect withAllowDuplicateKeys(boolean allow) {
		return new JsonDialect(
				comments,
				trailingCommas,
				singleQuotedStrings,
				unquotedKeys,
				multilineStrings,
				extendedNumbers,
				json5Whitespace,
				allow);
	}
}
