package pl.skidam.jsonedit;

import pl.skidam.cstedit.ErrorKind;
import pl.skidam.cstedit.Utf8;
import pl.skidam.cstedit.Value;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Strict, lossless CST parser supporting RFC 8259 JSON, JSONC, and JSON5 under a {@link JsonDialect}.
 * Also supports minimal-dialect auto-detection via {@link #parseAuto(byte[])}.
 */
final class JsonParser {
	static final int MAX_DEPTH = 255;

	record Parsed(JsonCst.Doc doc, JsonDialect detectedDialect) {}

	private final byte[] input;
	private final JsonDialect dialect;
	private final boolean trackFeatures;

	private int pos;
	private int line = 1;
	private int col = 1;
	private int depth;

	// Tracked features for parseAuto() minimal dialect detection
	private boolean usedComments;
	private boolean usedTrailingCommas;
	private boolean usedSingleQuotes;
	private boolean usedUnquotedKeys;
	private boolean usedMultilineStrings;
	private boolean usedExtendedNumbers;
	private boolean usedJson5Whitespace;

	private JsonParser(byte[] input, JsonDialect dialect, boolean trackFeatures) {
		this.input = input;
		this.dialect = dialect;
		this.trackFeatures = trackFeatures;
	}

	static JsonCst.Doc parse(byte[] input, JsonDialect dialect) {
		return new JsonParser(input, dialect, false).parseDoc().doc();
	}

	static Parsed parseAuto(byte[] input) {
		return new JsonParser(input, JsonDialect.JSON5, true).parseDoc();
	}

	private Parsed parseDoc() {
		int badUtf8 = Utf8.firstInvalidOffset(input);
		if (badUtf8 >= 0) {
			throw failAtOffset(ErrorKind.INVALID_UTF8, "invalid UTF-8 byte sequence", badUtf8);
		}

		byte[] bom = JsonCst.EMPTY;
		if (input.length >= 3
				&& (input[0] & 0xFF) == 0xEF
				&& (input[1] & 0xFF) == 0xBB
				&& (input[2] & 0xFF) == 0xBF) {
			if (!dialect.json5Whitespace()) {
				throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "UTF-8 BOM is not allowed in strict JSON");
			}
			usedJson5Whitespace = true;
			bom = Arrays.copyOfRange(input, 0, 3);
			pos = 3;
			col = 2;
		}

		byte[] leading = readTrivia();
		if (pos >= input.length) {
			throw fail(ErrorKind.UNEXPECTED_TOKEN, "unexpected end of input; expected a JSON value");
		}
		JsonCst.Val root = parseValue();
		byte[] trailing = readTrivia();
		if (pos < input.length) {
			throw fail(ErrorKind.UNEXPECTED_TOKEN, "unexpected trailing content after root value");
		}

		JsonCst.Doc doc = new JsonCst.Doc(root);
		doc.bom = bom;
		doc.leadingTrivia = leading;
		doc.trailingTrivia = trailing;

		JsonDialect effective = trackFeatures
				? new JsonDialect(
						usedComments,
						usedTrailingCommas,
						usedSingleQuotes,
						usedUnquotedKeys,
						usedMultilineStrings,
						usedExtendedNumbers,
						usedJson5Whitespace,
						dialect.allowDuplicateKeys())
				: dialect;
		return new Parsed(doc, effective);
	}

	private JsonCst.Val parseValue() {
		if (pos >= input.length) {
			throw fail(ErrorKind.UNEXPECTED_TOKEN, "unexpected end of input; expected a value");
		}
		byte b = input[pos];
		return switch (b) {
			case '{' -> parseObject();
			case '[' -> parseArray();
			case '"' -> parseStringScalar();
			case '\'' -> {
				if (!dialect.singleQuotedStrings()) {
					throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "single-quoted strings are not allowed in this dialect");
				}
				usedSingleQuotes = true;
				yield parseStringScalar();
			}
			case 't' -> parseKeyword("true", Value.Bool.TRUE);
			case 'f' -> parseKeyword("false", Value.Bool.FALSE);
			case 'n' -> parseKeyword("null", Value.Null.INSTANCE);
			case 'I', 'N' -> {
				if (!dialect.extendedNumbers()) {
					throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "Infinity/NaN literals are not allowed in this dialect");
				}
				usedExtendedNumbers = true;
				yield parseExtendedSpecialNumber(false);
			}
			case '+', '-', '.', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9' -> parseNumber();
			default -> throw fail(ErrorKind.UNEXPECTED_TOKEN, "unexpected character: " + describeByte(b));
		};
	}

	private JsonCst.Obj parseObject() {
		if (depth >= MAX_DEPTH) {
			throw fail(ErrorKind.NESTING_OVERFLOW, "JSON container nesting exceeds " + MAX_DEPTH);
		}
		depth++;
		try {
			advanceAscii(); // '{'
			JsonCst.Obj obj = new JsonCst.Obj();
			Set<String> seenKeys = dialect.allowDuplicateKeys() ? null : new HashSet<>();

			while (true) {
				byte[] leading = readTrivia();
				if (pos >= input.length) {
					throw fail(ErrorKind.UNTERMINATED_CONTAINER, "unterminated object (missing '}')");
				}
				if (input[pos] == '}') {
					obj.innerTrivia = leading;
					advanceAscii();
					return obj;
				}

				int keyStart = pos;
				int keyLine = line;
				int keyCol = col;
				String key = parseObjectKey();
				byte[] rawKey = Arrays.copyOfRange(input, keyStart, pos);

				if (seenKeys != null && !seenKeys.add(key)) {
					throw new JsonParseFailure(
							ErrorKind.DUPLICATE_KEY, "duplicate object key: " + key, keyLine, keyCol, keyStart);
				}

				byte[] beforeColon = readTrivia();
				if (pos >= input.length || input[pos] != ':') {
					throw fail(ErrorKind.UNEXPECTED_TOKEN, "expected ':' after object key");
				}
				advanceAscii(); // ':'
				byte[] afterColon = readTrivia();
				JsonCst.Val val = parseValue();
				byte[] afterValue = readSameLineTrivia();
				byte[] afterValueRest = readTrivia();

				JsonCst.Member member = new JsonCst.Member(rawKey, key, val);
				member.leadingTrivia = leading;
				member.beforeColon = beforeColon;
				member.afterColon = afterColon;

				if (pos >= input.length) {
					throw fail(ErrorKind.UNTERMINATED_CONTAINER, "unterminated object (missing '}')");
				}
				if (input[pos] == ',') {
					member.afterValue = concatBytes(afterValue, afterValueRest);
					member.hasComma = true;
					int commaPos = pos;
					int commaLine = line;
					int commaCol = col;
					advanceAscii(); // ','
					member.afterComma = readSameLineTrivia();
					obj.members.add(member);

					// Check for trailing comma before '}'
					int savedPos = pos;
					int savedLine = line;
					int savedCol = col;
					byte[] peekTrivia = readTrivia();
					if (pos < input.length && input[pos] == '}') {
						if (!dialect.trailingCommas()) {
							throw new JsonParseFailure(
									ErrorKind.UNSUPPORTED_SYNTAX,
									"trailing comma is not allowed in this dialect",
									commaLine,
									commaCol,
									commaPos);
						}
						usedTrailingCommas = true;
						obj.innerTrivia = peekTrivia;
						advanceAscii(); // '}'
						return obj;
					}
					// Rewind so next iteration captures member.leadingTrivia cleanly
					pos = savedPos;
					line = savedLine;
					col = savedCol;
				} else if (input[pos] == '}') {
					member.afterValue = afterValue;
					obj.members.add(member);
					obj.innerTrivia = afterValueRest;
					advanceAscii(); // '}'
					return obj;
				} else {
					throw fail(ErrorKind.UNEXPECTED_TOKEN, "expected ',' or '}' after object member");
				}
			}
		} finally {
			depth--;
		}
	}

	private JsonCst.Arr parseArray() {
		if (depth >= MAX_DEPTH) {
			throw fail(ErrorKind.NESTING_OVERFLOW, "JSON container nesting exceeds " + MAX_DEPTH);
		}
		depth++;
		try {
			advanceAscii(); // '['
			JsonCst.Arr arr = new JsonCst.Arr();

			while (true) {
				byte[] leading = readTrivia();
				if (pos >= input.length) {
					throw fail(ErrorKind.UNTERMINATED_CONTAINER, "unterminated array (missing ']')");
				}
				if (input[pos] == ']') {
					arr.innerTrivia = leading;
					advanceAscii();
					return arr;
				}

				JsonCst.Val val = parseValue();
				byte[] afterValue = readSameLineTrivia();
				byte[] afterValueRest = readTrivia();

				JsonCst.Elem elem = new JsonCst.Elem(val);
				elem.leadingTrivia = leading;

				if (pos >= input.length) {
					throw fail(ErrorKind.UNTERMINATED_CONTAINER, "unterminated array (missing ']')");
				}
				if (input[pos] == ',') {
					elem.afterValue = concatBytes(afterValue, afterValueRest);
					elem.hasComma = true;
					int commaPos = pos;
					int commaLine = line;
					int commaCol = col;
					advanceAscii(); // ','
					elem.afterComma = readSameLineTrivia();
					arr.elements.add(elem);

					int savedPos = pos;
					int savedLine = line;
					int savedCol = col;
					byte[] peekTrivia = readTrivia();
					if (pos < input.length && input[pos] == ']') {
						if (!dialect.trailingCommas()) {
							throw new JsonParseFailure(
									ErrorKind.UNSUPPORTED_SYNTAX,
									"trailing comma is not allowed in this dialect",
									commaLine,
									commaCol,
									commaPos);
						}
						usedTrailingCommas = true;
						arr.innerTrivia = peekTrivia;
						advanceAscii(); // ']'
						return arr;
					}
					pos = savedPos;
					line = savedLine;
					col = savedCol;
				} else if (input[pos] == ']') {
					elem.afterValue = afterValue;
					arr.elements.add(elem);
					arr.innerTrivia = afterValueRest;
					advanceAscii(); // ']'
					return arr;
				} else {
					throw fail(ErrorKind.UNEXPECTED_TOKEN, "expected ',' or ']' after array element");
				}
			}
		} finally {
			depth--;
		}
	}

	private String parseObjectKey() {
		byte b = input[pos];
		if (b == '"') {
			return parseStringContent();
		}
		if (b == '\'') {
			if (!dialect.singleQuotedStrings()) {
				throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "single-quoted keys are not allowed in this dialect");
			}
			usedSingleQuotes = true;
			return parseStringContent();
		}
		if (!dialect.unquotedKeys()) {
			throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "unquoted object keys are not allowed in this dialect");
		}
		usedUnquotedKeys = true;
		return parseIdentifierKey();
	}

	private String parseIdentifierKey() {
		StringBuilder sb = new StringBuilder();
		boolean first = true;
		while (pos < input.length) {
			byte b = input[pos];
			if (b == '\\') {
				advanceAscii();
				if (pos >= input.length || input[pos] != 'u') {
					throw fail(ErrorKind.BAD_ESCAPE, "only \\uXXXX escapes are valid in unquoted identifier keys");
				}
				advanceAscii();
				int cp = readHex4();
				if (first ? !isIdentifierStart(cp) : !isIdentifierPart(cp)) {
					throw fail(ErrorKind.UNEXPECTED_TOKEN, "invalid escaped identifier character");
				}
				sb.appendCodePoint(cp);
				first = false;
				continue;
			}
			int cp = Utf8.decode(input, pos);
			boolean ok = first ? isIdentifierStart(cp) : isIdentifierPart(cp);
			if (!ok) break;
			advanceCodePoint();
			sb.appendCodePoint(cp);
			first = false;
		}
		if (sb.isEmpty()) {
			throw fail(ErrorKind.UNEXPECTED_TOKEN, "expected object key");
		}
		return sb.toString();
	}

	private JsonCst.Scalar parseStringScalar() {
		int start = pos;
		String decoded = parseStringContent();
		byte[] raw = Arrays.copyOfRange(input, start, pos);
		return new JsonCst.Scalar(raw, Value.str(decoded));
	}

	private String parseStringContent() {
		byte quote = input[pos];
		advanceAscii(); // opening quote
		StringBuilder sb = new StringBuilder();
		while (pos < input.length) {
			byte b = input[pos];
			if (b == quote) {
				advanceAscii();
				return sb.toString();
			}
			if (b == '\\') {
				advanceAscii();
				if (pos >= input.length) {
					throw fail(ErrorKind.UNTERMINATED_STRING, "unterminated escape sequence in string");
				}
				byte esc = input[pos];
				switch (esc) {
					case '"' -> {
						advanceAscii();
						sb.append('"');
					}
					case '\\' -> {
						advanceAscii();
						sb.append('\\');
					}
					case '/' -> {
						advanceAscii();
						sb.append('/');
					}
					case 'b' -> {
						advanceAscii();
						sb.append('\b');
					}
					case 'f' -> {
						advanceAscii();
						sb.append('\f');
					}
					case 'n' -> {
						advanceAscii();
						sb.append('\n');
					}
					case 'r' -> {
						advanceAscii();
						sb.append('\r');
					}
					case 't' -> {
						advanceAscii();
						sb.append('\t');
					}
					case 'u' -> {
						advanceAscii();
						int u = readHex4();
						if (Character.isHighSurrogate((char) u)
								&& pos + 1 < input.length
								&& input[pos] == '\\'
								&& input[pos + 1] == 'u') {
							int savedPos = pos;
							int savedLine = line;
							int savedCol = col;
							advanceAscii();
							advanceAscii();
							int low = readHex4();
							if (Character.isLowSurrogate((char) low)) {
								sb.appendCodePoint(Character.toCodePoint((char) u, (char) low));
							} else {
								pos = savedPos;
								line = savedLine;
								col = savedCol;
								sb.append((char) u);
							}
						} else {
							sb.append((char) u);
						}
					}
					case '\'' -> {
						if (!dialect.singleQuotedStrings()) {
							throw fail(ErrorKind.BAD_ESCAPE, "escaped single quote is not allowed in strict JSON");
						}
						usedSingleQuotes = true;
						advanceAscii();
						sb.append('\'');
					}
					case 'v' -> {
						if (!dialect.singleQuotedStrings() && !dialect.multilineStrings()) {
							throw fail(ErrorKind.BAD_ESCAPE, "\\v escape is only allowed in JSON5");
						}
						usedMultilineStrings = true;
						advanceAscii();
						sb.append('\u000B');
					}
					case '0' -> {
						if (!dialect.singleQuotedStrings() && !dialect.multilineStrings()) {
							throw fail(ErrorKind.BAD_ESCAPE, "\\0 escape is only allowed in JSON5");
						}
						advanceAscii();
						if (pos < input.length && input[pos] >= '0' && input[pos] <= '9') {
							throw fail(ErrorKind.BAD_ESCAPE, "\\0 cannot be followed by a digit");
						}
						usedMultilineStrings = true;
						sb.append('\0');
					}
					case 'x' -> {
						if (!dialect.singleQuotedStrings() && !dialect.multilineStrings()) {
							throw fail(ErrorKind.BAD_ESCAPE, "\\xXX escape is only allowed in JSON5");
						}
						usedMultilineStrings = true;
						advanceAscii();
						sb.append((char) readHex2());
					}
					case '\n' -> {
						if (!dialect.multilineStrings()) {
							throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "multiline string continuation is not allowed in this dialect");
						}
						usedMultilineStrings = true;
						advanceNewline();
					}
					case '\r' -> {
						if (!dialect.multilineStrings()) {
							throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "multiline string continuation is not allowed in this dialect");
						}
						usedMultilineStrings = true;
						advanceNewline();
					}
					default -> {
						int cp = Utf8.decode(input, pos);
						if ((cp == 0x2028 || cp == 0x2029) && dialect.multilineStrings()) {
							usedMultilineStrings = true;
							advanceCodePoint();
							line++;
							col = 1;
						} else if (dialect.multilineStrings() && (esc < '1' || esc > '9')) {
							// JSON5 allows escaping non-special characters (e.g. \a -> a)
							usedMultilineStrings = true;
							advanceCodePoint();
							sb.appendCodePoint(cp);
						} else {
							throw fail(ErrorKind.BAD_ESCAPE, "invalid escape sequence: \\" + (char) esc);
						}
					}
				}
				continue;
			}
			if (b == '\n' || b == '\r') {
				throw fail(ErrorKind.UNTERMINATED_STRING, "unescaped line break in string literal");
			}
			if (b >= 0 && b < 0x20) {
				throw fail(ErrorKind.CONTROL_CHARACTER, "unescaped control character in string literal");
			}
			int cp = Utf8.decode(input, pos);
			advanceCodePoint();
			sb.appendCodePoint(cp);
		}
		throw fail(ErrorKind.UNTERMINATED_STRING, "unterminated string literal");
	}

	private JsonCst.Scalar parseKeyword(String word, Value value) {
		int start = pos;
		for (int i = 0; i < word.length(); i++) {
			if (pos >= input.length || input[pos] != (byte) word.charAt(i)) {
				throw fail(ErrorKind.UNEXPECTED_TOKEN, "expected '" + word + "'");
			}
			advanceAscii();
		}
		return new JsonCst.Scalar(Arrays.copyOfRange(input, start, pos), value);
	}

	private JsonCst.Scalar parseExtendedSpecialNumber(boolean negative) {
		int start = negative ? pos - 1 : pos;
		if (matchesWord("Infinity")) {
			advanceN(8);
			byte[] raw = Arrays.copyOfRange(input, start, pos);
			String lit = new String(raw, StandardCharsets.UTF_8);
			return new JsonCst.Scalar(raw, Value.floating(negative ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY, lit));
		}
		if (matchesWord("NaN")) {
			advanceN(3);
			byte[] raw = Arrays.copyOfRange(input, start, pos);
			String lit = new String(raw, StandardCharsets.UTF_8);
			return new JsonCst.Scalar(raw, Value.floating(Double.NaN, lit));
		}
		throw fail(ErrorKind.INVALID_NUMBER, "invalid numeric literal");
	}

	private JsonCst.Scalar parseNumber() {
		int start = pos;
		int startLine = line;
		int startCol = col;
		boolean negative = false;
		if (input[pos] == '+') {
			if (!dialect.extendedNumbers()) {
				throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "leading '+' on numbers is not allowed in strict JSON");
			}
			usedExtendedNumbers = true;
			advanceAscii();
		} else if (input[pos] == '-') {
			negative = true;
			advanceAscii();
		}

		if (pos >= input.length) {
			throw new JsonParseFailure(ErrorKind.INVALID_NUMBER, "incomplete number", startLine, startCol, start);
		}

		// Signed Infinity / NaN in JSON5
		if (input[pos] == 'I' || input[pos] == 'N') {
			if (!dialect.extendedNumbers()) {
				throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "Infinity/NaN literals are not allowed in this dialect");
			}
			usedExtendedNumbers = true;
			if (matchesWord("Infinity")) {
				advanceN(8);
				byte[] raw = Arrays.copyOfRange(input, start, pos);
				String lit = new String(raw, StandardCharsets.UTF_8);
				return new JsonCst.Scalar(
						raw, Value.floating(negative ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY, lit));
			}
			if (matchesWord("NaN")) {
				advanceN(3);
				byte[] raw = Arrays.copyOfRange(input, start, pos);
				String lit = new String(raw, StandardCharsets.UTF_8);
				return new JsonCst.Scalar(raw, Value.floating(Double.NaN, lit));
			}
			throw new JsonParseFailure(ErrorKind.INVALID_NUMBER, "invalid numeric literal", startLine, startCol, start);
		}

		// Hexadecimal integer in JSON5 (0x... / 0X...)
		if (input[pos] == '0' && pos + 1 < input.length && (input[pos + 1] == 'x' || input[pos + 1] == 'X')) {
			if (!dialect.extendedNumbers()) {
				throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "hexadecimal numbers are not allowed in strict JSON");
			}
			usedExtendedNumbers = true;
			advanceAscii(); // '0'
			advanceAscii(); // 'x'
			int hexStart = pos;
			while (pos < input.length && Utf8.isHex(input[pos])) advanceAscii();
			if (pos == hexStart) {
				throw new JsonParseFailure(ErrorKind.INVALID_NUMBER, "expected hex digits after 0x", startLine, startCol, start);
			}
			byte[] raw = Arrays.copyOfRange(input, start, pos);
			String lit = new String(raw, StandardCharsets.UTF_8);
			String digits = new String(input, hexStart, pos - hexStart, StandardCharsets.UTF_8);
			try {
				long val = Long.parseLong(negative ? "-" + digits : digits, 16);
				return new JsonCst.Scalar(raw, Value.integer(val, lit));
			} catch (NumberFormatException e) {
				// Large hex literal beyond signed 64-bit: represent as IEEE 754 double
				double d = new java.math.BigInteger(negative ? "-" + digits : digits, 16).doubleValue();
				return new JsonCst.Scalar(raw, Value.floating(d, lit));
			}
		}

		boolean hasIntDigits = false;
		if (input[pos] == '0') {
			hasIntDigits = true;
			advanceAscii();
			if (pos < input.length && input[pos] >= '0' && input[pos] <= '9') {
				throw new JsonParseFailure(ErrorKind.INVALID_NUMBER, "leading zeros are not allowed in numbers", startLine, startCol, start);
			}
		} else if (input[pos] >= '1' && input[pos] <= '9') {
			hasIntDigits = true;
			while (pos < input.length && input[pos] >= '0' && input[pos] <= '9') advanceAscii();
		}

		boolean isFloat = false;
		if (pos < input.length && input[pos] == '.') {
			isFloat = true;
			if (!hasIntDigits) {
				if (!dialect.extendedNumbers()) {
					throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "leading decimal point is not allowed in strict JSON");
				}
				usedExtendedNumbers = true;
			}
			advanceAscii(); // '.'
			int fracStart = pos;
			while (pos < input.length && input[pos] >= '0' && input[pos] <= '9') advanceAscii();
			if (pos == fracStart) {
				if (!hasIntDigits || !dialect.extendedNumbers()) {
					throw new JsonParseFailure(
							ErrorKind.INVALID_NUMBER, "expected digits after decimal point", startLine, startCol, start);
				}
				usedExtendedNumbers = true;
			}
		} else if (!hasIntDigits) {
			throw new JsonParseFailure(ErrorKind.INVALID_NUMBER, "invalid number", startLine, startCol, start);
		}

		if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
			isFloat = true;
			advanceAscii();
			if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) advanceAscii();
			int expStart = pos;
			while (pos < input.length && input[pos] >= '0' && input[pos] <= '9') advanceAscii();
			if (pos == expStart) {
				throw new JsonParseFailure(ErrorKind.INVALID_NUMBER, "expected digits in exponent", startLine, startCol, start);
			}
		}

		byte[] raw = Arrays.copyOfRange(input, start, pos);
		String lit = new String(raw, StandardCharsets.UTF_8);
		if (!isFloat) {
			try {
				long val = Long.parseLong(lit);
				return new JsonCst.Scalar(raw, Value.integer(val, lit));
			} catch (NumberFormatException ignored) {
				// Fall through to double for integers outside signed 64-bit range
			}
		}
		try {
			double d = Double.parseDouble(lit);
			return new JsonCst.Scalar(raw, Value.floating(d, lit));
		} catch (NumberFormatException e) {
			throw new JsonParseFailure(ErrorKind.INVALID_NUMBER, "invalid number: " + lit, startLine, startCol, start);
		}
	}

	private byte[] readTrivia() {
		int start = pos;
		while (pos < input.length) {
			byte b = input[pos];
			if (b == ' ' || b == '\t') {
				advanceAscii();
			} else if (b == '\n' || b == '\r') {
				advanceNewline();
			} else if (b == '/') {
				if (!tryReadComment()) break;
			} else if (isJson5WhitespaceAt(pos)) {
				if (!dialect.json5Whitespace()) {
					throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "JSON5 whitespace is not allowed in strict JSON");
				}
				usedJson5Whitespace = true;
				int cp = Utf8.decode(input, pos);
				advanceCodePoint();
				if (cp == 0x2028 || cp == 0x2029) {
					line++;
					col = 1;
				}
			} else {
				break;
			}
		}
		return pos == start ? JsonCst.EMPTY : Arrays.copyOfRange(input, start, pos);
	}

	/**
	 * Reads horizontal whitespace and inline comments on the current line, stopping before any line
	 * break so that the following member/element owns its own leading newline and indentation.
	 */
	private byte[] readSameLineTrivia() {
		int start = pos;
		while (pos < input.length) {
			byte b = input[pos];
			if (b == ' ' || b == '\t') {
				advanceAscii();
			} else if (b == '/') {
				if (pos + 1 < input.length && input[pos + 1] == '/') {
					if (!dialect.comments()) {
						throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "comments are not allowed in this dialect");
					}
					usedComments = true;
					advanceAscii();
					advanceAscii();
					while (pos < input.length && input[pos] != '\n' && input[pos] != '\r') {
						int cp = Utf8.decode(input, pos);
						if (cp == 0x2028 || cp == 0x2029) break;
						advanceCodePoint();
					}
					break;
				} else if (pos + 1 < input.length && input[pos + 1] == '*') {
					if (!dialect.comments()) {
						throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "comments are not allowed in this dialect");
					}
					// Only attach single-line block comment to the current line
					if (blockCommentContainsNewline(pos)) break;
					usedComments = true;
					readBlockComment();
				} else {
					break;
				}
			} else {
				break;
			}
		}
		return pos == start ? JsonCst.EMPTY : Arrays.copyOfRange(input, start, pos);
	}

	private boolean tryReadComment() {
		if (pos + 1 >= input.length) return false;
		byte next = input[pos + 1];
		if (next == '/') {
			if (!dialect.comments()) {
				throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "comments are not allowed in this dialect");
			}
			usedComments = true;
			advanceAscii();
			advanceAscii();
			while (pos < input.length && input[pos] != '\n' && input[pos] != '\r') {
				int cp = Utf8.decode(input, pos);
				if (cp == 0x2028 || cp == 0x2029) break;
				advanceCodePoint();
			}
			return true;
		}
		if (next == '*') {
			if (!dialect.comments()) {
				throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "comments are not allowed in this dialect");
			}
			usedComments = true;
			readBlockComment();
			return true;
		}
		return false;
	}

	private void readBlockComment() {
		int startLine = line;
		int startCol = col;
		int startPos = pos;
		advanceAscii(); // '/'
		advanceAscii(); // '*'
		while (pos + 1 < input.length) {
			if (input[pos] == '*' && input[pos + 1] == '/') {
				advanceAscii();
				advanceAscii();
				return;
			}
			if (input[pos] == '\n' || input[pos] == '\r') {
				advanceNewline();
			} else {
				advanceCodePoint();
			}
		}
		throw new JsonParseFailure(
				ErrorKind.UNTERMINATED_CONTAINER, "unterminated block comment", startLine, startCol, startPos);
	}

	private boolean blockCommentContainsNewline(int start) {
		int p = start + 2;
		while (p + 1 < input.length) {
			if (input[p] == '*' && input[p + 1] == '/') return false;
			if (input[p] == '\n' || input[p] == '\r') return true;
			p++;
		}
		return true;
	}

	private boolean isJson5WhitespaceAt(int offset) {
		byte b = input[offset];
		if (b == 0x0B || b == 0x0C) return true;
		if (b >= 0) return false;
		int cp = Utf8.decode(input, offset);
		return cp == 0x00A0
				|| cp == 0xFEFF
				|| cp == 0x2028
				|| cp == 0x2029
				|| Character.getType(cp) == Character.SPACE_SEPARATOR;
	}

	private static boolean isIdentifierStart(int cp) {
		return cp == '$' || cp == '_' || Character.isLetter(cp);
	}

	private static boolean isIdentifierPart(int cp) {
		return isIdentifierStart(cp)
				|| Character.isDigit(cp)
				|| cp == 0x200C
				|| cp == 0x200D
				|| Character.getType(cp) == Character.NON_SPACING_MARK
				|| Character.getType(cp) == Character.COMBINING_SPACING_MARK
				|| Character.getType(cp) == Character.CONNECTOR_PUNCTUATION;
	}

	private int readHex4() {
		int val = 0;
		for (int i = 0; i < 4; i++) {
			if (pos >= input.length || !Utf8.isHex(input[pos])) {
				throw fail(ErrorKind.BAD_ESCAPE, "expected 4 hex digits in \\uXXXX escape");
			}
			val = (val << 4) | Utf8.hexValue(input[pos]);
			advanceAscii();
		}
		return val;
	}

	private int readHex2() {
		int val = 0;
		for (int i = 0; i < 2; i++) {
			if (pos >= input.length || !Utf8.isHex(input[pos])) {
				throw fail(ErrorKind.BAD_ESCAPE, "expected 2 hex digits in \\xXX escape");
			}
			val = (val << 4) | Utf8.hexValue(input[pos]);
			advanceAscii();
		}
		return val;
	}

	private boolean matchesWord(String word) {
		if (pos + word.length() > input.length) return false;
		for (int i = 0; i < word.length(); i++) {
			if (input[pos + i] != (byte) word.charAt(i)) return false;
		}
		return true;
	}

	private void advanceN(int count) {
		pos += count;
		col += count;
	}

	private void advanceAscii() {
		pos++;
		col++;
	}

	private void advanceNewline() {
		if (input[pos] == '\r' && pos + 1 < input.length && input[pos + 1] == '\n') {
			pos += 2;
		} else {
			pos++;
		}
		line++;
		col = 1;
	}

	private void advanceCodePoint() {
		int len = Utf8.sequenceLength(input[pos]);
		pos += len;
		col++;
	}

	private JsonParseFailure fail(ErrorKind kind, String message) {
		return new JsonParseFailure(kind, message, line, col, pos);
	}

	private JsonParseFailure failAtOffset(ErrorKind kind, String message, int targetOffset) {
		int l = 1;
		int c = 1;
		int i = 0;
		while (i < targetOffset && i < input.length) {
			byte b = input[i];
			if (b == '\n') {
				l++;
				c = 1;
				i++;
			} else if (b == '\r') {
				l++;
				c = 1;
				i += (i + 1 < targetOffset && input[i + 1] == '\n') ? 2 : 1;
			} else if (b >= 0) {
				c++;
				i++;
			} else {
				int len = Utf8.sequenceLength(b);
				if (len < 0 || i + len > targetOffset) break;
				c++;
				i += len;
			}
		}
		return new JsonParseFailure(kind, message, l, c, targetOffset);
	}

	private static byte[] concatBytes(byte[] a, byte[] b) {
		if (a.length == 0) return b;
		if (b.length == 0) return a;
		byte[] out = new byte[a.length + b.length];
		System.arraycopy(a, 0, out, 0, a.length);
		System.arraycopy(b, 0, out, a.length, b.length);
		return out;
	}

	private static String describeByte(byte b) {
		if (b >= 0x20 && b < 0x7F) return "'" + (char) b + "'";
		return String.format("0x%02X", b & 0xFF);
	}
}
