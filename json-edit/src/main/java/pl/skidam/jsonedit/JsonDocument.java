package pl.skidam.jsonedit;

import pl.skidam.cstedit.Comments;
import pl.skidam.cstedit.DocPath;
import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;
import pl.skidam.cstedit.internal.CstDocument;

import java.util.Objects;
import java.util.Optional;

/**
 * A JSON, JSONC, or JSON5 document. Create one with {@link JsonEdit}.
 *
 * <p>Edits use only syntax that {@link #dialect()} allows, so a plain JSON file stays plain JSON.
 */
public final class JsonDocument extends CstDocument<JsonCst.Doc> {
	private final JsonDialect dialect;
	private JsonStyle style;

	JsonDocument(JsonCst.Doc cst, JsonDialect dialect, byte[] text) {
		super(cst, text);
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	/**
	 * Returns the syntax this document may use.
	 *
	 * @return dialect it was parsed or created with
	 */
	public JsonDialect dialect() {
		return dialect;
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
	public Optional<String> comment(DocPath path) {
		return JsonEditor.comment(cst(), Objects.requireNonNull(path, "path"));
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

	@Override
	protected void alignItems(DocPath path, Value.Arr current, Value.Arr model) {
		// An empty list has no layout to keep, so the new items get the one a new list would have
		if (JsonEditor.isBlankList(cst(), path)) setAt(path, model);
		else super.alignItems(path, current, model);
	}

	/** Style learned from the document as it was before the current transaction. */
	private JsonStyle style() {
		if (style == null) style = JsonStyle.detect(cst(), dialect);
		return style;
	}
}
