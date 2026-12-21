package pl.skidam.cstedit;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
	 * Derives the semantic root value of {@code cst} as a fresh copy.
	 *
	 * @param cst tree to read
	 * @return semantic root value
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
	 * Replaces the value at an existing or missing non-root {@code path}.
	 *
	 * @param path target path
	 * @param value checked replacement
	 */
	protected abstract void setAt(DocPath path, Value value);

	/**
	 * Replaces the value at {@code path} with one value given as source text.
	 *
	 * @param path target path
	 * @param source source text of one value
	 */
	protected abstract void setSourceAt(DocPath path, String source);

	/**
	 * Inserts a member that must not exist yet.
	 *
	 * @param parent parent object path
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
	public final byte[] text() {
		return current().clone();
	}

	@Override
	public final String textString() {
		return new String(current(), StandardCharsets.UTF_8);
	}

	@Override
	public Value.Obj tree() {
		if (toValue(cst) instanceof Value.Obj root) return root;
		throw new EditException("document root is not an object");
	}

	@Override
	public boolean has(DocPath path) {
		return valueAt(Objects.requireNonNull(path, "path")) != null;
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
		edit(() -> setAt(path, value));
	}

	@Override
	public final void setSource(DocPath path, String source) {
		Objects.requireNonNull(path, "path");
		Objects.requireNonNull(source, "source");
		Utf8.validateUtf16(source);
		edit(() -> setSourceAt(path, source));
	}

	@Override
	public final void arrayInsert(DocPath path, int index, Value value) {
		Objects.requireNonNull(path, "path");
		checkValue(Objects.requireNonNull(value, "value"));
		edit(() -> insertElementAt(path, index, value));
	}

	@Override
	public final void arrayRemove(DocPath path, int index) {
		Objects.requireNonNull(path, "path");
		edit(() -> removeElementAt(path, index));
	}

	@Override
	public final void setComment(DocPath path, String comment) {
		Objects.requireNonNull(path, "path");
		edit(() -> setCommentAt(path, comment));
	}

	@Override
	public final void insertMember(DocPath parentPath, String key, Value value, String comment) {
		Objects.requireNonNull(parentPath, "parentPath");
		Objects.requireNonNull(key, "key");
		checkValue(Objects.requireNonNull(value, "value"));
		edit(() -> insertAt(parentPath, key, value, commentAt(parentPath.appended(key), comment)));
	}

	@Override
	public final void removeMember(DocPath path) {
		Objects.requireNonNull(path, "path");
		edit(() -> removeAt(path));
	}

	@Override
	public final void remove(DocPath path) {
		requireMemberKey(Objects.requireNonNull(path, "path"));
		if (has(path)) edit(() -> removeAt(path));
	}

	// ------------------------------------------------------------------ composed verbs

	@Override
	public final void reconcile(Value.Obj model, ReconcilePolicy policy) {
		Objects.requireNonNull(policy, "policy");
		checkValue(Objects.requireNonNull(model, "model"));
		edit(() -> reconcileMembers(DocPath.root(), tree(), model, policy));
	}

	@Override
	public final void ensure(DocPath path, Value defaultValue, String comment) {
		String key = requireMemberKey(Objects.requireNonNull(path, "path"));
		checkValue(Objects.requireNonNull(defaultValue, "defaultValue"));
		if (has(path)) return;
		edit(() -> addMissing(path.parent(), Value.obj().put(key, defaultValue), commentAt(path, comment)));
	}

	@Override
	public final void materialize(DocPath prefix, Value.Obj additions, Comments comments) {
		Objects.requireNonNull(prefix, "prefix");
		Objects.requireNonNull(comments, "comments");
		checkValue(Objects.requireNonNull(additions, "additions"));
		if (additions.isEmpty()) return;
		edit(() -> addMissing(prefix, additions, comments));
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

	/**
	 * Aligns the members of the object at {@code path} with {@code model}.
	 *
	 * @param path object path
	 * @param current current members
	 * @param model target members
	 * @param policy array reconciliation strategy
	 */
	protected final void reconcileMembers(DocPath path, Value.Obj current, Value.Obj model, ReconcilePolicy policy) {
		for (Map.Entry<String, Value> entry : current.members().entrySet()) {
			Value have = entry.getValue();
			Value want = model.get(entry.getKey());
			if (want == null || want.equals(have)) continue;
			DocPath child = path.appended(entry.getKey());
			if (have instanceof Value.Obj haveObj && want instanceof Value.Obj wantObj) {
				reconcileMembers(child, haveObj, wantObj, policy);
			} else if (have instanceof Value.Arr haveArr && want instanceof Value.Arr wantArr) {
				reconcileArray(child, haveArr, wantArr, policy);
			} else {
				setAt(child, want);
			}
		}
	}

	/**
	 * Aligns the array at {@code path} with {@code model}, keeping matching elements in place.
	 *
	 * @param path array path
	 * @param current current elements
	 * @param model target elements
	 * @param policy array reconciliation strategy
	 */
	protected void reconcileArray(DocPath path, Value.Arr current, Value.Arr model, ReconcilePolicy policy) {
		boolean sync = policy == ReconcilePolicy.SYNC;
		List<int[]> matches = Lcs.matches(current.elements(), model.elements());
		if (matches == null) {
			if (!sync) {
				appendMissing(path, current, model);
				return;
			}
			matches = List.of();
		}
		// Insert before removing, so new elements always have neighbors to copy layout from
		int[] insertedBefore = new int[current.size() + 1];
		int match = 0;
		int added = 0;
		for (int target = 0; target < model.size(); target++) {
			if (match < matches.size() && matches.get(match)[1] == target) {
				match++;
				continue;
			}
			int next = match < matches.size() ? matches.get(match)[0] : current.size();
			insertElementAt(path, next + added, model.get(target));
			insertedBefore[next]++;
			added++;
		}
		if (!sync) return;
		int last = matches.size() - 1;
		for (int i = current.size() - 1; i >= 0; i--) {
			added -= insertedBefore[i + 1];
			if (last >= 0 && matches.get(last)[0] == i) {
				last--;
			} else {
				removeElementAt(path, i + added);
			}
		}
	}

	private void appendMissing(DocPath path, Value.Arr current, Value.Arr model) {
		Set<Value> present = new HashSet<>(current.elements());
		int size = current.size();
		for (Value element : model.elements()) {
			if (present.add(element)) insertElementAt(path, size++, element);
		}
	}

	/**
	 * Adds the members of {@code additions} that the object at {@code prefix} lacks, creating missing
	 * ancestors.
	 *
	 * @param prefix object path
	 * @param additions checked members
	 * @param comments comments for new nodes, by absolute path
	 */
	protected void addMissing(DocPath prefix, Value.Obj additions, Comments comments) {
		ensureObject(prefix, comments);
		for (Map.Entry<String, Value> entry : additions.members().entrySet()) {
			DocPath path = prefix.appended(entry.getKey());
			if (!has(path)) {
				insertAt(prefix, entry.getKey(), entry.getValue(), comments);
			} else if (entry.getValue() instanceof Value.Obj nested) {
				addMissing(path, nested, comments);
			}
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
		String key = requireMemberKey(to);
		if (from.parent().equals(to.parent())) {
			renameAt(from, key);
			return;
		}
		Value value = valueAt(from);
		String source = source(from);
		Optional<String> comment = attachedComment(from);
		removeAt(from);
		ensureObject(to.parent(), Comments.NONE);
		insertAt(to.parent(), key, value, commentAt(to, comment.orElse(null)));
		setSourceAt(to, source);
	}

	private void ensureObject(DocPath path, Comments comments) {
		DocPath parent = DocPath.root();
		for (DocPath.Segment segment : path.segments()) {
			DocPath child = segment instanceof DocPath.Segment.Key key
					? parent.appended(key.name()) : parent.appended(((DocPath.Segment.Index) segment).index());
			if (!has(child)) {
				if (!(segment instanceof DocPath.Segment.Key key)) {
					throw new EditException("array element does not exist: " + child, child);
				}
				insertAt(parent, key.name(), Value.obj(), comments);
			}
			parent = child;
		}
		if (!(valueAt(path) instanceof Value.Obj)) throw new EditException("not an object: " + path, path);
	}

	/**
	 * Returns the key a member path ends with.
	 *
	 * @param path member path
	 * @return last key
	 * @throws EditException if {@code path} is the root or an array element
	 */
	protected static String requireMemberKey(DocPath path) {
		if (path.isRoot() || !(path.last() instanceof DocPath.Segment.Key key)) {
			throw new EditException("operation addresses object members, not the root or array elements: " + path, path);
		}
		return key.name();
	}

	private static Comments commentAt(DocPath path, String comment) {
		return comment == null ? Comments.NONE : Comments.of(null, Map.of(path, comment));
	}
}
