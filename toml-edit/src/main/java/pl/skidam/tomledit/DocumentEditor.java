package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * TOML-aware {@code rename}, composed over {@link CstNavigator}, {@link CstEntryEditor},
 * {@link CstSectionEditor}, {@link CstInlineTableEditor}, and {@link CstArrayEditor}.
 */
final class DocumentEditor {
	private DocumentEditor() {}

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
		Optional<String> carriedComment = CstEntryEditor.comment(doc, from);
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
					throw new EditException((createMissing ? "cannot create missing array element: " : "destination array element does not exist: ") + next, next);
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
						throw new EditException((createMissing ? "cannot create missing array: " : "destination array does not exist: ") + next, next);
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
