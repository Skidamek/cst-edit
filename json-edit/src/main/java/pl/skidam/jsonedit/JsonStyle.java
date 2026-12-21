package pl.skidam.jsonedit;

import java.nio.charset.StandardCharsets;

/**
 * Formatting style learned from an existing parsed {@link JsonCst.Doc} so newly inserted keys,
 * values, commas, and comments blend seamlessly with the file's conventions without leaving its
 * active {@link JsonDialect}.
 */
final class JsonStyle {
	final String newline;
	final String indentUnit;
	final boolean compact;
	final String colonAfter;
	final String commaAfter;
	final char quoteChar;
	final boolean preferUnquotedKeys;
	final boolean preferTrailingComma;

	JsonStyle(
			String newline,
			String indentUnit,
			boolean compact,
			String colonAfter,
			String commaAfter,
			char quoteChar,
			boolean preferUnquotedKeys,
			boolean preferTrailingComma) {
		this.newline = newline;
		this.indentUnit = indentUnit;
		this.compact = compact;
		this.colonAfter = colonAfter;
		this.commaAfter = commaAfter;
		this.quoteChar = quoteChar;
		this.preferUnquotedKeys = preferUnquotedKeys;
		this.preferTrailingComma = preferTrailingComma;
	}

	static JsonStyle defaults(JsonDialect dialect) {
		return new JsonStyle("\n", "  ", false, " ", " ", '"', false, false);
	}

	static JsonStyle detect(JsonCst.Doc doc, JsonDialect dialect) {
		Collector c = new Collector();
		c.scanTrivia(doc.leadingTrivia);
		c.scanVal(doc.root, 0);
		c.scanTrivia(doc.trailingTrivia);

		String nl = c.crlfCount > c.lfOnlyCount ? "\r\n" : "\n";
		String indent = c.firstIndent != null ? c.firstIndent : "  ";
		boolean plainList = doc.root instanceof JsonCst.Arr && c.colonSpace + c.colonNoSpace == 0;
		boolean compact = c.multilineContainers == 0
				&& (plainList ? c.commaSpace == 0 : c.singleLineContainers > 0 && c.colonNoSpace > c.colonSpace);
		String colonAfter = compact ? "" : (c.colonNoSpace > c.colonSpace ? "" : " ");
		String commaAfter = compact || c.commaNoSpace > c.commaSpace ? "" : " ";
		char quote = (dialect.singleQuotedStrings() && c.singleQuotes > c.doubleQuotes) ? '\'' : '"';
		boolean unquotedKeys = dialect.unquotedKeys() && c.unquotedKeys > c.quotedKeys;
		boolean trailingComma = dialect.trailingCommas() && c.trailingCommas > 0 && c.trailingCommas >= c.nonTrailingContainers;
		return new JsonStyle(nl, indent, compact, colonAfter, commaAfter, quote, unquotedKeys, trailingComma);
	}

	private static final class Collector {
		int crlfCount;
		int lfOnlyCount;
		String firstIndent;
		int multilineContainers;
		int singleLineContainers;
		int colonSpace;
		int colonNoSpace;
		int commaSpace;
		int commaNoSpace;
		int doubleQuotes;
		int singleQuotes;
		int quotedKeys;
		int unquotedKeys;
		int trailingCommas;
		int nonTrailingContainers;

		void scanTrivia(byte[] trivia) {
			if (trivia == null) return;
			for (int i = 0; i < trivia.length; i++) {
				if (trivia[i] == '\r' && i + 1 < trivia.length && trivia[i + 1] == '\n') {
					crlfCount++;
					i++;
				} else if (trivia[i] == '\n') {
					lfOnlyCount++;
				}
			}
		}

		void countComma(byte[] afterComma) {
			if (afterComma.length == 0) commaNoSpace++;
			else commaSpace++;
		}

		void scanVal(JsonCst.Val val, int depth) {
			if (val instanceof JsonCst.Scalar s) {
				if (s.raw.length > 0) {
					if (s.raw[0] == '"') doubleQuotes++;
					else if (s.raw[0] == '\'') singleQuotes++;
				}
			} else if (val instanceof JsonCst.Obj o) {
				if (!o.members.isEmpty()) {
					boolean multiline = hasNewline(o.members.get(0).leadingTrivia) || hasNewline(o.innerTrivia);
					if (multiline) multilineContainers++;
					else singleLineContainers++;

					JsonCst.Member last = o.members.get(o.members.size() - 1);
					if (last.hasComma) trailingCommas++;
					else nonTrailingContainers++;

					if (depth == 0 && firstIndent == null) {
						String ind = extractLastLineIndent(o.members.get(0).leadingTrivia);
						if (!ind.isEmpty()) firstIndent = ind;
					}
					for (JsonCst.Member m : o.members) {
						if (!multiline && m != last) countComma(m.afterComma);
						scanTrivia(m.leadingTrivia);
						scanTrivia(m.beforeColon);
						scanTrivia(m.afterColon);
						if (m.afterColon.length == 0) colonNoSpace++;
						else colonSpace++;
						if (m.rawKey.length > 0) {
							if (m.rawKey[0] == '"') {
								quotedKeys++;
								doubleQuotes++;
							} else if (m.rawKey[0] == '\'') {
								quotedKeys++;
								singleQuotes++;
							} else {
								unquotedKeys++;
							}
						}
						scanVal(m.value, depth + 1);
						scanTrivia(m.afterValue);
						scanTrivia(m.afterComma);
					}
				}
				scanTrivia(o.innerTrivia);
			} else if (val instanceof JsonCst.Arr a) {
				if (!a.elements.isEmpty()) {
					boolean multiline = hasNewline(a.elements.get(0).leadingTrivia) || hasNewline(a.innerTrivia);
					if (multiline) multilineContainers++;
					else singleLineContainers++;

					JsonCst.Elem last = a.elements.get(a.elements.size() - 1);
					if (last.hasComma) trailingCommas++;
					else nonTrailingContainers++;

					if (depth == 0 && firstIndent == null) {
						String ind = extractLastLineIndent(a.elements.get(0).leadingTrivia);
						if (!ind.isEmpty()) firstIndent = ind;
					}
					for (JsonCst.Elem e : a.elements) {
						if (!multiline && e != last) countComma(e.afterComma);
						scanTrivia(e.leadingTrivia);
						scanVal(e.value, depth + 1);
						scanTrivia(e.afterValue);
						scanTrivia(e.afterComma);
					}
				}
				scanTrivia(a.innerTrivia);
			}
		}
	}

	static boolean hasNewline(byte[] bytes) {
		if (bytes == null) return false;
		for (byte b : bytes) {
			if (b == '\n' || b == '\r') return true;
		}
		return false;
	}

	static String extractLastLineIndent(byte[] trivia) {
		if (trivia == null || trivia.length == 0) return "";
		int lastNl = -1;
		for (int i = trivia.length - 1; i >= 0; i--) {
			if (trivia[i] == '\n' || trivia[i] == '\r') {
				lastNl = i;
				break;
			}
		}
		if (lastNl < 0) return "";
		int start = lastNl + 1;
		for (int i = start; i < trivia.length; i++) {
			if (trivia[i] != ' ' && trivia[i] != '\t') return "";
		}
		return new String(trivia, start, trivia.length - start, StandardCharsets.UTF_8);
	}
}
