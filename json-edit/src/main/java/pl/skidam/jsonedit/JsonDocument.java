package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.Document;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.ReconcilePolicy;
import pl.skidam.cstedit.Value;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Parsed JSON, JSONC, or JSON5 document holding a lossless concrete syntax tree.
 *
 * <p>Every mutating operation is atomic and verified against the document's active
 * {@link JsonDialect}: if an edit throws or would produce bytes outside the active dialect, the
 * document rolls back byte-for-byte to its pre-transaction state. Not thread-safe.
 */
public final class JsonDocument implements Document {
	private JsonCst.Doc cst;
	private final JsonDialect dialect;
	private byte[] textCache;
	private boolean inTransaction;

	JsonDocument(JsonCst.Doc cst, JsonDialect dialect, byte[] originalBytes) {
		this.cst = cst;
		this.dialect = Objects.requireNonNull(dialect, "dialect");
		this.textCache = originalBytes;
	}

	/**
	 * Creates a new empty strict JSON object document ({@code {}}).
	 *
	 * @return empty {@link JsonDocument}
	 */
	public static JsonDocument empty() {
		return empty(JsonDialect.STRICT);
	}

	/**
	 * Creates a new empty JSON object document ({@code {}}) under {@code dialect}.
	 *
	 * @param dialect active dialect profile
	 * @return empty {@link JsonDocument}
	 */
	public static JsonDocument empty(JsonDialect dialect) {
		Objects.requireNonNull(dialect, "dialect");
		return new JsonDocument(new JsonCst.Doc(new JsonCst.Obj()), dialect, "{}".getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Returns the active {@link JsonDialect} governing edits and verification on this document.
	 *
	 * @return active dialect
	 */
	public JsonDialect dialect() {
		return dialect;
	}

	/**
	 * Returns the semantic root {@link Value} (object, array, or scalar) derived from the CST.
	 *
	 * @return semantic root value
	 */
	public Value rootValue() {
		return JsonCst.toValue(cst.root);
	}

	@Override
	public byte[] text() {
		if (textCache == null) textCache = JsonCst.render(cst);
		return textCache.clone();
	}

	@Override
	public String textString() {
		if (textCache == null) textCache = JsonCst.render(cst);
		return new String(textCache, StandardCharsets.UTF_8);
	}

	@Override
	public Value.Obj tree() {
		Value root = JsonCst.toValue(cst.root);
		if (root instanceof Value.Obj obj) return obj;
		throw new EditException("JSON root is not an object");
	}

	@Override
	public boolean has(DocPath path) {
		Objects.requireNonNull(path, "path");
		return JsonEditor.resolve(cst, path) != null;
	}

	@Override
	public void atomic(Consumer<Document> edits) {
		Objects.requireNonNull(edits, "edits");
		atomicEdit(() -> edits.accept(this));
	}

	@Override
	public void set(DocPath path, Value value) {
		Objects.requireNonNull(path, "path");
		Objects.requireNonNull(value, "value");
		JsonFormatter.validateSupported(value, dialect);
		atomicEdit(() -> JsonEditor.set(cst, path, value, dialect));
	}

	@Override
	public void arrayInsert(DocPath path, int index, Value value) {
		Objects.requireNonNull(path, "path");
		Objects.requireNonNull(value, "value");
		JsonFormatter.validateSupported(value, dialect);
		atomicEdit(() -> JsonEditor.arrayInsert(cst, path, index, value, dialect));
	}

	@Override
	public void arrayRemove(DocPath path, int index) {
		Objects.requireNonNull(path, "path");
		atomicEdit(() -> JsonEditor.arrayRemove(cst, path, index, dialect));
	}

	@Override
	public Optional<String> attachedComment(DocPath path) {
		Objects.requireNonNull(path, "path");
		return JsonEditor.attachedComment(cst, path);
	}

	@Override
	public void setComment(DocPath path, String comment) {
		Objects.requireNonNull(path, "path");
		atomicEdit(() -> JsonEditor.setComment(cst, path, comment, dialect));
	}

	@Override
	public void insertMember(DocPath parentPath, String key, Value value, String comment) {
		Objects.requireNonNull(parentPath, "parentPath");
		Objects.requireNonNull(key, "key");
		Objects.requireNonNull(value, "value");
		JsonFormatter.validateSupported(value, dialect);
		atomicEdit(() -> JsonEditor.insertMember(cst, parentPath, key, value, comment, null, dialect));
	}

	@Override
	public void removeMember(DocPath path) {
		Objects.requireNonNull(path, "path");
		atomicEdit(() -> JsonEditor.removeMember(cst, path, dialect));
	}

	@Override
	public void reconcile(Value.Obj model, ReconcilePolicy policy) {
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(policy, "policy");
		JsonFormatter.validateSupported(model, dialect);
		atomicEdit(() -> JsonEditor.reconcile(cst, model, policy, dialect));
	}

	@Override
	public void ensure(DocPath path, Value defaultValue, String comment) {
		Objects.requireNonNull(path, "path");
		Objects.requireNonNull(defaultValue, "defaultValue");
		JsonFormatter.validateSupported(defaultValue, dialect);
		atomicEdit(() -> JsonEditor.ensure(cst, path, defaultValue, comment, dialect));
	}

	@Override
	public void materialize(DocPath prefix, Value.Obj additions, Comments comments) {
		Objects.requireNonNull(prefix, "prefix");
		Objects.requireNonNull(additions, "additions");
		Objects.requireNonNull(comments, "comments");
		JsonFormatter.validateSupported(additions, dialect);
		atomicEdit(() -> JsonEditor.materialize(cst, prefix, additions, comments, dialect));
	}

	@Override
	public void rename(DocPath from, DocPath to) {
		Objects.requireNonNull(from, "from");
		Objects.requireNonNull(to, "to");
		atomicEdit(() -> JsonEditor.rename(cst, from, to, dialect));
	}

	@Override
	public void remove(DocPath path) {
		Objects.requireNonNull(path, "path");
		atomicEdit(() -> JsonEditor.remove(cst, path, dialect));
	}

	JsonCst.Doc cst() {
		return cst;
	}

	private void atomicEdit(Runnable action) {
		if (inTransaction) {
			try {
				action.run();
			} finally {
				textCache = null;
			}
			return;
		}
		byte[] snapshot = textCache != null ? textCache : JsonCst.render(cst);
		inTransaction = true;
		try {
			action.run();
			JsonCst.validateDepth(cst, JsonParser.MAX_DEPTH);
			byte[] rendered = JsonCst.render(cst);
			// Commit-time verifier: guarantee emitted bytes parse cleanly under the active dialect
			JsonParser.parse(rendered, dialect);
			textCache = rendered;
		} catch (RuntimeException | Error e) {
			this.cst = JsonParser.parse(snapshot, dialect);
			this.textCache = snapshot;
			throw e;
		} finally {
			inTransaction = false;
		}
	}
}
