package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;
import pl.skidam.cstedit.internal.ParseFailure;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Node-level edits over {@link JsonCst.Doc}: path resolution, comma and trivia preservation, and
 * comment attachment.
 */
final class JsonEditor {
	private JsonEditor() {}

	sealed interface Target permits RootTarget, MemberTarget, ElemTarget {
		JsonCst.Val val();
	}

	record RootTarget(JsonCst.Doc doc) implements Target {
		@Override
		public JsonCst.Val val() {
			return doc.root;
		}
	}

	record MemberTarget(JsonCst.Obj parent, int index, JsonCst.Member member) implements Target {
		@Override
		public JsonCst.Val val() {
			return member.value;
		}
	}

	record ElemTarget(JsonCst.Arr parent, int index, JsonCst.Elem elem) implements Target {
		@Override
		public JsonCst.Val val() {
			return elem.value;
		}
	}

	static Target resolve(JsonCst.Doc doc, DocPath path) {
		if (path.isRoot()) return new RootTarget(doc);
		Target current = new RootTarget(doc);
		for (DocPath.Segment seg : path.segments()) {
			JsonCst.Val val = current.val();
			if (seg instanceof DocPath.Segment.Key k) {
				if (!(val instanceof JsonCst.Obj obj)) return null;
				int idx = findMemberIndex(obj, k.name());
				if (idx < 0) return null;
				current = new MemberTarget(obj, idx, obj.members.get(idx));
			} else if (seg instanceof DocPath.Segment.Index i) {
				if (!(val instanceof JsonCst.Arr arr) || i.index() >= arr.elements.size()) return null;
				current = new ElemTarget(arr, i.index(), arr.elements.get(i.index()));
			}
		}
		return current;
	}

	static Target requireTarget(JsonCst.Doc doc, DocPath path) {
		Target t = resolve(doc, path);
		if (t == null) throw new EditException("path does not exist: " + path, path);
		return t;
	}

	private static int findMemberIndex(JsonCst.Obj obj, String key) {
		for (int i = 0; i < obj.members.size(); i++) {
			if (obj.members.get(i).key.equals(key)) return i;
		}
		return -1;
	}

	static void set(JsonCst.Doc doc, DocPath path, Value value, JsonStyle style, JsonDialect dialect) {
		Target target = requireTarget(doc, path);
		if (value instanceof Value.Str text && target.val() instanceof JsonCst.Scalar old && old.semantic instanceof Value.Str) {
			replace(target, JsonFormatter.string(text, (char) old.raw[0]));
		} else {
			replace(target, JsonFormatter.toCstVal(value, style, dialect, path.size(), null, null));
		}
	}

	/** Returns whether the array at {@code path} holds neither items nor comments. */
	static boolean isBlankList(JsonCst.Doc doc, DocPath path) {
		return requireTarget(doc, path).val() instanceof JsonCst.Arr arr && arr.elements.isEmpty() && !hasComment(arr.innerTrivia);
	}

	static void setSource(JsonCst.Doc doc, DocPath path, String source, JsonStyle style, JsonDialect dialect) {
		Target target = requireTarget(doc, path);
		byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
		JsonParser.Parsed parsed;
		try {
			parsed = JsonParser.detect(bytes);
		} catch (ParseFailure failure) {
			throw new EditException("not a JSON value: " + failure.error(), path, failure);
		}
		if (dialect.covers(parsed.detectedDialect())) {
			replace(target, parsed.doc().root);
		} else {
			Value value = JsonCst.toValue(parsed.doc().root);
			JsonFormatter.validateSupported(value, dialect);
			set(doc, path, value, style, dialect);
		}
	}

	private static void replace(Target target, JsonCst.Val value) {
		if (target instanceof MemberTarget mt) {
			mt.member().value = value;
		} else if (target instanceof ElemTarget et) {
			et.elem().value = value;
		} else if (target instanceof RootTarget rt) {
			rt.doc().root = value;
		}
	}

	static void insertMember(
			JsonCst.Doc doc, DocPath parentPath, String key, Value value, Comments comments, JsonStyle style, JsonDialect dialect) {
		Target parentTarget = requireTarget(doc, parentPath);
		if (!(parentTarget.val() instanceof JsonCst.Obj obj)) {
			throw new EditException("parent path is not an object: " + parentPath, parentPath);
		}
		if (findMemberIndex(obj, key) >= 0) {
			throw new EditException("member already exists: " + parentPath.appended(key), parentPath.appended(key));
		}

		int depth = parentPath.size();
		DocPath childPath = parentPath.appended(key);
		String comment = dialect.comments() ? comments.get(childPath).orElse(null) : null;

		JsonCst.Val cstVal = JsonFormatter.toCstVal(value, style, dialect, depth + 1, comments, childPath);
		JsonCst.Member member = new JsonCst.Member(JsonFormatter.formatKey(key, style, dialect), key, cstVal);

		if (obj.members.isEmpty()) {
			boolean useMultiline = !style.compact || comment != null;
			if (useMultiline) {
				String childIndent = style.indentUnit.repeat(depth + 1);
				String closeIndent = style.indentUnit.repeat(depth);
				StringBuilder lead = new StringBuilder();
				lead.append(style.newline);
				if (comment != null) {
					JsonFormatter.appendCommentLines(lead, comment, childIndent, style.newline);
				}
				lead.append(childIndent);
				member.leadingTrivia = lead.toString().getBytes(StandardCharsets.UTF_8);
				member.afterColon = style.colonAfter.getBytes(StandardCharsets.UTF_8);
				member.hasComma = style.preferTrailingComma && dialect.trailingCommas();
				obj.innerTrivia = (style.newline + closeIndent).getBytes(StandardCharsets.UTF_8);
			} else {
				member.leadingTrivia = JsonCst.EMPTY;
				member.afterColon = style.colonAfter.getBytes(StandardCharsets.UTF_8);
				member.hasComma = false;
				obj.innerTrivia = JsonCst.EMPTY;
			}
			obj.members.add(member);
			return;
		}

		JsonCst.Member prev = obj.members.get(obj.members.size() - 1);
		boolean containerMultiline = JsonStyle.hasNewline(obj.members.get(0).leadingTrivia)
				|| JsonStyle.hasNewline(prev.leadingTrivia)
				|| JsonStyle.hasNewline(obj.innerTrivia);
		boolean prevHadTrailingComma = prev.hasComma;

		if (!prev.hasComma) {
			prev.hasComma = true;
			// Move any inline comment after prev's value to afterComma so ',' precedes the comment
			if (hasComment(prev.afterValue)) {
				prev.afterComma = prev.afterValue;
				prev.afterValue = JsonCst.EMPTY;
			} else if (!containerMultiline) {
				prev.afterComma = style.commaAfter.getBytes(StandardCharsets.UTF_8);
			}
		}

		if (containerMultiline) {
			String siblingIndent = JsonStyle.extractLastLineIndent(prev.leadingTrivia);
			if (siblingIndent.isEmpty()) siblingIndent = style.indentUnit.repeat(depth + 1);
			StringBuilder lead = new StringBuilder();
			lead.append(style.newline);
			if (comment != null) {
				JsonFormatter.appendCommentLines(lead, comment, siblingIndent, style.newline);
			}
			lead.append(siblingIndent);
			member.leadingTrivia = lead.toString().getBytes(StandardCharsets.UTF_8);
			member.afterColon = prev.afterColon.length > 0 ? prev.afterColon : style.colonAfter.getBytes(StandardCharsets.UTF_8);
			member.hasComma = prevHadTrailingComma && dialect.trailingCommas();
			if (obj.innerTrivia.length == 0) {
				obj.innerTrivia = (style.newline + style.indentUnit.repeat(depth)).getBytes(StandardCharsets.UTF_8);
			}
		} else {
			member.leadingTrivia = JsonCst.EMPTY;
			member.afterColon = prev.afterColon;
			member.hasComma = prevHadTrailingComma && dialect.trailingCommas();
		}
		obj.members.add(member);
	}

	static void removeMember(JsonCst.Doc doc, DocPath path, JsonDialect dialect) {
		Target t = requireTarget(doc, path);
		if (!(t instanceof MemberTarget mt)) {
			throw new EditException("path does not refer to an object member: " + path, path);
		}
		JsonCst.Obj obj = mt.parent();
		int idx = mt.index();
		boolean wasLast = (idx == obj.members.size() - 1);
		boolean hadTrailingComma = wasLast && mt.member().hasComma;
		obj.members.remove(idx);

		if (obj.members.isEmpty()) {
			if (!hasComment(obj.innerTrivia)) {
				obj.innerTrivia = JsonCst.EMPTY;
			}
			return;
		}
		if (wasLast) {
			JsonCst.Member newLast = obj.members.get(obj.members.size() - 1);
			if (hadTrailingComma && dialect.trailingCommas()) {
				newLast.hasComma = true;
			} else {
				stripCommaPreservingComment(newLast);
			}
		}
	}

	static void arrayInsert(JsonCst.Doc doc, DocPath arrPath, int index, Value value, JsonStyle style, JsonDialect dialect) {
		Target t = requireTarget(doc, arrPath);
		if (!(t.val() instanceof JsonCst.Arr arr)) {
			throw new EditException("path is not an array: " + arrPath, arrPath);
		}
		if (index < 0 || index > arr.elements.size()) {
			throw new EditException("array index out of bounds: " + index + " (size " + arr.elements.size() + ")", arrPath);
		}
		int depth = arrPath.size();
		JsonCst.Val cstVal = JsonFormatter.toCstVal(value, style, dialect, depth + 1, null, null);
		JsonCst.Elem elem = new JsonCst.Elem(cstVal);

		if (arr.elements.isEmpty()) {
			if (hasComment(arr.innerTrivia)) {
				arr.elements.add(elem);
			} else {
				replace(t, JsonFormatter.toCstVal(Value.arr(value), style, dialect, depth, null, null));
			}
			return;
		}

		boolean containerMultiline = JsonStyle.hasNewline(arr.elements.get(0).leadingTrivia)
				|| JsonStyle.hasNewline(arr.innerTrivia);
		JsonCst.Elem ref = arr.elements.get(Math.min(index, arr.elements.size() - 1));
		boolean trailingCommaStyle = arr.elements.get(arr.elements.size() - 1).hasComma && dialect.trailingCommas();

		if (containerMultiline) {
			String siblingIndent = JsonStyle.extractLastLineIndent(ref.leadingTrivia);
			if (siblingIndent.isEmpty()) siblingIndent = style.indentUnit.repeat(depth + 1);
			elem.leadingTrivia = (style.newline + siblingIndent).getBytes(StandardCharsets.UTF_8);
		} else {
			elem.leadingTrivia = JsonCst.EMPTY;
		}

		if (index == arr.elements.size()) {
			JsonCst.Elem prevLast = arr.elements.get(arr.elements.size() - 1);
			if (!prevLast.hasComma) {
				prevLast.hasComma = true;
				if (hasComment(prevLast.afterValue)) {
					prevLast.afterComma = prevLast.afterValue;
					prevLast.afterValue = JsonCst.EMPTY;
				} else if (!containerMultiline) {
					prevLast.afterComma = style.commaAfter.getBytes(StandardCharsets.UTF_8);
				}
			}
			elem.hasComma = trailingCommaStyle;
			arr.elements.add(elem);
		} else {
			elem.hasComma = true;
			if (!containerMultiline) {
				elem.afterComma = style.commaAfter.getBytes(StandardCharsets.UTF_8);
			}
			arr.elements.add(index, elem);
		}
	}

	static void arrayRemove(JsonCst.Doc doc, DocPath arrPath, int index, JsonDialect dialect) {
		Target t = requireTarget(doc, arrPath);
		if (!(t.val() instanceof JsonCst.Arr arr)) {
			throw new EditException("path is not an array: " + arrPath, arrPath);
		}
		if (index < 0 || index >= arr.elements.size()) {
			throw new EditException("array index out of bounds: " + index + " (size " + arr.elements.size() + ")", arrPath);
		}
		boolean wasLast = (index == arr.elements.size() - 1);
		boolean hadTrailingComma = wasLast && arr.elements.get(index).hasComma;
		arr.elements.remove(index);

		if (arr.elements.isEmpty()) {
			if (!hasComment(arr.innerTrivia)) {
				arr.innerTrivia = JsonCst.EMPTY;
			}
			return;
		}
		if (wasLast) {
			JsonCst.Elem newLast = arr.elements.get(arr.elements.size() - 1);
			if (hadTrailingComma && dialect.trailingCommas()) {
				newLast.hasComma = true;
			} else {
				stripCommaPreservingComment(newLast);
			}
		}
	}

	static void renameKey(JsonCst.Doc doc, DocPath path, String key, JsonStyle style, JsonDialect dialect) {
		if (!(requireTarget(doc, path) instanceof MemberTarget target)) {
			throw new EditException("path does not refer to an object member: " + path, path);
		}
		target.member().rawKey = JsonFormatter.formatKey(key, style, dialect);
		target.member().key = key;
	}

	static Optional<String> comment(JsonCst.Doc doc, DocPath path) {
		Target t = resolve(doc, path);
		if (t == null) return Optional.empty();
		byte[] trivia = (t instanceof MemberTarget mt)
				? mt.member().leadingTrivia
				: (t instanceof ElemTarget et ? et.elem().leadingTrivia : doc.leadingTrivia);
		return extractLeadingComment(trivia);
	}

	static void setComment(JsonCst.Doc doc, DocPath path, String comment, JsonStyle style) {
		Target t = requireTarget(doc, path);
		if (t instanceof MemberTarget mt) {
			String indent = JsonStyle.extractLastLineIndent(mt.member().leadingTrivia);
			if (indent.isEmpty() && !style.compact) indent = style.indentUnit.repeat(path.size());
			mt.member().leadingTrivia = rebuildLeadingWithComment(mt.member().leadingTrivia, comment, indent, style.newline);
		} else if (t instanceof ElemTarget et) {
			String indent = JsonStyle.extractLastLineIndent(et.elem().leadingTrivia);
			if (indent.isEmpty() && !style.compact) indent = style.indentUnit.repeat(path.size());
			et.elem().leadingTrivia = rebuildLeadingWithComment(et.elem().leadingTrivia, comment, indent, style.newline);
		} else {
			doc.leadingTrivia = rebuildLeadingWithComment(doc.leadingTrivia, comment, "", style.newline);
		}
	}

	private static void stripCommaPreservingComment(JsonCst.Member member) {
		member.hasComma = false;
		if (hasComment(member.afterComma)) {
			member.afterValue = concat(member.afterValue, member.afterComma);
		}
		member.afterComma = JsonCst.EMPTY;
	}

	private static void stripCommaPreservingComment(JsonCst.Elem elem) {
		elem.hasComma = false;
		if (hasComment(elem.afterComma)) {
			elem.afterValue = concat(elem.afterValue, elem.afterComma);
		}
		elem.afterComma = JsonCst.EMPTY;
	}

	private static byte[] concat(byte[] a, byte[] b) {
		if (a == null || a.length == 0) return b == null ? JsonCst.EMPTY : b;
		if (b == null || b.length == 0) return a;
		byte[] out = new byte[a.length + b.length];
		System.arraycopy(a, 0, out, 0, a.length);
		System.arraycopy(b, 0, out, a.length, b.length);
		return out;
	}

	private static boolean hasComment(byte[] trivia) {
		if (trivia == null) return false;
		for (int i = 0; i + 1 < trivia.length; i++) {
			if (trivia[i] == '/' && (trivia[i + 1] == '/' || trivia[i + 1] == '*')) return true;
		}
		return false;
	}

	private static Optional<String> extractLeadingComment(byte[] trivia) {
		if (trivia == null || trivia.length == 0) return Optional.empty();
		String text = new String(trivia, StandardCharsets.UTF_8);
		String[] rawLines = text.split("\\R", -1);
		// Walk backwards from the line immediately before the final indent line
		List<String> block = new ArrayList<>();
		int end = rawLines.length - 1;
		while (end > 0 && rawLines[end].trim().isEmpty()) {
			end--;
			break; // only skip the member's own indent line
		}
		for (int i = end; i >= 0; i--) {
			String trimmed = rawLines[i].trim();
			if (trimmed.startsWith("//")) {
				String body = trimmed.substring(2);
				if (body.startsWith(" ")) body = body.substring(1);
				block.add(body);
			} else {
				break;
			}
		}
		if (block.isEmpty()) return Optional.empty();
		StringBuilder sb = new StringBuilder();
		for (int i = block.size() - 1; i >= 0; i--) {
			if (i < block.size() - 1) sb.append('\n');
			sb.append(block.get(i));
		}
		return Optional.of(sb.toString());
	}

	private static byte[] rebuildLeadingWithComment(byte[] existingTrivia, String comment, String indent, String newline) {
		// Preserve any blank lines / detached comments above the existing attached block
		String text = existingTrivia == null ? "" : new String(existingTrivia, StandardCharsets.UTF_8);
		String[] rawLines = text.split("\\R", -1);
		int keepEnd = rawLines.length - 1;
		if (keepEnd > 0 && rawLines[keepEnd].trim().isEmpty()) keepEnd--;
		while (keepEnd >= 0 && rawLines[keepEnd].trim().startsWith("//")) {
			keepEnd--;
		}
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i <= keepEnd; i++) {
			sb.append(rawLines[i]).append(newline);
		}
		if (sb.isEmpty() && !indent.isEmpty()) {
			sb.append(newline);
		}
		if (comment != null) {
			JsonFormatter.appendCommentLines(sb, comment, indent, newline);
		}
		sb.append(indent);
		return sb.toString().getBytes(StandardCharsets.UTF_8);
	}
}
