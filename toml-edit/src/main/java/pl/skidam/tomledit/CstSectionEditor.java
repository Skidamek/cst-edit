package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Surgical editor for {@code [table]} and {@code [[array-of-tables]]} sections in {@link Cst.Doc}:
 * inserts, removes, and renames whole sections and {@code [[array-table]]} items.
 */
final class CstSectionEditor {
	private CstSectionEditor() {}

	static void removeSubtree(Cst.Doc doc, DocPath path) {
		CstNavigator.SectionIndex index = CstNavigator.SectionIndex.of(doc);
		Cst.Section last = doc.sections.isEmpty() ? null : doc.sections.get(doc.sections.size() - 1);
		doc.removeSections(s -> {
			DocPath sp = index.pathOf().get(s);
			return sp != null && sp.startsWith(path);
		});
		removeDottedMatching(doc.rootItems, DocPath.root(), path);
		for (Cst.Section s : doc.sections) {
			DocPath sp = index.pathOf().get(s);
			if (sp != null && path.startsWith(sp)) {
				removeDottedMatching(s.items, sp, path);
			}
		}
		// The blank line above the last section only set it apart
		if (last != null && !doc.sections.contains(last) && !isBlankLine(last.items, last.items.size() - 1)
				&& endsWithBlankLine(doc)) {
			List<Cst.Item> items = lastItems(doc);
			items.remove(items.size() - 1);
		}
	}

	/**
	 * Finds the section index immediately after {@code parentPath} (or its deepest ancestor section)
	 * and any existing sub-sections under it. Walking up ancestors prevents attaching sub-tables of
	 * dotted tables inside non-last {@code [[array-table]]} elements to the wrong element at EOF.
	 */
	static int findSectionInsertIndex(Cst.Doc doc, DocPath parentPath) {
		if (parentPath.isRoot()) return doc.sections.size();
		CstNavigator.SectionIndex index = CstNavigator.SectionIndex.of(doc);
		for (int len = parentPath.size(); len >= 1; len--) {
			DocPath ancestor = CstNavigator.prefixOf(parentPath, len);
			int lastIdx = -1;
			for (int i = 0; i < doc.sections.size(); i++) {
				DocPath sp = index.pathOf().get(doc.sections.get(i));
				if (sp != null && sp.startsWith(ancestor)) {
					lastIdx = i;
				}
			}
			if (lastIdx >= 0) return lastIdx + 1;
		}
		return doc.sections.size();
	}

	static int appendTableSection(Cst.Doc doc, int insertIdx, DocPath path, Value.Obj tbl, Comments comments, byte[] nl) {
		ensureEndsWithNewlineBefore(doc, insertIdx, nl);
		boolean hasDirect = false;
		boolean hasSubSection = false;
		for (Value v : tbl.members().values()) {
			if (v instanceof Value.Obj || (v instanceof Value.Arr arr && Cst.isArrayOfTables(arr))) hasSubSection = true;
			else hasDirect = true;
		}
		String comment = comments.get(path).orElse(null);
		boolean emitHeader = hasDirect || comment != null || !hasSubSection;
		Cst.Section sec = null;
		int nextIdx = insertIdx;
		if (emitHeader) {
			sec = createAndInsertSection(doc, nextIdx, false, path, comment, nl);
			nextIdx++;
		}
		return populateSectionMembers(doc, sec, path, nextIdx, tbl, comments, nl);
	}

	static int appendArrayOfTablesSections(Cst.Doc doc, int insertIdx, DocPath path, Value.Arr arr, Comments comments, byte[] nl) {
		int nextIdx = insertIdx;
		for (int i = 0; i < arr.size(); i++) {
			Value.Obj elem = (Value.Obj) arr.get(i);
			String arrayComment = i == 0 ? comments.get(path).orElse(null) : null;
			String elemComment = comments.get(path.appended(i)).orElse(null);
			String headerComment = joinComments(arrayComment, elemComment);
			nextIdx = appendSingleArrayTableElement(doc, nextIdx, path, i, elem, headerComment, comments, nl);
		}
		return nextIdx;
	}

	private static String joinComments(String first, String second) {
		if (first == null) return second;
		if (second == null) return first;
		return first + "\n" + second;
	}

	static Cst.Section insertSectionHeader(Cst.Doc doc, DocPath path, String comment, byte[] nl) {
		CstNavigator.SectionIndex index = CstNavigator.SectionIndex.of(doc);
		int insertIdx = doc.sections.size();
		for (int i = 0; i < doc.sections.size(); i++) {
			DocPath sp = index.pathOf().get(doc.sections.get(i));
			if (sp != null && sp.startsWith(path)) {
				insertIdx = i;
				break;
			}
		}
		ensureEndsWithNewlineBefore(doc, insertIdx, nl);
		return createAndInsertSection(doc, insertIdx, false, path, comment, nl);
	}

	// ------------------------------------------------------------------ [[array-of-tables]] items

	static void arrayOfTablesInsert(Cst.Doc doc, CstNavigator.ArrayOfTablesTarget aot, int index, Value value) {
		int size = aot.sections().size();
		if (index < 0 || index > size) {
			throw new EditException("array index " + index + " out of range (size " + size + ")", aot.path());
		}
		if (!(value instanceof Value.Obj tbl)) {
			Value.Arr existing = (Value.Arr) Cst.toTable(doc).get(aot.path());
			Value.Arr updated = Value.arr();
			for (int i = 0; i < index; i++) updated.add(existing.get(i));
			updated.add(value);
			for (int i = index; i < existing.size(); i++) updated.add(existing.get(i));
			CstEntryEditor.set(doc, aot.path(), updated);
			return;
		}
		byte[] nl = CstEntryEditor.detectSectionNewline(aot.sections().get(0), CstEntryEditor.detectDocNewline(doc));
		int insertIdx = index < size
				? doc.sections.indexOf(aot.sections().get(index))
				: findSectionInsertIndex(doc, aot.path().appended(size - 1));
		appendSingleArrayTableElement(doc, insertIdx, aot.path(), index, tbl, null, Comments.NONE, nl);
	}

	static void arrayOfTablesRemove(Cst.Doc doc, CstNavigator.ArrayOfTablesTarget aot, int index) {
		int size = aot.sections().size();
		if (index < 0 || index >= size) {
			throw new EditException("array index " + index + " out of range (size " + size + ")", aot.path());
		}
		if (size == 1) {
			String key = CstEntryEditor.requireKeySegment(aot.path().last(), aot.path());
			Optional<String> comment = CstEntryEditor.formatLeadingComments(aot.sections().get(0).leadingComments);
			removeSubtree(doc, aot.path());
			DocumentEditor.ensureAncestors(doc, aot.path().parent());
			CstEntryEditor.insertMember(doc, aot.path().parent(), key, Value.arr(), comment.orElse(null), null);
			return;
		}
		removeSubtree(doc, aot.path().appended(index));
	}

	// ------------------------------------------------------------------ lossless subtree rename

	/**
	 * Surgically renames a section, array-of-tables, or virtual-table subtree from {@code from} to
	 * {@code to}, preserving all inner entries, comments, vertical arrays, and sub-sections.
	 */
	static void renameSubtree(Cst.Doc doc, DocPath from, DocPath to) {
		byte[] nl = CstEntryEditor.detectDocNewline(doc);
		CstNavigator.SectionIndex index = CstNavigator.SectionIndex.of(doc);
		boolean sameParent = from.parent().equals(to.parent());

		// 1. Handle dotted entries in strict ancestors (entries inside `from`'s own section(s) travel with those sections)
		List<Cst.Entry> movedDotted = new ArrayList<>();
		List<DocPath> movedDottedPaths = new ArrayList<>();
		String toKey = CstEntryEditor.requireKeySegment(to.last(), to);
		processAncestorDottedEntries(doc.rootItems, DocPath.root(), from, toKey, sameParent, movedDotted, movedDottedPaths);
		for (Cst.Section sec : doc.sections) {
			DocPath sp = index.pathOf().get(sec);
			if (sp != null && sp.size() < from.size() && from.startsWith(sp)) {
				processAncestorDottedEntries(sec.items, sp, from, toKey, sameParent, movedDotted, movedDottedPaths);
			}
		}

		// 2. Rewrite header keys on all matching sections in document order
		List<Cst.Section> matchedSections = new ArrayList<>();
		for (Cst.Section sec : doc.sections) {
			DocPath sp = index.pathOf().get(sec);
			if (sp != null && sp.startsWith(from)) {
				DocPath suffix = new DocPath(sp.segments().subList(from.size(), sp.size()));
				CstEntryEditor.replaceKeyPath(sec.headerKey, CstEntryEditor.buildDottedKeyPath(to.concat(suffix)));
				matchedSections.add(sec);
			}
		}
		if (!matchedSections.isEmpty()) doc.invalidateSectionIndex();

		if (sameParent) return;

		doc.removeAllSections(matchedSections);

		if (!movedDotted.isEmpty()) {
			relocateDottedEntries(doc, from, to, movedDotted, movedDottedPaths, nl);
		}
		if (!matchedSections.isEmpty()) {
			int insertIdx = findSectionInsertIndex(doc, to.parent());
			ensureEndsWithNewlineBefore(doc, insertIdx, nl);
			addSectionSeparatorBlankLineBefore(doc, insertIdx, nl);
			for (Cst.Section sec : matchedSections) {
				doc.addSection(insertIdx++, sec);
			}
			if (insertIdx < doc.sections.size()) {
				Cst.Section lastMoved = matchedSections.get(matchedSections.size() - 1);
				ensureItemListEndsWithNewline(lastMoved.items, lastMoved.trailingTrivia, nl);
				if (lastMoved.items.isEmpty() || !(lastMoved.items.get(lastMoved.items.size() - 1) instanceof Cst.TriviaLine tl && !tl.hasComment())) {
					lastMoved.items.add(new Cst.TriviaLine(List.of(new Cst.Tok(Cst.TokKind.NL, nl))));
				}
			}
		}
	}

	private static void processAncestorDottedEntries(List<Cst.Item> items, DocPath basePath, DocPath from,
			String toKey, boolean sameParent, List<Cst.Entry> movedDotted, List<DocPath> movedDottedPaths) {
		if (sameParent) {
			rewriteDottedPrefixInPlace(items, basePath, from, toKey);
		} else {
			extractDottedMatching(items, basePath, from, movedDotted, movedDottedPaths);
		}
	}

	// ------------------------------------------------------------------ internals

	private static Cst.Section createAndInsertSection(Cst.Doc doc, int insertIdx, boolean arrayTable,
			DocPath path, String comment, byte[] nl) {
		boolean blankAfter = insertIdx < doc.sections.size() || endsWithBlankLine(doc);
		addSectionSeparatorBlankLineBefore(doc, insertIdx, nl);
		List<Cst.TriviaLine> leadingComments = comment != null
				? CstEntryEditor.buildCommentLines(CstEntryEditor.normalizeCommentInput(comment), new byte[0], nl) : List.of();
		Cst.KeyPath headerKey = CstEntryEditor.buildDottedKeyPath(path);
		byte[] openBytes = arrayTable ? new byte[] {'[', '['} : new byte[] {'['};
		byte[] closeBytes = arrayTable ? new byte[] {']', ']'} : new byte[] {']'};
		Cst.Section sec = new Cst.Section(arrayTable, leadingComments, List.of(),
				new Cst.Tok(Cst.TokKind.PUNCT, openBytes),
				List.of(), headerKey, List.of(),
				new Cst.Tok(Cst.TokKind.PUNCT, closeBytes),
				List.of(new Cst.Tok(Cst.TokKind.NL, nl)));
		if (blankAfter) {
			sec.items.add(new Cst.TriviaLine(List.of(new Cst.Tok(Cst.TokKind.NL, nl))));
		}
		doc.addSection(insertIdx, sec);
		return sec;
	}

	private static int populateSectionMembers(Cst.Doc doc, Cst.Section sec, DocPath sectionPath,
			int nextIdx, Value.Obj tbl, Comments comments, byte[] nl) {
		for (Map.Entry<String, Value> e : tbl.members().entrySet()) {
			DocPath childPath = sectionPath.appended(e.getKey());
			Value v = e.getValue();
			if (v instanceof Value.Obj sub) {
				nextIdx = appendTableSection(doc, nextIdx, childPath, sub, comments, nl);
			} else if (v instanceof Value.Arr arr && Cst.isArrayOfTables(arr)) {
				nextIdx = appendArrayOfTablesSections(doc, nextIdx, childPath, arr, comments, nl);
			} else if (sec != null) {
				String comment = comments.get(childPath).orElse(null);
				CstEntryEditor.insertEntryIntoItemList(sec.items, e.getKey(), v, comment, null, nl);
			}
		}
		return nextIdx;
	}

	private static int appendSingleArrayTableElement(Cst.Doc doc, int insertIdx, DocPath path, int elemIndex,
			Value.Obj elem, String comment, Comments comments, byte[] nl) {
		ensureEndsWithNewlineBefore(doc, insertIdx, nl);
		Cst.Section sec = createAndInsertSection(doc, insertIdx, true, path, comment, nl);
		return populateSectionMembers(doc, sec, path.appended(elemIndex), insertIdx + 1, elem, comments, nl);
	}

	private static void relocateDottedEntries(Cst.Doc doc, DocPath from, DocPath to,
			List<Cst.Entry> movedDotted, List<DocPath> movedDottedPaths, byte[] nl) {
		CstNavigator.Target destParent = CstNavigator.resolve(doc, to.parent());
		if (destParent == null) {
			DocumentEditor.ensureAncestors(doc, to.parent());
			destParent = CstNavigator.requireTarget(doc, to.parent());
		}
		List<Cst.Item> destItems;
		DocPath destBase;
		if (destParent instanceof CstNavigator.RootTarget) {
			destItems = doc.rootItems;
			destBase = DocPath.root();
		} else if (destParent instanceof CstNavigator.SectionTarget st) {
			if (!Cst.endsWithNewline(st.section().trailingTrivia)) {
				st.section().trailingTrivia.add(new Cst.Tok(Cst.TokKind.NL, nl));
			}
			destItems = st.section().items;
			destBase = st.sectionPath();
		} else if (destParent instanceof CstNavigator.VirtualTableTarget vt && vt.dottedOwnerItems() != null) {
			destItems = vt.dottedOwnerItems();
			destBase = vt.dottedOwnerBase();
		} else if (destParent instanceof CstNavigator.VirtualTableTarget) {
			// Implicit super-table of [section] headers: write [to.parent()] so entries stay in scope
			Cst.Section sec = insertSectionHeader(doc, to.parent(), null, nl);
			destItems = sec.items;
			destBase = to.parent();
		} else {
			throw new EditException("destination ancestor is not a table: " + to.parent(), to.parent());
		}
		for (int i = 0; i < movedDotted.size(); i++) {
			Cst.Entry e = movedDotted.get(i);
			DocPath oldFull = movedDottedPaths.get(i);
			DocPath suffix = new DocPath(oldFull.segments().subList(from.size(), oldFull.size()));
			DocPath newFull = to.concat(suffix);
			DocPath rel = new DocPath(newFull.segments().subList(destBase.size(), newFull.size()));
			CstEntryEditor.replaceKeyPath(e.key, CstEntryEditor.buildDottedKeyPath(rel));
			CstEntryEditor.insertExistingEntryIntoItemList(destItems, e, nl);
		}
	}

	private static void rewriteDottedPrefixInPlace(List<Cst.Item> items, DocPath basePath, DocPath from, String newKey) {
		int segIdx = from.size() - basePath.size() - 1;
		if (segIdx < 0) return;
		for (Cst.Item item : items) {
			if (!(item instanceof Cst.Entry entry)) continue;
			DocPath full = CstNavigator.appendKeys(basePath, entry.key.keys);
			if (full.size() > from.size() && full.startsWith(from)) {
				CstEntryEditor.replaceKeySegmentAt(entry.key, segIdx, newKey);
			}
		}
	}

	private static void extractDottedMatching(List<Cst.Item> items, DocPath basePath, DocPath from,
			List<Cst.Entry> outEntries, List<DocPath> outPaths) {
		var it = items.iterator();
		while (it.hasNext()) {
			Cst.Item item = it.next();
			if (item instanceof Cst.Entry entry) {
				DocPath full = CstNavigator.appendKeys(basePath, entry.key.keys);
				if (full.startsWith(from)) {
					outEntries.add(entry);
					outPaths.add(full);
					it.remove();
				}
			}
		}
	}

	private static void removeDottedMatching(List<Cst.Item> items, DocPath basePath, DocPath target) {
		items.removeIf(item -> item instanceof Cst.Entry e && CstNavigator.appendKeys(basePath, e.key.keys).startsWith(target));
	}

	private static void ensureEndsWithNewlineBefore(Cst.Doc doc, int sectionInsertIdx, byte[] nl) {
		if (sectionInsertIdx == 0) {
			ensureItemListEndsWithNewline(doc.rootItems, null, nl);
		} else {
			Cst.Section prev = doc.sections.get(sectionInsertIdx - 1);
			ensureItemListEndsWithNewline(prev.items, prev.trailingTrivia, nl);
		}
	}

	private static void ensureItemListEndsWithNewline(List<Cst.Item> items, List<Cst.Tok> fallbackTrailing, byte[] nl) {
		if (!items.isEmpty()) {
			Cst.Item last = items.get(items.size() - 1);
			if (last instanceof Cst.Entry e && !Cst.endsWithNewline(e.trailingTrivia)) {
				e.trailingTrivia.add(new Cst.Tok(Cst.TokKind.NL, nl));
			} else if (last instanceof Cst.TriviaLine tl && !Cst.endsWithNewline(tl.tokens)) {
				tl.tokens.add(new Cst.Tok(Cst.TokKind.NL, nl));
			}
		} else if (fallbackTrailing != null && !Cst.endsWithNewline(fallbackTrailing)) {
			fallbackTrailing.add(new Cst.Tok(Cst.TokKind.NL, nl));
		}
	}

	private static List<Cst.Item> lastItems(Cst.Doc doc) {
		return doc.sections.isEmpty() ? doc.rootItems : doc.sections.get(doc.sections.size() - 1).items;
	}

	private static boolean endsWithBlankLine(Cst.Doc doc) {
		List<Cst.Item> items = lastItems(doc);
		return isBlankLine(items, items.size() - 1);
	}

	static boolean isBlankLine(List<Cst.Item> items, int index) {
		return index >= 0 && index < items.size() && items.get(index) instanceof Cst.TriviaLine line && !line.hasComment();
	}

	private static void addSectionSeparatorBlankLineBefore(Cst.Doc doc, int sectionInsertIdx, byte[] nl) {
		if (sectionInsertIdx == 0) {
			if (doc.rootItems.isEmpty()) return;
			Cst.Item last = doc.rootItems.get(doc.rootItems.size() - 1);
			if (last instanceof Cst.TriviaLine tl && !tl.hasComment()) return;
			doc.rootItems.add(new Cst.TriviaLine(List.of(new Cst.Tok(Cst.TokKind.NL, nl))));
		} else {
			List<Cst.Item> prevItems = doc.sections.get(sectionInsertIdx - 1).items;
			if (!prevItems.isEmpty() && prevItems.get(prevItems.size() - 1) instanceof Cst.TriviaLine tl && !tl.hasComment()) {
				return;
			}
			prevItems.add(new Cst.TriviaLine(List.of(new Cst.Tok(Cst.TokKind.NL, nl))));
		}
	}
}
