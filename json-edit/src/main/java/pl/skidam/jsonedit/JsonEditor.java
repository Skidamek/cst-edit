package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Lcs;
import pl.skidam.cstedit.ReconcilePolicy;
import pl.skidam.cstedit.Value;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Lossless surgical editor for {@link JsonCst.Doc}, handling path resolution, comma and trivia
 * preservation, comment attachment, LCS array reconciliation, and additive materialization.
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

	private static Target requireTarget(JsonCst.Doc doc, DocPath path) {
		Target t = resolve(doc, path);
		if (t == null) throw new EditException("path does not exist: " + path, path);
		return t;
	}

	private static int findMemberIndex(JsonCst.Obj obj, String key) {
		// Last-wins if duplicate keys were allowed
		for (int i = obj.members.size() - 1; i >= 0; i--) {
			if (obj.members.get(i).key.equals(key)) return i;
		}
		return -1;
	}

	static void set(JsonCst.Doc doc, DocPath path, Value value, JsonDialect dialect) {
		if (path.isRoot()) {
			throw new EditException("cannot set root directly; use member paths", path);
		}
		Target target = requireTarget(doc, path);
		// No-op check: preserve exact CST bytes when semantic value already matches
		if (JsonCst.toValue(target.val()).equals(value)) {
			return;
		}
		JsonStyle style = JsonStyle.detect(doc, dialect);
		JsonCst.Val replacement = JsonFormatter.toCstVal(value, style, dialect, path.size(), null, null);
		if (target instanceof MemberTarget mt) {
			mt.member().value = replacement;
		} else if (target instanceof ElemTarget et) {
			et.elem().value = replacement;
		}
	}

	static void insertMember(
			JsonCst.Doc doc, DocPath parentPath, String key, Value value, String comment, Comments treeComments, JsonDialect dialect) {
		Target parentTarget = requireTarget(doc, parentPath);
		if (!(parentTarget.val() instanceof JsonCst.Obj obj)) {
			throw new EditException("parent path is not an object: " + parentPath, parentPath);
		}
		if (findMemberIndex(obj, key) >= 0) {
			throw new EditException("member already exists: " + parentPath.appended(key), parentPath.appended(key));
		}

		JsonStyle style = JsonStyle.detect(doc, dialect);
		int depth = parentPath.size();
		DocPath childPath = parentPath.appended(key);
		String effectiveComment = dialect.comments()
				? (comment != null ? comment : (treeComments != null ? treeComments.get(childPath).orElse(null) : null))
				: null;

		JsonCst.Val cstVal = JsonFormatter.toCstVal(value, style, dialect, depth + 1, treeComments, childPath);
		JsonCst.Member member = new JsonCst.Member(JsonFormatter.formatKey(key, style, dialect), key, cstVal);

		if (obj.members.isEmpty()) {
			boolean useMultiline = !style.compact || effectiveComment != null;
			if (useMultiline) {
				String childIndent = style.indentUnit.repeat(depth + 1);
				String closeIndent = style.indentUnit.repeat(depth);
				StringBuilder lead = new StringBuilder();
				lead.append(style.newline);
				if (effectiveComment != null) {
					JsonFormatter.appendCommentLines(lead, effectiveComment, childIndent, style.newline);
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
			if (hasInlineComment(prev.afterValue)) {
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
			if (effectiveComment != null) {
				JsonFormatter.appendCommentLines(lead, effectiveComment, siblingIndent, style.newline);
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

	static void arrayInsert(JsonCst.Doc doc, DocPath arrPath, int index, Value value, JsonDialect dialect) {
		Target t = requireTarget(doc, arrPath);
		if (!(t.val() instanceof JsonCst.Arr arr)) {
			throw new EditException("path is not an array: " + arrPath, arrPath);
		}
		if (index < 0 || index > arr.elements.size()) {
			throw new EditException("array index out of bounds: " + index + " (size " + arr.elements.size() + ")", arrPath);
		}
		JsonStyle style = JsonStyle.detect(doc, dialect);
		int depth = arrPath.size();
		JsonCst.Val cstVal = JsonFormatter.toCstVal(value, style, dialect, depth + 1, null, null);
		JsonCst.Elem elem = new JsonCst.Elem(cstVal);

		if (arr.elements.isEmpty()) {
			elem.hasComma = false;
			arr.elements.add(elem);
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
				if (hasInlineComment(prevLast.afterValue)) {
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

	static void reconcile(JsonCst.Doc doc, Value.Obj model, ReconcilePolicy policy, JsonDialect dialect) {
		if (!(doc.root instanceof JsonCst.Obj)) {
			throw new EditException("reconcile requires an object root");
		}
		reconcileObj(doc, DocPath.root(), (Value.Obj) JsonCst.toValue(doc.root), model, policy, dialect);
	}

	private static void reconcileObj(
			JsonCst.Doc doc, DocPath path, Value.Obj current, Value.Obj model, ReconcilePolicy policy, JsonDialect dialect) {
		for (Map.Entry<String, Value> entry : current.members().entrySet()) {
			String key = entry.getKey();
			Value modelVal = model.get(key);
			if (modelVal == null) continue;
			Value docVal = entry.getValue();
			if (docVal.equals(modelVal)) continue;

			DocPath childPath = path.appended(key);
			if (docVal instanceof Value.Obj docObj && modelVal instanceof Value.Obj modelObj) {
				reconcileObj(doc, childPath, docObj, modelObj, policy, dialect);
			} else if (docVal instanceof Value.Arr docArr && modelVal instanceof Value.Arr modelArr) {
				reconcileArr(doc, childPath, docArr, modelArr, policy, dialect);
			} else {
				set(doc, childPath, modelVal, dialect);
			}
		}
	}

	private static void reconcileArr(
			JsonCst.Doc doc, DocPath path, Value.Arr docArr, Value.Arr modelArr, ReconcilePolicy policy, JsonDialect dialect) {
		List<Value> docList = docArr.elements();
		List<Value> modelList = modelArr.elements();
		List<int[]> matches = Lcs.matches(docList, modelList);
		if (matches == null) {
			if (policy == ReconcilePolicy.SYNC) {
				set(doc, path, modelArr, dialect);
			}
			return;
		}

		if (policy == ReconcilePolicy.SYNC) {
			// Remove unmatched doc indices from right to left
			boolean[] keptDoc = new boolean[docList.size()];
			for (int[] pair : matches) keptDoc[pair[0]] = true;
			for (int i = docList.size() - 1; i >= 0; i--) {
				if (!keptDoc[i]) arrayRemove(doc, path, i, dialect);
			}
			// Insert unmatched model elements at their target positions
			int matchIdx = 0;
			for (int j = 0; j < modelList.size(); j++) {
				if (matchIdx < matches.size() && matches.get(matchIdx)[1] == j) {
					matchIdx++;
				} else {
					arrayInsert(doc, path, j, modelList.get(j), dialect);
				}
			}
		} else {
			// INSERT_ONLY: keep all existing doc elements, insert missing model elements in order
			int matchIdx = 0;
			int offset = 0;
			for (int j = 0; j < modelList.size(); j++) {
				if (matchIdx < matches.size() && matches.get(matchIdx)[1] == j) {
					matchIdx++;
				} else {
					int insertAt = matchIdx < matches.size()
							? matches.get(matchIdx)[0] + offset
							: docList.size() + offset;
					arrayInsert(doc, path, insertAt, modelList.get(j), dialect);
					offset++;
				}
			}
		}
	}

	static void ensure(JsonCst.Doc doc, DocPath path, Value defaultValue, String comment, JsonDialect dialect) {
		String key = requireMemberKey(path);
		if (resolve(doc, path) != null) return;
		Comments comments = comment == null ? Comments.NONE : Comments.of(null, Map.of(path, comment));
		materialize(doc, path.parent(), Value.obj().put(key, defaultValue), comments, dialect);
	}

	static void materialize(JsonCst.Doc doc, DocPath prefix, Value.Obj additions, Comments comments, JsonDialect dialect) {
		if (additions.isEmpty()) return;
		ensureObjectAncestors(doc, prefix, comments, dialect);
		for (Map.Entry<String, Value> entry : additions.members().entrySet()) {
			String key = entry.getKey();
			Value val = entry.getValue();
			DocPath abs = prefix.appended(key);
			Target existing = resolve(doc, abs);
			if (existing == null) {
				insertMember(doc, prefix, key, val, null, comments, dialect);
			} else if (val instanceof Value.Obj nested) {
				if (!(existing.val() instanceof JsonCst.Obj)) {
					throw new EditException("ancestor is not an object: " + abs, abs);
				}
				materialize(doc, abs, nested, comments, dialect);
			}
		}
	}

	static void rename(JsonCst.Doc doc, DocPath from, DocPath to, JsonDialect dialect) {
		requireMemberKey(from);
		String toKey = requireMemberKey(to);
		if (from.equals(to)) return;
		if (to.startsWith(from) || from.startsWith(to)) {
			throw new EditException("rename source and destination cannot overlap: " + from + " -> " + to, to);
		}
		Target fromTarget = resolve(doc, from);
		if (fromTarget == null) return;
		if (!(fromTarget instanceof MemberTarget mt)) {
			throw new EditException("rename source is not an object member: " + from, from);
		}
		if (resolve(doc, to) != null) {
			removeMember(doc, from, dialect);
			return;
		}
		// Same-parent in-place key rename preserves value CST, order, and comments verbatim!
		if (from.parent().equals(to.parent())) {
			JsonStyle style = JsonStyle.detect(doc, dialect);
			mt.member().rawKey = JsonFormatter.formatKey(toKey, style, dialect);
			mt.member().key = toKey;
			return;
		}
		// Cross-parent move: carry value CST and attached comment
		JsonCst.Val carriedCst = mt.member().value;
		String carriedComment = attachedComment(doc, from).orElse(null);
		Value carriedSemantic = JsonCst.toValue(carriedCst);
		removeMember(doc, from, dialect);
		ensureObjectAncestors(doc, to.parent(), Comments.NONE, dialect);
		insertMember(doc, to.parent(), toKey, carriedSemantic, carriedComment, Comments.NONE, dialect);
		// Swap in original value CST so untouched nested formatting survives the move
		Target placed = resolve(doc, to);
		if (placed instanceof MemberTarget destMt) {
			destMt.member().value = carriedCst;
		}
	}

	static void remove(JsonCst.Doc doc, DocPath path, JsonDialect dialect) {
		requireMemberKey(path);
		if (resolve(doc, path) == null) return;
		removeMember(doc, path, dialect);
	}

	static Optional<String> attachedComment(JsonCst.Doc doc, DocPath path) {
		Target t = resolve(doc, path);
		if (t == null) return Optional.empty();
		byte[] trivia = (t instanceof MemberTarget mt)
				? mt.member().leadingTrivia
				: (t instanceof ElemTarget et ? et.elem().leadingTrivia : doc.leadingTrivia);
		return extractLeadingComment(trivia);
	}

	static void setComment(JsonCst.Doc doc, DocPath path, String comment, JsonDialect dialect) {
		if (comment != null && !dialect.comments()) {
			throw new EditException("cannot set comment on a dialect that does not allow comments", path);
		}
		Target t = requireTarget(doc, path);
		JsonStyle style = JsonStyle.detect(doc, dialect);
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

	private static void ensureObjectAncestors(JsonCst.Doc doc, DocPath prefix, Comments comments, JsonDialect dialect) {
		DocPath cur = DocPath.root();
		for (DocPath.Segment seg : prefix.segments()) {
			if (seg instanceof DocPath.Segment.Index idx) {
				DocPath next = cur.appended(idx.index());
				Target t = resolve(doc, next);
				if (t == null) throw new EditException("cannot materialize missing array element: " + next, next);
				cur = next;
			} else if (seg instanceof DocPath.Segment.Key k) {
				DocPath next = cur.appended(k.name());
				Target t = resolve(doc, next);
				if (t == null) {
					insertMember(doc, cur, k.name(), Value.obj(), null, comments, dialect);
				} else if (!(t.val() instanceof JsonCst.Obj)) {
					throw new EditException("ancestor is not an object: " + next, next);
				}
				cur = next;
			}
		}
	}

	private static String requireMemberKey(DocPath path) {
		if (path.isRoot() || !(path.last() instanceof DocPath.Segment.Key k)) {
			throw new EditException("operation addresses object members, not root or array elements: " + path, path);
		}
		return k.name();
	}

	private static void stripCommaPreservingComment(JsonCst.Member member) {
		member.hasComma = false;
		if (hasInlineComment(member.afterComma)) {
			member.afterValue = concat(member.afterValue, member.afterComma);
		}
		member.afterComma = JsonCst.EMPTY;
	}

	private static void stripCommaPreservingComment(JsonCst.Elem elem) {
		elem.hasComma = false;
		if (hasInlineComment(elem.afterComma)) {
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

	private static boolean hasInlineComment(byte[] trivia) {
		return hasComment(trivia);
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
