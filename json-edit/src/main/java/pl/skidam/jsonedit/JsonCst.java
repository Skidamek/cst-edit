package pl.skidam.jsonedit;

import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Lossless concrete syntax tree (CST) for JSON, JSONC, and JSON5 documents.
 *
 * <p>Every byte of the parsed input lives in a node or trivia slice, so {@link #render(Doc)}
 * reproduces untouched input byte-for-byte.
 */
final class JsonCst {
	static final byte[] EMPTY = new byte[0];

	private JsonCst() {}

	static final class Doc {
		byte[] bom = EMPTY;
		byte[] leadingTrivia = EMPTY;
		Val root;
		byte[] trailingTrivia = EMPTY;

		Doc(Val root) {
			this.root = root;
		}
	}

	sealed interface Val permits Obj, Arr, Scalar {}

	static final class Scalar implements Val {
		byte[] raw;
		Value semantic;

		Scalar(byte[] raw, Value semantic) {
			this.raw = raw;
			this.semantic = semantic;
		}
	}

	static final class Member {
		byte[] leadingTrivia = EMPTY;
		byte[] rawKey;
		String key;
		byte[] beforeColon = EMPTY;
		byte[] afterColon = EMPTY;
		Val value;
		byte[] afterValue = EMPTY;
		boolean hasComma;
		byte[] afterComma = EMPTY;

		Member(byte[] rawKey, String key, Val value) {
			this.rawKey = rawKey;
			this.key = key;
			this.value = value;
		}
	}

	static final class Obj implements Val {
		final List<Member> members = new ArrayList<>();
		byte[] innerTrivia = EMPTY;
	}

	static final class Elem {
		byte[] leadingTrivia = EMPTY;
		Val value;
		byte[] afterValue = EMPTY;
		boolean hasComma;
		byte[] afterComma = EMPTY;

		Elem(Val value) {
			this.value = value;
		}
	}

	static final class Arr implements Val {
		final List<Elem> elements = new ArrayList<>();
		byte[] innerTrivia = EMPTY;
	}

	static byte[] render(Doc doc) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(256);
		writeBytes(out, doc.bom);
		writeBytes(out, doc.leadingTrivia);
		renderVal(out, doc.root);
		writeBytes(out, doc.trailingTrivia);
		return out.toByteArray();
	}

	private static void renderVal(ByteArrayOutputStream out, Val val) {
		if (val instanceof Scalar s) {
			writeBytes(out, s.raw);
		} else if (val instanceof Obj o) {
			out.write('{');
			for (Member m : o.members) {
				writeBytes(out, m.leadingTrivia);
				writeBytes(out, m.rawKey);
				writeBytes(out, m.beforeColon);
				out.write(':');
				writeBytes(out, m.afterColon);
				renderVal(out, m.value);
				writeBytes(out, m.afterValue);
				if (m.hasComma) {
					out.write(',');
					writeBytes(out, m.afterComma);
				}
			}
			writeBytes(out, o.innerTrivia);
			out.write('}');
		} else if (val instanceof Arr a) {
			out.write('[');
			for (Elem e : a.elements) {
				writeBytes(out, e.leadingTrivia);
				renderVal(out, e.value);
				writeBytes(out, e.afterValue);
				if (e.hasComma) {
					out.write(',');
					writeBytes(out, e.afterComma);
				}
			}
			writeBytes(out, a.innerTrivia);
			out.write(']');
		}
	}

	private static void writeBytes(ByteArrayOutputStream out, byte[] bytes) {
		if (bytes != null && bytes.length > 0) {
			out.write(bytes, 0, bytes.length);
		}
	}

	static Value toValue(Val val) {
		if (val instanceof Scalar s) {
			return s.semantic;
		}
		if (val instanceof Obj o) {
			Value.Obj out = Value.obj();
			for (Member m : o.members) {
				out.put(m.key, toValue(m.value));
			}
			return out;
		}
		if (val instanceof Arr a) {
			Value.Arr out = Value.arr();
			for (Elem e : a.elements) {
				out.add(toValue(e.value));
			}
			return out;
		}
		throw new IllegalStateException("unexpected CST node: " + val);
	}

	static void validateDepth(Doc doc, int maxDepth) {
		validateDepth(doc.root, 0, maxDepth);
	}

	private static void validateDepth(Val val, int depth, int maxDepth) {
		if (val instanceof Obj o) {
			if (depth > maxDepth) {
				throw new EditException("JSON container nesting exceeds " + maxDepth);
			}
			for (Member m : o.members) {
				validateDepth(m.value, depth + 1, maxDepth);
			}
		} else if (val instanceof Arr a) {
			if (depth > maxDepth) {
				throw new EditException("JSON container nesting exceeds " + maxDepth);
			}
			for (Elem e : a.elements) {
				validateDepth(e.value, depth + 1, maxDepth);
			}
		}
	}
}
