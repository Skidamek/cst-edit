package pl.skidam.iniedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.CstDocument;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;
import pl.skidam.cstedit.ValueTrees;
import pl.skidam.iniedit.IniCst.Doc;
import pl.skidam.iniedit.IniCst.Kind;
import pl.skidam.iniedit.IniCst.Line;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Parsed INI, {@code .properties}, or key-value line document.
 *
 * <p>Entries above the first {@code [section]} are root members, and every section is an object of
 * its entries. Values are plain text without surrounding spaces, so they always read as
 * {@link Value.Str}; writing a number or boolean stores its text. Arrays and nested sections do not
 * exist in this format and are rejected. Not thread-safe.
 */
public final class IniDocument extends CstDocument<Doc> {
	IniDocument(Doc cst, byte[] text) {
		super(cst, text);
	}

	/**
	 * Creates a new empty document.
	 *
	 * @param separator {@code '='} or {@code ':'}
	 * @return empty {@link IniDocument}
	 */
	public static IniDocument empty(char separator) {
		checkSeparator(separator);
		return new IniDocument(new Doc(separator), new byte[0]);
	}

	static void checkSeparator(char separator) {
		if (separator != '=' && separator != ':') throw new IllegalArgumentException("separator must be '=' or ':'");
	}

	/**
	 * Returns the character between keys and values.
	 *
	 * @return {@code '='} or {@code ':'}
	 */
	public char separator() {
		return cst().separator;
	}

	@Override
	public boolean has(DocPath path) {
		return Objects.requireNonNull(path, "path").isRoot() || find(path) >= 0;
	}

	@Override
	public String source(DocPath path) {
		Line line = require(path);
		if (line.kind != Kind.ENTRY) throw new EditException("a section has no single-value text: " + path, path);
		return line.value;
	}

	@Override
	public Optional<String> attachedComment(DocPath path) {
		int index = find(Objects.requireNonNull(path, "path"));
		if (index < 0) return Optional.empty();
		List<String> lines = new ArrayList<>();
		for (int i = commentStart(index); i < index; i++) lines.add(commentText(cst().lines.get(i).name));
		return lines.isEmpty() ? Optional.empty() : Optional.of(String.join("\n", lines));
	}

	@Override
	protected Doc parse(byte[] bytes) {
		return IniParser.parse(bytes, separator());
	}

	@Override
	protected byte[] render(Doc doc) {
		return IniCst.render(doc);
	}

	@Override
	protected Value toValue(Doc doc) {
		return IniCst.toValue(doc);
	}

	@Override
	protected Value valueAt(DocPath path) {
		return tree().get(path);
	}

	@Override
	protected void checkValue(Value value) {
		ValueTrees.validateAcyclicAndDepth(value, 1, true);
		if (value instanceof Value.Obj members) members.members().values().forEach(IniDocument::checkMember);
		else textOf(value);
	}

	private static void checkMember(Value value) {
		if (value instanceof Value.Obj section) section.members().values().forEach(IniDocument::textOf);
		else textOf(value);
	}

	private static String textOf(Value value) {
		if (value instanceof Value.Str text) return text.value();
		if (value instanceof Value.Int number) return Long.toString(number.value());
		if (value instanceof Value.Float number) return Double.toString(number.value());
		if (value instanceof Value.Bool bool) return Boolean.toString(bool.value());
		throw new EditException("a line file cannot hold a value of type " + value.getClass().getSimpleName());
	}

	@Override
	protected void setAt(DocPath path, Value value) {
		Line line = require(path);
		if (line.kind == Kind.ENTRY && !(value instanceof Value.Obj)) {
			line.value = textOf(value);
			return;
		}
		if (line.kind != Kind.HEADER || !(value instanceof Value.Obj model)) {
			throw new EditException("cannot replace a section with a value or a value with a section: " + path, path);
		}
		Value.Obj current = (Value.Obj) valueAt(path);
		for (String key : current.members().keySet()) if (model.get(key) == null) removeAt(path.appended(key));
		for (Map.Entry<String, Value> member : model.members().entrySet()) {
			if (current.get(member.getKey()) == null) insertAt(path, member.getKey(), member.getValue(), Comments.NONE);
			else setAt(path.appended(member.getKey()), member.getValue());
		}
	}

	@Override
	protected void setSourceAt(DocPath path, String source) {
		setAt(path, Value.str(source));
	}

	@Override
	protected void insertAt(DocPath parent, String key, Value value, Comments comments) {
		DocPath path = parent.appended(key);
		if (find(path) >= 0) throw new EditException("member already exists: " + path, path);
		if (value instanceof Value.Obj section) {
			if (!parent.isRoot()) throw new EditException("sections cannot be nested: " + path, path);
			insertSection(path, key, section, comments);
			return;
		}
		if (!parent.isRoot() && require(parent).kind != Kind.HEADER) {
			throw new EditException("not a section: " + parent, parent);
		}
		int sibling = lastEntry(parent);
		int index = sibling >= 0 ? sibling + 1 : parent.isRoot() ? endOfRoot() : find(parent) + 1;
		Line model = sibling >= 0 ? cst().lines.get(sibling) : firstEntry();
		Line line = new Line(Kind.ENTRY);
		line.lead = model == null ? "" : model.lead;
		line.name = key;
		line.gap = model == null ? String.valueOf(separator()) : model.gap;
		line.value = textOf(value);
		List<Line> lines = withComment(line, comments.get(path));
		// A blank line keeps a comment above from becoming this entry's own
		if (index > 0 && cst().lines.get(index - 1).kind == Kind.COMMENT) lines.add(0, new Line(Kind.BLANK));
		insertLines(index, lines);
	}

	private void insertSection(DocPath path, String name, Value.Obj members, Comments comments) {
		List<Line> lines = new ArrayList<>();
		boolean blankAtEnd = isBlank(cst().lines.size() - 1);
		if (!cst().lines.isEmpty() && !blankAtEnd) lines.add(new Line(Kind.BLANK));
		Line header = new Line(Kind.HEADER);
		header.name = name;
		lines.addAll(withComment(header, comments.get(path)));
		if (blankAtEnd) lines.add(new Line(Kind.BLANK));
		insertLines(cst().lines.size(), lines);
		for (Map.Entry<String, Value> member : members.members().entrySet()) {
			insertAt(path, member.getKey(), member.getValue(), comments);
		}
	}

	private void insertLines(int index, List<Line> added) {
		List<Line> lines = cst().lines;
		String newline = newline();
		for (Line line : added) line.ending = newline;
		if (index > 0 && lines.get(index - 1).ending.isEmpty()) lines.get(index - 1).ending = newline;
		lines.addAll(index, added);
	}

	@Override
	protected void removeAt(DocPath path) {
		List<Line> lines = cst().lines;
		if (require(path).kind == Kind.ENTRY) {
			int index = find(path);
			int start = commentStart(index);
			// Drop a blank line that only kept a comment above from being this entry's
			boolean onlySeparates = start > 1 && isBlank(start - 1) && lines.get(start - 2).kind == Kind.COMMENT
					&& (index + 1 == lines.size() || isBlank(index + 1));
			lines.subList(onlySeparates ? start - 1 : start, index + 1).clear();
			return;
		}
		for (int index = find(path); index >= 0; index = find(path)) {
			int end = index + 1;
			while (end < lines.size() && lines.get(end).kind != Kind.HEADER) end++;
			boolean last = end == lines.size();
			if (!last) end = commentStart(end);
			int start = commentStart(index);
			// The blank line above the last section only set it apart
			if (last && !isBlank(end - 1) && isBlank(start - 1)) start--;
			lines.subList(start, end).clear();
		}
	}

	private boolean isBlank(int index) {
		return index >= 0 && index < cst().lines.size() && cst().lines.get(index).kind == Kind.BLANK;
	}

	@Override
	protected void renameAt(DocPath path, String key) {
		Line first = require(path);
		if (first.kind == Kind.ENTRY) {
			first.name = key;
			return;
		}
		String name = first.name;
		for (Line line : cst().lines) if (line.kind == Kind.HEADER && line.name.equals(name)) line.name = key;
	}

	@Override
	protected void insertElementAt(DocPath path, int index, Value value) {
		throw new EditException("line files have no arrays: " + path, path);
	}

	@Override
	protected void removeElementAt(DocPath path, int index) {
		throw new EditException("line files have no arrays: " + path, path);
	}

	@Override
	protected void setCommentAt(DocPath path, String comment) {
		Line line = require(path);
		int index = find(path);
		int start = commentStart(index);
		cst().lines.subList(start, index).clear();
		List<Line> block = withComment(line, Optional.ofNullable(comment));
		block.remove(block.size() - 1);
		if (!block.isEmpty()) insertLines(start, block);
	}

	// ------------------------------------------------------------------ line lookup

	/** Returns the line index of an entry or of a section's first header, or {@code -1}. */
	private int find(DocPath path) {
		if (path.isRoot() || path.size() > 2 || !(path.last() instanceof DocPath.Segment.Key key)) return -1;
		String section = null;
		if (path.size() == 2) {
			if (!(path.segments().get(0) instanceof DocPath.Segment.Key parent)) return -1;
			section = parent.name();
		}
		String current = null;
		List<Line> lines = cst().lines;
		for (int i = 0; i < lines.size(); i++) {
			Line line = lines.get(i);
			if (line.kind == Kind.HEADER) {
				current = line.name;
				if (section == null && current.equals(key.name())) return i;
			} else if (line.kind == Kind.ENTRY && Objects.equals(current, section) && line.name.equals(key.name())) {
				return i;
			}
		}
		return -1;
	}

	private Line require(DocPath path) {
		int index = find(Objects.requireNonNull(path, "path"));
		if (index < 0) throw new EditException("path does not exist: " + path, path);
		return cst().lines.get(index);
	}

	private int lastEntry(DocPath parent) {
		String section = parent.isRoot() ? null : requireMemberKey(parent);
		String current = null;
		int last = -1;
		List<Line> lines = cst().lines;
		for (int i = 0; i < lines.size(); i++) {
			Line line = lines.get(i);
			if (line.kind == Kind.HEADER) current = line.name;
			else if (line.kind == Kind.ENTRY && Objects.equals(current, section)) last = i;
		}
		return last;
	}

	private Line firstEntry() {
		for (Line line : cst().lines) if (line.kind == Kind.ENTRY) return line;
		return null;
	}

	/** Returns where a first root entry goes: above the first section and its comment, else before the blank lines at the end. */
	private int endOfRoot() {
		List<Line> lines = cst().lines;
		int end = 0;
		while (end < lines.size() && lines.get(end).kind != Kind.HEADER) end++;
		if (end < lines.size()) end = commentStart(end);
		while (isBlank(end - 1)) end--;
		return end;
	}

	private int commentStart(int index) {
		while (index > 0 && cst().lines.get(index - 1).kind == Kind.COMMENT) index--;
		return index;
	}

	private String newline() {
		for (Line line : cst().lines) if (!line.ending.isEmpty()) return line.ending;
		return "\n";
	}

	// ------------------------------------------------------------------ comments

	private List<Line> withComment(Line line, Optional<String> comment) {
		List<Line> lines = new ArrayList<>();
		if (comment.isPresent()) {
			for (String text : comment.get().split("\\R", -1)) {
				Line added = new Line(Kind.COMMENT);
				added.lead = line.lead;
				added.name = (commentMarker() + " " + text).stripTrailing();
				lines.add(added);
			}
		}
		lines.add(line);
		return lines;
	}

	private String commentMarker() {
		for (Line line : cst().lines) if (line.kind == Kind.COMMENT) return line.name.startsWith("//") ? "//" : line.name.substring(0, 1);
		return "#";
	}

	private static String commentText(String line) {
		String text = line.substring(line.startsWith("//") ? 2 : 1);
		return text.startsWith(" ") ? text.substring(1) : text;
	}
}
