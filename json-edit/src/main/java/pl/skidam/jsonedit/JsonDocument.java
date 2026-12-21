package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.CstDocument;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;

/**
 * Parsed JSON, JSONC, or JSON5 document holding a lossless concrete syntax tree.
 *
 * <p>Edits are verified against the document's active {@link JsonDialect}, so they never emit syntax
 * the original file did not already use. Not thread-safe.
 */
public final class JsonDocument extends CstDocument<JsonCst.Doc> {
	private final JsonDialect dialect;
	private JsonStyle style;

	JsonDocument(JsonCst.Doc cst, JsonDialect dialect, byte[] text) {
		super(cst, text);
		this.dialect = Objects.requireNonNull(dialect, "dialect");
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
		return toValue(cst());
	}

	@Override
	public boolean has(DocPath path) {
		return JsonEditor.resolve(cst(), Objects.requireNonNull(path, "path")) != null;
	}

	@Override
	public String source(DocPath path) {
		JsonEditor.Target target = JsonEditor.requireTarget(cst(), Objects.requireNonNull(path, "path"));
		return JsonCst.render(target.val());
	}

	@Override
	public Optional<String> attachedComment(DocPath path) {
		return JsonEditor.attachedComment(cst(), Objects.requireNonNull(path, "path"));
	}

	@Override
	protected JsonCst.Doc parse(byte[] bytes) {
		style = null;
		return JsonParser.parse(bytes, dialect);
	}

	@Override
	protected byte[] render(JsonCst.Doc doc) {
		return JsonCst.render(doc);
	}

	@Override
	protected Value toValue(JsonCst.Doc doc) {
		return JsonCst.toValue(doc.root);
	}

	@Override
	protected Value valueAt(DocPath path) {
		JsonEditor.Target target = JsonEditor.resolve(cst(), path);
		return target == null ? null : JsonCst.toValue(target.val());
	}

	@Override
	protected void checkValue(Value value) {
		JsonFormatter.validateSupported(value, dialect);
	}

	@Override
	protected void setAt(DocPath path, Value value) {
		JsonEditor.set(cst(), path, value, style(), dialect);
	}

	@Override
	protected void setSourceAt(DocPath path, String source) {
		JsonEditor.setSource(cst(), path, source, style(), dialect);
	}

	@Override
	protected void insertAt(DocPath parent, String key, Value value, Comments comments) {
		JsonEditor.insertMember(cst(), parent, key, value, comments, style(), dialect);
	}

	@Override
	protected void removeAt(DocPath path) {
		JsonEditor.removeMember(cst(), path, dialect);
	}

	@Override
	protected void renameAt(DocPath path, String key) {
		JsonEditor.renameKey(cst(), path, key, style(), dialect);
	}

	@Override
	protected void insertElementAt(DocPath path, int index, Value value) {
		JsonEditor.arrayInsert(cst(), path, index, value, style(), dialect);
	}

	@Override
	protected void removeElementAt(DocPath path, int index) {
		JsonEditor.arrayRemove(cst(), path, index, dialect);
	}

	@Override
	protected void setCommentAt(DocPath path, String comment) {
		if (comment != null && !dialect.comments()) {
			throw new EditException("this document's dialect does not allow comments", path);
		}
		JsonEditor.setComment(cst(), path, comment, style());
	}

	/** Style learned from the document as it was before the current transaction. */
	private JsonStyle style() {
		if (style == null) style = JsonStyle.detect(cst(), dialect);
		return style;
	}
}
