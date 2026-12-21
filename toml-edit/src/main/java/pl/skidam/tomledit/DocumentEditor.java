package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * TOML-aware {@code materialize} and {@code rename}, composed over {@link CstNavigator}, {@link CstEntryEditor},
 * {@link CstSectionEditor}, {@link CstInlineTableEditor}, and {@link CstArrayEditor}.
 */
final class DocumentEditor {
	private DocumentEditor() {}

	/**
	 * Additively materializes {@code additions} under {@code absPrefix}, attaching any comments from
	 * {@code comments} onto newly created entries and section headers. Existing entries and sections
	 * are never overwritten or given retrofitted comments; missing ancestors are materialized as one
	 * section tree without empty intermediate headers unless documented by {@code comments}.
	 */
	static void materialize(Cst.Doc doc, DocPath absPrefix, Value.Obj additions, Comments comments) {
		CstNavigator.Target target = CstNavigator.resolve(doc, absPrefix);
		if (target == null) {
			insertAtMissingPrefix(doc, absPrefix, additions, comments);
			return;
		}
		if (!target.isTableLike()) {
			throw new EditException("ancestor is not a table: " + absPrefix, absPrefix);
		}
		materializeIntoExisting(doc, absPrefix, additions, comments);
	}

	private static void materializeIntoExisting(Cst.Doc doc, DocPath absPrefix, Value.Obj additions, Comments comments) {
		for (Map.Entry<String, Value> entry : additions.members().entrySet()) {
			String key = entry.getKey();
			Value value = entry.getValue();
			DocPath abs = absPrefix.appended(key);
			CstNavigator.Target existing = CstNavigator.resolve(doc, abs);
			if (existing == null) {
				CstEntryEditor.insertMember(doc, absPrefix, key, value, comments);
			} else if (value instanceof Value.Obj table) {
				if (!existing.isTableLike()) {
					throw new EditException("ancestor is not a table: " + abs, abs);
				}
				materializeIntoExisting(doc, abs, table, comments);
			}
		}
	}

	private static void insertAtMissingPrefix(Cst.Doc doc, DocPath absPrefix, Value.Obj additions, Comments comments) {
		List<DocPath.Segment> segs = absPrefix.segments();
		int lastIndex = -1;
		for (int i = 0; i < segs.size(); i++) {
			if (segs.get(i) instanceof DocPath.Segment.Index) lastIndex = i;
		}
		int startDepth = 0;
		if (lastIndex >= 0) {
			DocPath indexedPrefix = prefix(absPrefix, lastIndex + 1);
			ensureAncestors(doc, indexedPrefix);
			startDepth = lastIndex + 1;
		}
		int existing = existingKeyPrefixDepth(doc, absPrefix, startDepth);
		if (existing == segs.size()) {
			materializeIntoExisting(doc, absPrefix, additions, comments);
			return;
		}
		String baseKey = ((DocPath.Segment.Key) segs.get(existing)).name();
		Value.Obj wrapped = additions;
		for (int i = segs.size() - 1; i > existing; i--) {
			String nestedKey = ((DocPath.Segment.Key) segs.get(i)).name();
			wrapped = Value.obj().put(nestedKey, wrapped);
		}
		CstEntryEditor.insertMember(doc, prefix(absPrefix, existing), baseKey, wrapped, comments);
	}

	private static int existingKeyPrefixDepth(Cst.Doc doc, DocPath path, int startDepth) {
		List<DocPath.Segment> segs = path.segments();
		DocPath current = prefix(path, startDepth);
		int depth = startDepth;
		for (int i = startDepth; i < segs.size(); i++) {
			current = current.appended(((DocPath.Segment.Key) segs.get(i)).name());
			CstNavigator.Target target = CstNavigator.resolve(doc, current);
			if (target == null) break;
			if (!target.isTableLike()) {
				throw new EditException("ancestor is not a table: " + current, current);
			}
			depth = i + 1;
		}
		return depth;
	}

	private static DocPath prefix(DocPath path, int size) {
		return size == 0 ? DocPath.root() : new DocPath(path.segments().subList(0, size));
	}

	static void rename(Cst.Doc doc, DocPath from, DocPath to) {
		String toKey = CstEntryEditor.requireKeySegment(to.last(), to);
		CstNavigator.Target fromTarget = CstNavigator.requireTarget(doc, from);

		validateDestinationAncestors(doc, to.parent());

		if (CstNavigator.resolve(doc, to) != null) {
			// Destination already present: drop source, leave destination untouched
			CstEntryEditor.removeMember(doc, from);
			return;
		}

		// Case 1: Same-parent Entry rename -> rename final key token in place (preserves order, value CST, comments)
		if (from.parent().equals(to.parent()) && fromTarget instanceof CstNavigator.EntryTarget et) {
			CstEntryEditor.replaceKeySegmentAt(et.entry().key, et.entry().key.keys.size() - 1, toKey);
			return;
		}

		// Case 2: Same-parent InlineEntry rename -> rename final key token in place
		if (from.parent().equals(to.parent()) && fromTarget instanceof CstNavigator.InlineEntryTarget iet) {
			CstEntryEditor.replaceKeySegmentAt(iet.entry().key, iet.entry().key.keys.size() - 1, toKey);
			return;
		}

		// Case 3: Same-parent VirtualInlineTableTarget rename -> rewrite dotted prefix in place
		if (from.parent().equals(to.parent()) && fromTarget instanceof CstNavigator.VirtualInlineTableTarget vit) {
			CstInlineTableEditor.renameVirtualTablePrefix(vit, toKey);
			return;
		}

		CstNavigator.Target destParent = CstNavigator.resolve(doc, to.parent());
		boolean destIsInline = destParent != null && destParent.isInlineTableTarget();

		// Case 4: Section, [[array-of-tables]], or VirtualTableTarget -> rewrite headers & dotted entries losslessly
		if (!destIsInline && (fromTarget instanceof CstNavigator.SectionTarget
				|| fromTarget instanceof CstNavigator.ArrayOfTablesTarget
				|| fromTarget instanceof CstNavigator.VirtualTableTarget)) {
			CstSectionEditor.renameSubtree(doc, from, to);
			return;
		}

		// Case 5: Cross-parent Entry move -> carry Cst.Val verbatim when destination is not inline
		Value carried = Cst.toTable(doc).get(from);
		Optional<String> carriedComment = CstEntryEditor.attachedComment(doc, from);
		String trailingNote = (fromTarget instanceof CstNavigator.EntryTarget et)
				? CstEntryEditor.extractTrailingNote(et.entry()) : null;
		Cst.Val preservedVal = (!destIsInline && fromTarget instanceof CstNavigator.EntryTarget et)
				? et.entry().value : null;

		CstEntryEditor.removeMember(doc, from);
		ensureAncestors(doc, to.parent());
		Comments comments = carriedComment.map(c -> Comments.of(null, Map.of(to, c))).orElse(Comments.NONE);
		CstEntryEditor.insertMemberValue(doc, to.parent(), toKey, carried, preservedVal, comments, trailingNote);
	}

	static void ensureAncestors(Cst.Doc doc, DocPath prefix) {
		walkAncestors(doc, prefix, true);
	}

	private static void validateDestinationAncestors(Cst.Doc doc, DocPath prefix) {
		walkAncestors(doc, prefix, false);
	}

	private static void walkAncestors(Cst.Doc doc, DocPath prefix, boolean createMissing) {
		List<DocPath.Segment> segs = prefix.segments();
		DocPath cur = DocPath.root();
		for (int i = 0; i < segs.size(); i++) {
			DocPath.Segment seg = segs.get(i);
			boolean nextIsIndex = (i + 1 < segs.size()) && (segs.get(i + 1) instanceof DocPath.Segment.Index);
			if (seg instanceof DocPath.Segment.Index idx) {
				DocPath next = cur.appended(idx.index());
				CstNavigator.Target t = CstNavigator.resolve(doc, next);
				if (t == null) {
					throw new EditException((createMissing ? "cannot materialize missing array element: " : "destination array element does not exist: ") + next, next);
				}
				if (!nextIsIndex && !t.isTableLike()) {
					throw new EditException((createMissing ? "ancestor is not a table: " : "destination ancestor is not a table: ") + next, next);
				}
				cur = next;
			} else if (seg instanceof DocPath.Segment.Key k) {
				DocPath next = cur.appended(k.name());
				CstNavigator.Target t = CstNavigator.resolve(doc, next);
				if (t == null) {
					if (nextIsIndex) {
						throw new EditException((createMissing ? "cannot materialize missing array: " : "destination array does not exist: ") + next, next);
					}
					if (createMissing) {
						CstEntryEditor.insertMember(doc, cur, k.name(), Value.obj(), null, null);
					}
				} else if (!nextIsIndex && !t.isTableLike()) {
					throw new EditException((createMissing ? "ancestor is not a table: " : "destination ancestor is not a table: ") + next, next);
				} else if (nextIsIndex && !t.isArrayLike()) {
					throw new EditException((createMissing ? "ancestor is not an array: " : "destination ancestor is not an array: ") + next, next);
				}
				cur = next;
			}
		}
	}
}
