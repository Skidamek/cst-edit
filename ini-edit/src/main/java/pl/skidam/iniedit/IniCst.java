package pl.skidam.iniedit;

import pl.skidam.cstedit.Value;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Lossless line list: every character of the input lives in exactly one {@link Line}. */
final class IniCst {
	private IniCst() {}

	static final class Doc {
		final char separator;
		/** Byte order mark, or empty. */
		String bom = "";
		final List<Line> lines = new ArrayList<>();

		Doc(char separator) {
			this.separator = separator;
		}
	}

	enum Kind { BLANK, COMMENT, HEADER, ENTRY }

	/** One source line: {@code lead + name + gap + value + tail + ending}. */
	static final class Line {
		final Kind kind;
		String lead = "";
		/** Entry key, section name, or the text of a comment. */
		String name = "";
		/** Separator with its surrounding spaces. */
		String gap = "";
		String value = "";
		String tail = "";
		String ending = "";

		Line(Kind kind) {
			this.kind = kind;
		}
	}

	static byte[] render(Doc doc) {
		StringBuilder out = new StringBuilder(doc.bom);
		for (Line line : doc.lines) {
			out.append(line.lead);
			if (line.kind == Kind.HEADER) out.append('[').append(line.name).append(']');
			else out.append(line.name).append(line.gap).append(line.value);
			out.append(line.tail).append(line.ending);
		}
		return out.toString().getBytes(StandardCharsets.UTF_8);
	}

	static Value.Obj toValue(Doc doc) {
		Value.Obj root = Value.obj();
		Value.Obj target = root;
		for (Line line : doc.lines) {
			if (line.kind == Kind.HEADER) {
				if (root.get(line.name) instanceof Value.Obj reopened) {
					target = reopened;
				} else {
					target = Value.obj();
					root.put(line.name, target);
				}
			} else if (line.kind == Kind.ENTRY) {
				target.put(line.name, Value.str(line.value));
			}
		}
		return root;
	}
}
