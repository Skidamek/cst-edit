package pl.skidam.tomledit;

import pl.skidam.cstedit.*;
import pl.skidam.cstedit.internal.TemporalFormat;
import pl.skidam.cstedit.internal.Utf8;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Writes values as TOML that 1.0 parsers can read too.
 *
 * <p>Root entries go above any {@code [table]} header, numbers and dates are spelled the usual way, and
 * {@link Comments} can go above any key, section, or array table.
 */
final class TomlWriter {
	private static final int MAX_DEPTH = TomlParser.MAX_DEPTH;

	private final StringBuilder out = new StringBuilder();
	private final Comments comments;
	private final IdentityHashMap<Object, Boolean> active = new IdentityHashMap<>();
	private int sectionDepth;
	private int inlineDepth;
	private boolean hasOutput;
	/** Set after a headerless parent emits its comment, so the first nested header follows the comment without a blank line. */
	private boolean suppressSectionSeparator;

	private TomlWriter(Comments comments) {
		this.comments = comments;
	}

	static byte[] write(Value.Obj root, Comments comments) {
		return writeString(root, comments).getBytes(StandardCharsets.UTF_8);
	}

	static String writeString(Value.Obj root, Comments comments) {
		Objects.requireNonNull(root, "root");
		Objects.requireNonNull(comments, "comments");
		TomlWriter writer = new TomlWriter(comments);
		writer.writeDocument(root);
		String rendered = writer.out.toString();
		Utf8.validateUtf16(rendered);
		return rendered;
	}

	/** Formats a single value in inline TOML 1.0.0 form with strict UTF-8 / cycle / depth validation. */
	static String formatInline(Value value) {
		Objects.requireNonNull(value, "value");
		TomlWriter writer = new TomlWriter(Comments.NONE);
		writer.writeInlineValue(value);
		String rendered = writer.out.toString();
		Utf8.validateUtf16(rendered);
		return rendered;
	}

	/**
	 * Spells {@code value} for a place inside a document. A string keeps the kind of quotes of the string
	 * {@code like}, where they can hold it.
	 */
	static Cst.Val spell(Value value, Cst.Val like) {
		String spelled = null;
		if (value instanceof Value.Str text && like instanceof Cst.Scalar scalar && scalar.value instanceof Value.Str) {
			spelled = spellLike(text.value(), new String(scalar.token.bytes(), StandardCharsets.UTF_8));
		}
		if (spelled == null) spelled = formatInline(value);
		return TomlParser.parseValue(Utf8.encodeStrict(spelled));
	}

	private static String spellLike(String text, String like) {
		boolean literal = like.startsWith("'");
		if (!like.startsWith("\"\"\"") && !like.startsWith("'''")) {
			if (!literal) return formatBasicString(text);
			return canBeLiteral(text, false) ? "'" + text + "'" : null;
		}
		String quotes = like.substring(0, 3);
		String body = like.substring(3);
		String newline = body.startsWith("\r\n") ? "\r\n" : body.startsWith("\n") || text.startsWith("\n") || text.startsWith("\r\n") ? "\n" : "";
		if (literal) return canBeLiteral(text, true) ? quotes + newline + text + quotes : null;
		// Line breaks stay readable; everything else is escaped as in a one-line string
		StringBuilder out = new StringBuilder(quotes).append(newline);
		String[] lines = text.split("\n", -1);
		for (int i = 0; i < lines.length; i++) {
			if (i > 0) out.append('\n');
			String escaped = formatBasicString(lines[i]);
			out.append(escaped, 1, escaped.length() - 1);
		}
		return out.append(quotes).toString();
	}

	private static boolean canBeLiteral(String text, boolean multiline) {
		if (multiline ? text.contains("'''") || text.endsWith("'") : text.indexOf('\'') >= 0) return false;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			boolean lineBreak = c == '\n' || c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n';
			if (!(multiline && lineBreak) && (c < 0x20 && c != '\t' || c == 0x7F)) return false;
		}
		return true;
	}

	private void writeDocument(Value.Obj root) {
		String banner = comments.banner();
		if (banner != null && !banner.isEmpty()) {
			writeCommentBlock(banner);
			hasOutput = true;
		}
		active.put(root, Boolean.TRUE);
		try {
			writeTableBody(root, DocPath.root(), true);
		} finally {
			active.remove(root);
		}
	}

	private void writeTableBody(Value.Obj table, DocPath path, boolean isRoot) {
		List<Map.Entry<String, Value>> direct = new ArrayList<>();
		List<Map.Entry<String, Value>> sections = new ArrayList<>();

		for (Map.Entry<String, Value> entry : table.members().entrySet()) {
			Value val = entry.getValue();
			if (val instanceof Value.Obj || (val instanceof Value.Arr arr && Cst.isArrayOfTables(arr))) {
				sections.add(entry);
			} else {
				direct.add(entry);
			}
		}

		if (isRoot && hasOutput && !direct.isEmpty()) {
			out.append('\n');
		}
		for (Map.Entry<String, Value> entry : direct) {
			DocPath entryPath = path.appended(entry.getKey());
			comments.get(entryPath).ifPresent(this::writeCommentBlock);
			writeKey(entry.getKey());
			out.append(" = ");
			writeInlineValue(entry.getValue());
			out.append('\n');
			hasOutput = true;
		}

		for (Map.Entry<String, Value> entry : sections) {
			DocPath subPath = path.appended(entry.getKey());
			if (entry.getValue() instanceof Value.Obj sub) {
				writeSubTable(sub, subPath);
			} else {
				writeArrayOfTables((Value.Arr) entry.getValue(), subPath);
			}
		}
	}

	private void writeSubTable(Value.Obj table, DocPath path) {
		enterSection(table);
		try {
			boolean hasDirect = false;
			boolean hasNestedSection = false;
			for (Value val : table.members().values()) {
				if (val instanceof Value.Obj || (val instanceof Value.Arr arr && Cst.isArrayOfTables(arr))) {
					hasNestedSection = true;
				} else {
					hasDirect = true;
				}
			}
			boolean hasComment = comments.get(path).isPresent();
			// A header exists to open entries: skip the redundant one (e.g. [modpack.General] when [modpack.General.main] follows) and let a section comment ride above the first nested header.
			boolean emitHeader = hasDirect || !hasNestedSection;
			if (emitHeader) {
				beginSection();
				comments.get(path).ifPresent(this::writeCommentBlock);
				out.append('[');
				writeDottedKey(path);
				out.append("]\n");
				hasOutput = true;
			} else if (hasComment) {
				beginSection();
				comments.get(path).ifPresent(this::writeCommentBlock);
				hasOutput = true;
				suppressSectionSeparator = true;
			}
			writeTableBody(table, path, false);
		} finally {
			leaveSection(table);
		}
	}

	/** Starts a section, separated from earlier output by a blank line unless a headerless parent just wrote its comment. */
	private void beginSection() {
		if (hasOutput && !suppressSectionSeparator) out.append('\n');
		suppressSectionSeparator = false;
	}

	private void writeArrayOfTables(Value.Arr array, DocPath path) {
		enterSection(array);
		try {
			for (int i = 0; i < array.size(); i++) {
				Value.Obj elem = (Value.Obj) array.get(i);
				enterCycleOnly(elem);
				try {
					beginSection();
					if (i == 0) {
						comments.get(path).ifPresent(this::writeCommentBlock);
					}
					DocPath elemPath = path.appended(i);
					comments.get(elemPath).ifPresent(this::writeCommentBlock);
					out.append("[[");
					writeDottedKey(path);
					out.append("]]\n");
					hasOutput = true;
					writeTableBody(elem, elemPath, false);
				} finally {
					leaveCycleOnly(elem);
				}
			}
		} finally {
			leaveSection(array);
		}
	}

	private void writeInlineValue(Value value) {
		if (value instanceof Value.Str s) {
			writeString(s.value());
		} else if (value instanceof Value.Int i) {
			out.append(i.value());
		} else if (value instanceof Value.Float f) {
			out.append(Value.Float.format(f.value()));
		} else if (value instanceof Value.Bool b) {
			out.append(b.value() ? "true" : "false");
		} else if (value instanceof Value.OffsetDateTimeVal dt) {
			out.append(TemporalFormat.formatOffsetDateTime(dt.value()));
		} else if (value instanceof Value.LocalDateTimeVal dt) {
			out.append(TemporalFormat.formatLocalDateTime(dt.value()));
		} else if (value instanceof Value.LocalDateVal d) {
			out.append(TemporalFormat.formatLocalDate(d.value()));
		} else if (value instanceof Value.LocalTimeVal t) {
			out.append(TemporalFormat.formatLocalTime(t.value()));
		} else if (value instanceof Value.Arr arr) {
			enterInline(arr);
			try {
				out.append('[');
				for (int i = 0; i < arr.size(); i++) {
					if (i > 0) out.append(", ");
					writeInlineValue(arr.get(i));
				}
				out.append(']');
			} finally {
				leaveInline(arr);
			}
		} else if (value instanceof Value.Obj tbl) {
			enterInline(tbl);
			try {
				if (tbl.isEmpty()) {
					out.append("{}");
					return;
				}
				out.append("{ ");
				boolean first = true;
				for (Map.Entry<String, Value> entry : tbl.members().entrySet()) {
					if (!first) out.append(", ");
					first = false;
					writeKey(entry.getKey());
					out.append(" = ");
					writeInlineValue(entry.getValue());
				}
				out.append(" }");
			} finally {
				leaveInline(tbl);
			}
		}
	}

	private void writeDottedKey(DocPath path) {
		boolean first = true;
		for (DocPath.Segment seg : path.segments()) {
			if (seg instanceof DocPath.Segment.Key key) {
				if (!first) out.append('.');
				first = false;
				writeKey(key.name());
			}
		}
	}

	static String formatKey(String key) {
		if (!key.isEmpty() && isBareKey(key)) return key;
		return formatBasicString(key);
	}

	private void writeKey(String key) {
		out.append(formatKey(key));
	}

	static String formatString(String s) {
		if (preferLiteralString(s)) {
			return "'" + s + "'";
		}
		return formatBasicString(s);
	}

	private void writeString(String s) {
		out.append(formatString(s));
	}

	/** Uses single quotes for text that is easier to read without escapes, such as globs and Windows paths. */
	private static boolean preferLiteralString(String s) {
		return (s.indexOf('\\') >= 0 || s.indexOf('"') >= 0) && canBeLiteral(s, false);
	}

	static String formatBasicString(String s) {
		StringBuilder sb = new StringBuilder(s.length() + 2);
		sb.append('"');
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\b' -> sb.append("\\b");
				case '\t' -> sb.append("\\t");
				case '\n' -> sb.append("\\n");
				case '\f' -> sb.append("\\f");
				case '\r' -> sb.append("\\r");
				default -> {
					if (c < 0x20 || c == 0x7F) {
						sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
					} else {
						sb.append(c);
					}
				}
			}
		}
		sb.append('"');
		return sb.toString();
	}

	private static boolean isBareKey(String key) {
		for (int i = 0; i < key.length(); i++) {
			if (!TomlLexer.isBareKeyByte(key.charAt(i))) return false;
		}
		return true;
	}

	private void writeCommentBlock(String comment) {
		String[] lines = comment.split("\r\n|\n|\r", -1);
		for (String line : lines) {
			String clean = sanitizeCommentLine(line);
			if (clean.isEmpty()) out.append("#\n");
			else out.append("# ").append(clean).append('\n');
		}
	}

	/** Strips illegal TOML comment control characters (keeps tab and printable Unicode). */
	static String sanitizeCommentLine(String line) {
		StringBuilder sb = null;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (TomlLexer.isIllegalControlChar(c)) {
				if (sb == null) {
					sb = new StringBuilder(line.length());
					sb.append(line, 0, i);
				}
			} else if (sb != null) {
				sb.append(c);
			}
		}
		return sb == null ? line : sb.toString();
	}

	private void enterSection(Object container) {
		if (sectionDepth >= MAX_DEPTH) {
			throw new EditException("TOML key nesting exceeds " + MAX_DEPTH);
		}
		enterCycleOnly(container);
		sectionDepth++;
	}

	private void leaveSection(Object container) {
		sectionDepth--;
		leaveCycleOnly(container);
	}

	private void enterInline(Object container) {
		if (inlineDepth >= MAX_DEPTH) {
			throw new EditException("TOML container nesting exceeds " + MAX_DEPTH);
		}
		enterCycleOnly(container);
		inlineDepth++;
	}

	private void leaveInline(Object container) {
		inlineDepth--;
		leaveCycleOnly(container);
	}

	private void enterCycleOnly(Object container) {
		if (active.put(container, Boolean.TRUE) != null) {
			throw new EditException("cyclic Value cannot be serialized");
		}
	}

	private void leaveCycleOnly(Object container) {
		active.remove(container);
	}
}
