package pl.skidam.cstedit.internal;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.Document;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Base for lossless {@link Document} implementations. A format supplies its parser, renderer, and
 * node-level edits; this class owns argument checks, transactions, and the verbs composed from them.
 *
 * <p>Committing a transaction renders the tree, parses the result again, and requires it to hold the
 * same data as the edited tree. An edit that would corrupt the document therefore fails with
 * {@link EditException} and leaves the previous bytes in place. A missing final newline stays missing.
 *
 * @param <T> concrete syntax tree type
 */
public abstract class CstDocument<T> implements Document {
	private T cst;
	private byte[] text;
	private boolean inTransaction;

	/**
	 * Wraps a parsed tree together with the exact bytes it came from.
	 *
	 * @param cst parsed tree
	 * @param text exact source bytes, owned by this document
	 */
	protected CstDocument(T cst, byte[] text) {
		this.cst = Objects.requireNonNull(cst, "cst");
		this.text = Objects.requireNonNull(text, "text");
	}

	// ------------------------------------------------------------------ format primitives

	/**
	 * Returns the live tree. Edits must run through {@link #edit(Runnable)}.
	 *
	 * @return live concrete syntax tree
	 */
	protected T cst() {
		return cst;
	}

	/**
	 * Parses {@code bytes} the way this document was parsed.
	 *
	 * @param bytes UTF-8 source
	 * @return parsed tree
	 * @throws ParseFailure if {@code bytes} are malformed
	 */
	protected abstract T parse(byte[] bytes);

	/**
	 * Renders {@code cst} byte-for-byte.
	 *
	 * @param cst tree to render
	 * @return UTF-8 bytes
	 */
	protected abstract byte[] render(T cst);

	/**
	 * Reads the values of {@code cst} as a fresh copy.
	 *
	 * @param cst tree to read
	 * @return root value
	 */
	protected abstract Value toValue(T cst);

	/**
	 * Returns a fresh copy of the value at {@code path}.
	 *
	 * @param path target path
	 * @return value, or {@code null} when absent
	 */
	protected abstract Value valueAt(DocPath path);

	/**
	 * Rejects cyclic, too deep, or unsupported values before they reach the tree.
	 *
	 * @param value value about to be written
	 * @throws EditException if the format cannot hold {@code value}
	 */
	protected abstract void checkValue(Value value);

	/**
	 * Replaces the value at an existing {@code path}. Two objects or two arrays never reach this, except
	 * for a format that asks for it in {@link #alignItems}.
	 *
	 * @param path existing path
	 * @param value checked replacement
	 */
	protected abstract void setAt(DocPath path, Value value);

	/**
	 * Replaces the value at {@code path} with one value given as source text.
	 *
	 * @param path existing path
	 * @param source source text of one value
	 */
	protected abstract void setSourceAt(DocPath path, String source);

	/**
	 * Inserts a member that must not exist yet.
	 *
	 * @param parent path of an existing object
	 * @param key member key
	 * @param value checked member value
	 * @param comments comments for the inserted subtree, by absolute path
	 */
	protected abstract void insertAt(DocPath parent, String key, Value value, Comments comments);

	/**
	 * Removes the member at {@code path}, failing when absent.
	 *
	 * @param path member path
	 */
	protected abstract void removeAt(DocPath path);

	/**
	 * Changes the key of an existing member in place.
	 *
	 * @param path existing member path
	 * @param key new key, unused in the same object
	 */
	protected abstract void renameAt(DocPath path, String key);

	/**
	 * Inserts an element into the array at {@code path}.
	 *
	 * @param path array path
	 * @param index insertion index
	 * @param value checked element
	 */
	protected abstract void insertElementAt(DocPath path, int index, Value value);

	/**
	 * Removes an element from the array at {@code path}.
	 *
	 * @param path array path
	 * @param index element index
	 */
	protected abstract void removeElementAt(DocPath path, int index);

	/**
	 * Sets or removes ({@code null}) the comment attached to the node at {@code path}.
	 *
	 * @param path existing path
	 * @param comment comment text, or {@code null}
	 */
	protected abstract void setCommentAt(DocPath path, String comment);

	// ------------------------------------------------------------------ reading

	@Override
	public final byte[] bytes() {
		return current().clone();
	}

	@Override
	public final String text() {
		return new String(current(), StandardCharsets.UTF_8);
	}

	@Override
	public final Value.Obj tree() {
		if (toValue(cst) instanceof Value.Obj root) return root;
		throw new EditException("document root is not an object");
	}

	@Override
	public final Value get(DocPath path) {
		return valueAt(Objects.requireNonNull(path, "path"));
	}

	private byte[] current() {
		if (text == null) text = render(cst);
		return text;
	}

	// ------------------------------------------------------------------ transactions

	@Override
	public final void atomic(Consumer<Document> edits) {
		Objects.requireNonNull(edits, "edits");
		edit(() -> edits.accept(this));
	}

	/**
	 * Runs {@code action} as one transaction, joining the one already in progress.
	 *
	 * @param action edits to the live tree
	 */
	protected final void edit(Runnable action) {
		if (inTransaction) {
			text = null;
			action.run();
			return;
		}
		byte[] before = current();
		inTransaction = true;
		try {
			text = null;
			action.run();
			text = verified(before.length > 0 && !endsWithNewline(before));
		} catch (RuntimeException | Error e) {
			cst = parse(before);
			text = before;
			throw e;
		} finally {
			inTransaction = false;
		}
	}

	private byte[] verified(boolean withoutFinalNewline) {
		byte[] rendered = render(cst);
		if (withoutFinalNewline && endsWithNewline(rendered)) {
			boolean crlf = rendered.length > 1 && rendered[rendered.length - 2] == '\r';
			rendered = Arrays.copyOf(rendered, rendered.length - (crlf ? 2 : 1));
		}
		T reparsed;
		try {
			reparsed = parse(rendered);
		} catch (ParseFailure failure) {
			throw new EditException("edit cannot be written in this format: " + failure.error(), null, failure);
		}
		if (!toValue(reparsed).equals(toValue(cst))) {
			throw new EditException("edit would not read back as the same data");
		}
		cst = reparsed;
		return rendered;
	}

	private static boolean endsWithNewline(byte[] bytes) {
		return bytes.length > 0 && bytes[bytes.length - 1] == '\n';
	}

	// ------------------------------------------------------------------ edits

	@Override
	public final void set(DocPath path, Value value) {
		Objects.requireNonNull(path, "path");
		checkValue(Objects.requireNonNull(value, "value"));
		edit(() -> write(path, value));
	}

	@Override
	public final void setSource(DocPath path, String source) {
		Objects.requireNonNull(path, "path");
		Objects.requireNonNull(source, "source");
		Utf8.validateUtf16(source);
		edit(() -> {
			if (!has(path)) insertMissing(path, Value.str(""), Comments.NONE);
			setSourceAt(path, source);
		});
	}

	@Override
	public final void ensure(DocPath path, Value value, String comment) {
		Objects.requireNonNull(path, "path");
		checkValue(Objects.requireNonNull(value, "value"));
		if (!has(path)) edit(() -> insertMissing(path, value, commentAt(path, comment)));
	}

	@Override
	public final void merge(DocPath path, Value.Obj members, Comments comments) {
		Objects.requireNonNull(path, "path");
		Objects.requireNonNull(comments, "comments");
		checkValue(Objects.requireNonNull(members, "members"));
		if (members.isEmpty()) return;
		edit(() -> {
			Value have = valueAt(path);
			if (have == null) insertMissing(path, members, comments);
			else align(path, have, members, false, comments);
		});
	}

	@Override
	public final boolean remove(DocPath path) {
		if (Objects.requireNonNull(path, "path").isRoot()) throw new EditException("cannot remove the document root", path);
		if (!has(path)) return false;
		edit(() -> {
			if (path.last() instanceof DocPath.Segment.Index item) removeElementAt(path.parent(), item.index());
			else removeAt(path);
		});
		return true;
	}

	@Override
	public final void rename(DocPath from, DocPath to) {
		requireMemberKey(Objects.requireNonNull(from, "from"));
		requireMemberKey(Objects.requireNonNull(to, "to"));
		if (from.equals(to)) return;
		if (to.startsWith(from) || from.startsWith(to)) {
			throw new EditException("rename source and destination cannot overlap: " + from + " -> " + to, to);
		}
		if (has(from)) edit(() -> move(from, to));
	}

	@Override
	public final void insert(DocPath path, Value value) {
		Objects.requireNonNull(path, "path");
		checkValue(Objects.requireNonNull(value, "value"));
		if (path.isRoot() || !(path.last() instanceof DocPath.Segment.Index item)) {
			throw new EditException("path does not end with a list position: " + path, path);
		}
		edit(() -> insertItem(path.parent(), item.index(), value));
	}

	@Override
	public final void append(DocPath path, Value value) {
		Objects.requireNonNull(path, "path");
		checkValue(Objects.requireNonNull(value, "value"));
		edit(() -> insertItem(path, valueAt(path) instanceof Value.Arr items ? items.size() : 0, value));
	}

	@Override
	public final void setComment(DocPath path, String comment) {
		Objects.requireNonNull(path, "path");
		edit(() -> setCommentAt(path, comment));
	}

	// ------------------------------------------------------------------ composed verbs

	/**
	 * Makes {@code path} hold {@code value}, adding it when missing and otherwise changing only what
	 * differs.
	 *
	 * @param path path of the value
	 * @param value checked value
	 */
	protected final void write(DocPath path, Value value) {
		Value have = valueAt(path);
		if (have == null) insertMissing(path, value, Comments.NONE);
		else align(path, have, value, true, Comments.NONE);
	}

	/** Changes {@code have} at {@code path} into {@code want}, dropping members only {@code have} has when {@code exact}. */
	private void align(DocPath path, Value have, Value want, boolean exact, Comments comments) {
		if (want.equals(have)) return;
		if (have instanceof Value.Obj current && want instanceof Value.Obj model) {
			alignMembers(path, current, model, exact, comments);
		} else if (have instanceof Value.Arr current && want instanceof Value.Arr model) {
			alignItems(path, current, model);
		} else {
			setAt(path, want);
		}
	}

	private void alignMembers(DocPath path, Value.Obj current, Value.Obj model, boolean exact, Comments comments) {
		// Insert before removing, so new members always have neighbors to copy layout from
		for (Map.Entry<String, Value> entry : model.members().entrySet()) {
			Value have = current.get(entry.getKey());
			if (have == null) insertAt(path, entry.getKey(), entry.getValue(), comments);
			else align(path.appended(entry.getKey()), have, entry.getValue(), exact, comments);
		}
		if (!exact) return;
		for (String key : current.members().keySet()) {
			if (!model.containsKey(key)) removeAt(path.appended(key));
		}
		// A TOML table without a header of its own exists only through its members
		if (!has(path)) insertMissing(path, Value.obj(), Comments.NONE);
	}

	/**
	 * Changes the array at {@code path} from {@code current} into {@code model}. Equal items stay where
	 * they are, and an object or array in the place of another one of its kind is changed in place.
	 *
	 * @param path array path
	 * @param current current items
	 * @param model wanted items
	 */
	protected void alignItems(DocPath path, Value.Arr current, Value.Arr model) {
		List<int[]> matches = Lcs.matches(current.elements(), model.elements());
		if (matches == null) matches = List.of();
		int haveEnd = current.size();
		int wantEnd = model.size();
		// Right to left, so the indexes of items further left stay valid
		for (int m = matches.size() - 1; m >= -1; m--) {
			int haveStart = m < 0 ? 0 : matches.get(m)[0] + 1;
			int wantStart = m < 0 ? 0 : matches.get(m)[1] + 1;
			int paired = Math.min(haveEnd - haveStart, wantEnd - wantStart);
			for (int i = wantEnd - 1; i >= wantStart + paired; i--) insertElementAt(path, haveEnd, model.get(i));
			for (int i = haveEnd - 1; i >= haveStart + paired; i--) removeElementAt(path, i);
			for (int i = paired - 1; i >= 0; i--) {
				replaceItem(path, haveStart + i, current.get(haveStart + i), model.get(wantStart + i));
			}
			haveEnd = haveStart - 1;
			wantEnd = wantStart - 1;
		}
	}

	private void replaceItem(DocPath path, int index, Value have, Value want) {
		boolean sameKind = have instanceof Value.Obj && want instanceof Value.Obj
				|| have instanceof Value.Arr && want instanceof Value.Arr;
		if (sameKind) {
			align(path.appended(index), have, want, true, Comments.NONE);
			return;
		}
		// The comment of the old item describes the old item, so it goes away with it
		insertElementAt(path, index, want);
		removeElementAt(path, index + 1);
	}

	private void insertItem(DocPath list, int index, Value value) {
		if (index == 0 && !has(list)) insertMissing(list, Value.arr(value), Comments.NONE);
		else insertElementAt(list, index, value);
	}

	/** Inserts a value at a path that does not exist, together with the parents it needs. */
	private void insertMissing(DocPath path, Value value, Comments comments) {
		Value inserted = value;
		for (DocPath at = path; ; at = at.parent()) {
			if (!(at.last() instanceof DocPath.Segment.Key key)) throw new EditException("list item does not exist: " + at, at);
			DocPath parent = at.parent();
			if (has(parent)) {
				if (!(valueAt(parent) instanceof Value.Obj)) throw new EditException("not an object: " + parent, parent);
				insertAt(parent, key.name(), inserted, comments);
				return;
			}
			inserted = Value.obj().put(key.name(), inserted);
		}
	}

	/**
	 * Moves the existing member at {@code from} to {@code to}, or drops it when {@code to} exists.
	 *
	 * @param from existing member path
	 * @param to destination member path
	 */
	protected void move(DocPath from, DocPath to) {
		if (has(to)) {
			removeAt(from);
			return;
		}
		if (from.parent().equals(to.parent())) {
			renameAt(from, requireMemberKey(to));
			return;
		}
		Value value = valueAt(from);
		String source = source(from);
		Comments comment = commentAt(to, comment(from).orElse(null));
		removeAt(from);
		insertMissing(to, value, comment);
		setSourceAt(to, source);
	}

	/**
	 * Returns the key a member path ends with.
	 *
	 * @param path member path
	 * @return last key
	 * @throws EditException if {@code path} is the root or a list item
	 */
	protected static String requireMemberKey(DocPath path) {
		if (path.isRoot() || !(path.last() instanceof DocPath.Segment.Key key)) {
			throw new EditException("path does not end with a key: " + path, path);
		}
		return key.name();
	}

	private static Comments commentAt(DocPath path, String comment) {
		return comment == null ? Comments.NONE : Comments.of(null, Map.of(path, comment));
	}
}
