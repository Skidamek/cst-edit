package pl.skidam.iniedit;

import pl.skidam.cstedit.ErrorKind;
import pl.skidam.cstedit.internal.ParseFailure;
import pl.skidam.cstedit.internal.Utf8;
import pl.skidam.iniedit.IniCst.Doc;
import pl.skidam.iniedit.IniCst.Kind;
import pl.skidam.iniedit.IniCst.Line;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Strict line parser. Every line must be blank, a comment, a {@code [section]} header, or a
 * {@code key<separator>value} entry whose key is unique in its section, so files in richer formats
 * are refused instead of being misread.
 */
final class IniParser {
	private final String text;
	private final Doc doc;
	private final Map<String, Set<String>> sections = new HashMap<>();
	private final Set<String> rootKeys = new HashSet<>();
	private Set<String> keys = rootKeys;
	private Line previousEntry;
	private int lineNumber;

	private IniParser(String text, char separator) {
		this.text = text;
		this.doc = new Doc(separator);
	}

	/** Parses with whichever separator fits the whole file, preferring the one that usually comes first on a line. */
	static Doc parse(byte[] bytes) {
		String text = decode(bytes);
		int colonFirst = 0;
		for (String line : text.split("\\R")) {
			if (line.isBlank() || isComment(line.strip())) continue;
			int equals = line.indexOf('=');
			int colon = line.indexOf(':');
			if (colon >= 0 && (equals < 0 || colon < equals)) colonFirst++;
			else if (equals >= 0) colonFirst--;
		}
		char likely = colonFirst > 0 ? ':' : '=';
		try {
			return new IniParser(text, likely).parse();
		} catch (ParseFailure failure) {
			try {
				return new IniParser(text, likely == ':' ? '=' : ':').parse();
			} catch (ParseFailure ignored) {
				throw failure;
			}
		}
	}

	static Doc parse(byte[] bytes, char separator) {
		return new IniParser(decode(bytes), separator).parse();
	}

	private static String decode(byte[] bytes) {
		int invalid = Utf8.firstInvalidOffset(bytes);
		if (invalid < 0) return new String(bytes, StandardCharsets.UTF_8);
		String valid = new String(bytes, 0, invalid, StandardCharsets.UTF_8);
		int line = 1;
		int lineStart = 0;
		for (int[] end = endOfLine(valid, 0); end[1] > end[0]; end = endOfLine(valid, end[1])) {
			line++;
			lineStart = end[1];
		}
		int column = valid.codePointCount(lineStart, valid.length()) + 1;
		throw new ParseFailure(ErrorKind.INVALID_UTF8, "input is not valid UTF-8", line, column, invalid);
	}

	private Doc parse() {
		int pos = 0;
		if (text.startsWith("\uFEFF")) {
			doc.bom = "\uFEFF";
			pos = 1;
		}
		while (pos < text.length()) {
			lineNumber++;
			int[] end = endOfLine(text, pos);
			Line line = parseLine(pos, end[0]);
			line.ending = text.substring(end[0], end[1]);
			doc.lines.add(line);
			pos = end[1];
		}
		return doc;
	}

	/** Returns where the content and the ending of the line starting at {@code pos} stop. */
	private static int[] endOfLine(String text, int pos) {
		for (int i = pos; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\n') return new int[] {i, i + 1};
			if (c == '\r') return new int[] {i, i + 1 < text.length() && text.charAt(i + 1) == '\n' ? i + 2 : i + 1};
		}
		return new int[] {text.length(), text.length()};
	}

	private Line parseLine(int from, int to) {
		int start = skipSpace(from, to);
		int end = trimSpace(start, to);
		String content = text.substring(start, end);
		Line line = new Line(kindOf(content));
		line.lead = text.substring(from, start);
		line.tail = text.substring(end, to);
		switch (line.kind) {
			case BLANK -> {}
			case COMMENT -> line.name = content;
			case HEADER -> {
				line.name = content.substring(1, content.length() - 1);
				openSection(line.name, start);
			}
			case ENTRY -> parseEntry(line, start, end);
		}
		return line;
	}

	private void parseEntry(Line line, int start, int end) {
		if ("{}[".indexOf(text.charAt(start)) >= 0) {
			throw fail(ErrorKind.UNEXPECTED_TOKEN, "expected a key, a [section], or a comment", start);
		}
		int separator = text.indexOf(doc.separator, start);
		if (separator < 0 || separator >= end) {
			throw fail(ErrorKind.UNEXPECTED_TOKEN, "expected key" + doc.separator + "value, a [section], or a comment", start);
		}
		int keyEnd = trimSpace(start, separator);
		if (keyEnd == start) throw fail(ErrorKind.UNEXPECTED_TOKEN, "expected a key before '" + doc.separator + "'", start);
		int valueStart = skipSpace(separator + 1, end);
		line.name = text.substring(start, keyEnd);
		line.gap = text.substring(keyEnd, valueStart);
		line.value = text.substring(valueStart, end);
		if (valueStart == end) {
			// Spaces after a valueless separator belong to the gap, so a later value keeps them
			line.gap += line.tail;
			line.tail = "";
		}
		if (previousEntry != null && previousEntry.value.isEmpty() && line.lead.length() > previousEntry.lead.length()) {
			throw fail(ErrorKind.UNSUPPORTED_SYNTAX, "nested structure under '" + previousEntry.name + "'", start);
		}
		if (!keys.add(line.name)) throw fail(ErrorKind.DUPLICATE_KEY, "duplicate key: " + line.name, start);
		previousEntry = line;
	}

	private void openSection(String name, int start) {
		if (rootKeys.contains(name)) {
			throw fail(ErrorKind.DUPLICATE_KEY, "section has the same name as a key: " + name, start);
		}
		keys = sections.computeIfAbsent(name, ignored -> new HashSet<>());
		previousEntry = null;
	}

	private static Kind kindOf(String content) {
		if (content.isEmpty()) return Kind.BLANK;
		if (isComment(content)) return Kind.COMMENT;
		return isHeader(content) ? Kind.HEADER : Kind.ENTRY;
	}

	static boolean isComment(String content) {
		return content.startsWith("#") || content.startsWith(";") || content.startsWith("!") || content.startsWith("//");
	}

	/** Quotes, braces, and nested brackets mark a list literal rather than a section name. */
	private static boolean isHeader(String content) {
		return content.length() > 2 && content.startsWith("[") && content.indexOf(']') == content.length() - 1
				&& content.chars().noneMatch(c -> c == '"' || c == '\'' || c == '{') && content.indexOf('[', 1) < 0;
	}

	private int skipSpace(int from, int to) {
		while (from < to && isSpace(text.charAt(from))) from++;
		return from;
	}

	private int trimSpace(int from, int to) {
		while (to > from && isSpace(text.charAt(to - 1))) to--;
		return to;
	}

	private static boolean isSpace(char c) {
		return c == ' ' || c == '\t';
	}

	private ParseFailure fail(ErrorKind kind, String message, int pos) {
		int lineStart = pos;
		while (lineStart > 0 && text.charAt(lineStart - 1) != '\n' && text.charAt(lineStart - 1) != '\r') lineStart--;
		int column = text.codePointCount(lineStart, pos) + 1;
		int byteOffset = text.substring(0, pos).getBytes(StandardCharsets.UTF_8).length;
		return new ParseFailure(kind, message, lineNumber, column, byteOffset);
	}
}
