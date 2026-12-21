package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;
import pl.skidam.cstedit.internal.Utf8;
import pl.skidam.cstedit.internal.ValueTrees;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

/**
 * Spells values and keys, and writes whole new files.
 *
 * <p>Guarantees that emitted syntax never exceeds the active {@link JsonDialect}.
 */
final class JsonFormatter {
	private JsonFormatter() {}

	static void validateSupported(Value value, JsonDialect dialect) {
		ValueTrees.validateAcyclicAndDepth(value, ValueTrees.DEFAULT_MAX_DEPTH, true);
		checkTypes(value, dialect);
	}

	private static void checkTypes(Value value, JsonDialect dialect) {
		if (value instanceof Value.Obj obj) {
			for (Map.Entry<String, Value> e : obj.members().entrySet()) {
				Utf8.validateUtf16(e.getKey());
				checkTypes(e.getValue(), dialect);
			}
		} else if (value instanceof Value.Arr arr) {
			for (Value elem : arr.elements()) {
				checkTypes(elem, dialect);
			}
		} else if (value instanceof Value.Str s) {
			Utf8.validateUtf16(s.value());
		} else if (value instanceof Value.Float f) {
			double d = f.value();
			if ((Double.isNaN(d) || Double.isInfinite(d)) && !dialect.extendedNumbers()) {
				throw new EditException("JSON dialect does not support non-finite float: " + d);
			}
		} else if (value instanceof Value.OffsetDateTimeVal
				|| value instanceof Value.LocalDateTimeVal
				|| value instanceof Value.LocalDateVal
				|| value instanceof Value.LocalTimeVal) {
			throw new EditException("JSON does not support temporal values: " + value.getClass().getSimpleName());
		}
	}

	static byte[] formatKey(String key, JsonStyle style, JsonDialect dialect) {
		Utf8.validateUtf16(key);
		if (style.preferUnquotedKeys && dialect.unquotedKeys() && isSafeUnquotedKey(key)) {
			return key.getBytes(StandardCharsets.UTF_8);
		}
		char quote = (dialect.singleQuotedStrings() && style.quoteChar == '\'') ? '\'' : '"';
		return formatString(key, quote).getBytes(StandardCharsets.UTF_8);
	}

	static String formatString(String value, char quote) {
		Utf8.validateUtf16(value);
		StringBuilder sb = new StringBuilder(value.length() + 2);
		sb.append(quote);
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c == quote) {
				sb.append('\\').append(quote);
			} else {
				switch (c) {
					case '\\' -> sb.append("\\\\");
					case '\b' -> sb.append("\\b");
					case '\f' -> sb.append("\\f");
					case '\n' -> sb.append("\\n");
					case '\r' -> sb.append("\\r");
					case '\t' -> sb.append("\\t");
					default -> {
						if (c < 0x20) {
							sb.append(String.format("\\u%04x", (int) c));
						} else {
							sb.append(c);
						}
					}
				}
			}
		}
		sb.append(quote);
		return sb.toString();
	}

	static JsonCst.Scalar string(Value.Str value, char quote) {
		return new JsonCst.Scalar(formatString(value.value(), quote).getBytes(StandardCharsets.UTF_8), value);
	}

	static JsonCst.Val toCstVal(Value value, JsonStyle style, JsonDialect dialect, int depth, Comments comments, DocPath path) {
		if (value instanceof Value.Str s) {
			char quote = (dialect.singleQuotedStrings() && style.quoteChar == '\'') ? '\'' : '"';
			return string(s, quote);
		}
		if (value instanceof Value.Int i) {
			return new JsonCst.Scalar(Long.toString(i.value()).getBytes(StandardCharsets.UTF_8), i);
		}
		if (value instanceof Value.Float f) {
			double d = f.value();
			String lit;
			if (Double.isNaN(d)) {
				if (!dialect.extendedNumbers()) throw new EditException("JSON dialect does not support NaN");
				lit = "NaN";
			} else if (Double.isInfinite(d)) {
				if (!dialect.extendedNumbers()) throw new EditException("JSON dialect does not support Infinity");
				lit = d > 0 ? "Infinity" : "-Infinity";
			} else {
				lit = Double.toString(d);
			}
			return new JsonCst.Scalar(lit.getBytes(StandardCharsets.UTF_8), f);
		}
		if (value instanceof Value.Bool b) {
			return new JsonCst.Scalar((b.value() ? "true" : "false").getBytes(StandardCharsets.UTF_8), b);
		}
		if (value instanceof Value.Null n) {
			return new JsonCst.Scalar("null".getBytes(StandardCharsets.UTF_8), n);
		}
		if (value instanceof Value.Obj obj) {
			JsonCst.Obj cstObj = new JsonCst.Obj();
			if (obj.isEmpty()) return cstObj;
			String childIndent = style.compact ? "" : style.indentUnit.repeat(depth + 1);
			String closeIndent = style.compact ? "" : style.indentUnit.repeat(depth);
			int count = obj.size();
			int idx = 0;
			for (Map.Entry<String, Value> entry : obj.members().entrySet()) {
				String key = entry.getKey();
				DocPath childPath = path == null ? null : path.appended(key);
				String comment = (comments != null && childPath != null && dialect.comments())
						? comments.get(childPath).orElse(null)
						: null;
				JsonCst.Val childVal = toCstVal(entry.getValue(), style, dialect, depth + 1, comments, childPath);
				JsonCst.Member member = new JsonCst.Member(formatKey(key, style, dialect), key, childVal);
				if (style.compact) {
					member.leadingTrivia = JsonCst.EMPTY;
					member.afterColon = JsonCst.EMPTY;
				} else {
					StringBuilder lead = new StringBuilder();
					lead.append(style.newline);
					if (comment != null) {
						appendCommentLines(lead, comment, childIndent, style.newline);
					}
					lead.append(childIndent);
					member.leadingTrivia = lead.toString().getBytes(StandardCharsets.UTF_8);
					member.afterColon = style.colonAfter.getBytes(StandardCharsets.UTF_8);
				}
				boolean last = (++idx == count);
				member.hasComma = !last || (style.preferTrailingComma && dialect.trailingCommas() && !style.compact);
				cstObj.members.add(member);
			}
			if (!style.compact) {
				cstObj.innerTrivia = (style.newline + closeIndent).getBytes(StandardCharsets.UTF_8);
			}
			return cstObj;
		}
		if (value instanceof Value.Arr arr) {
			JsonCst.Arr cstArr = new JsonCst.Arr();
			if (arr.isEmpty()) return cstArr;
			boolean inlineScalars = !style.compact && isShortScalarArray(arr);
			String childIndent = (style.compact || inlineScalars) ? "" : style.indentUnit.repeat(depth + 1);
			String closeIndent = (style.compact || inlineScalars) ? "" : style.indentUnit.repeat(depth);
			int count = arr.size();
			for (int i = 0; i < count; i++) {
				DocPath elemPath = path == null ? null : path.appended(i);
				JsonCst.Val elemVal = toCstVal(arr.get(i), style, dialect, depth + 1, comments, elemPath);
				JsonCst.Elem elem = new JsonCst.Elem(elemVal);
				if (style.compact || inlineScalars) {
					elem.leadingTrivia = JsonCst.EMPTY;
				} else {
					elem.leadingTrivia = (style.newline + childIndent).getBytes(StandardCharsets.UTF_8);
				}
				boolean last = (i == count - 1);
				elem.hasComma = !last || (style.preferTrailingComma && dialect.trailingCommas() && !style.compact && !inlineScalars);
				if (!last && inlineScalars) {
					elem.afterComma = style.commaAfter.getBytes(StandardCharsets.UTF_8);
				}
				cstArr.elements.add(elem);
			}
			if (!style.compact && !inlineScalars) {
				cstArr.innerTrivia = (style.newline + closeIndent).getBytes(StandardCharsets.UTF_8);
			}
			return cstArr;
		}
		throw new EditException("JSON does not support value type: " + value.getClass().getSimpleName());
	}

	static byte[] write(Value.Obj root, Comments comments, JsonDialect dialect) {
		Objects.requireNonNull(root, "root");
		Objects.requireNonNull(comments, "comments");
		Objects.requireNonNull(dialect, "dialect");
		validateSupported(root, dialect);

		JsonStyle style = JsonStyle.defaults(dialect);
		JsonCst.Val rootVal = toCstVal(root, style, dialect, 0, comments, DocPath.root());
		JsonCst.Doc doc = new JsonCst.Doc(rootVal);
		if (dialect.comments() && comments.banner() != null && !comments.banner().isEmpty()) {
			StringBuilder lead = new StringBuilder();
			appendCommentLines(lead, comments.banner(), "", style.newline);
			doc.leadingTrivia = lead.toString().getBytes(StandardCharsets.UTF_8);
		}
		doc.trailingTrivia = style.newline.getBytes(StandardCharsets.UTF_8);
		return JsonCst.render(doc);
	}

	static void appendCommentLines(StringBuilder sb, String comment, String indent, String newline) {
		Utf8.validateUtf16(comment);
		String[] lines = comment.split("\\R", -1);
		for (String line : lines) {
			sb.append(indent).append("//");
			if (!line.isEmpty()) sb.append(' ').append(line);
			sb.append(newline);
		}
	}

	private static boolean isShortScalarArray(Value.Arr arr) {
		if (arr.size() > 6) return false;
		int approxLen = 0;
		for (Value v : arr.elements()) {
			if (v instanceof Value.Obj || v instanceof Value.Arr) return false;
			approxLen += v.toString().length() + 4;
			if (approxLen > 60) return false;
		}
		return true;
	}

	private static boolean isSafeUnquotedKey(String key) {
		if (key.isEmpty()) return false;
		for (int i = 0; i < key.length(); i++) {
			char c = key.charAt(i);
			boolean ok = i == 0
					? (c == '$' || c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))
					: (c == '$' || c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'));
			if (!ok) return false;
		}
		return true;
	}
}
