package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;

/**
 * Parsed TOML 1.1.0 document holding the lossless concrete syntax tree.
 *
 * <p>Array operations also work on {@code [[array-of-tables]]}. A comment given for a member of a
 * single-line inline table is omitted, which keeps the output readable for TOML 1.0.0 parsers. Not
 * thread-safe.
 */
public final class TomlDocument extends CstDocument<Cst.Doc> {
	TomlDocument(Cst.Doc cst, byte[] text) {
		super(cst, text);
	}

	/**
	 * Creates a new empty TOML document.
	 *
	 * @return empty {@link TomlDocument}
	 */
	public static TomlDocument empty() {
		return new TomlDocument(new Cst.Doc(), new byte[0]);
	}

	@Override
	public boolean has(DocPath path) {
		return CstNavigator.resolve(cst(), Objects.requireNonNull(path, "path")) != null;
	}

	@Override
	public String source(DocPath path) {
		CstNavigator.Target target = CstNavigator.requireTarget(cst(), Objects.requireNonNull(path, "path"));
		return target instanceof CstNavigator.ValueTarget node
				? Cst.render(node.value()) : CanonicalWriter.formatInline(valueAt(path));
	}

	@Override
	public Optional<String> attachedComment(DocPath path) {
		return CstEntryEditor.attachedComment(cst(), Objects.requireNonNull(path, "path"));
	}

	@Override
	protected Cst.Doc cst() {
		return super.cst();
	}

	@Override
	protected Cst.Doc parse(byte[] bytes) {
		return TomlParser.parse(bytes);
	}

	@Override
	protected byte[] render(Cst.Doc doc) {
		return Cst.render(doc);
	}

	@Override
	protected Value toValue(Cst.Doc doc) {
		return Cst.toTable(doc);
	}

	@Override
	protected Value valueAt(DocPath path) {
		return tree().get(path);
	}

	@Override
	protected void checkValue(Value value) {
		ValueTrees.validateAcyclicAndDepth(value, TomlParser.MAX_DEPTH, true);
		rejectNull(value);
	}

	private static void rejectNull(Value value) {
		if (value instanceof Value.Null) throw new EditException("TOML does not support null values");
		if (value instanceof Value.Obj table) table.members().values().forEach(TomlDocument::rejectNull);
		if (value instanceof Value.Arr array) array.elements().forEach(TomlDocument::rejectNull);
	}

	@Override
	protected void setAt(DocPath path, Value value) {
		CstEntryEditor.set(cst(), path, value);
	}

	@Override
	protected void setSourceAt(DocPath path, String source) {
		Cst.Val value;
		try {
			value = TomlParser.parseValue(source.getBytes(StandardCharsets.UTF_8));
		} catch (ParseFailure failure) {
			throw new EditException("not a TOML value: " + failure.error(), path, failure);
		}
		if (CstNavigator.requireTarget(cst(), path) instanceof CstNavigator.ValueTarget node) {
			node.setValue(value);
		} else {
			CstEntryEditor.set(cst(), path, Cst.toValue(value));
		}
	}

	@Override
	protected void insertAt(DocPath parent, String key, Value value, Comments comments) {
		CstEntryEditor.insertMember(cst(), parent, key, value, comments);
	}

	@Override
	protected void removeAt(DocPath path) {
		CstEntryEditor.removeMember(cst(), path);
	}

	@Override
	protected void renameAt(DocPath path, String key) {
		DocumentEditor.rename(cst(), path, path.parent().appended(key));
	}

	@Override
	protected void insertElementAt(DocPath path, int index, Value value) {
		CstNavigator.Target target = CstNavigator.requireTarget(cst(), path);
		if (target instanceof CstNavigator.ArrayOfTablesTarget tables) {
			CstSectionEditor.arrayOfTablesInsert(cst(), tables, index, value);
		} else {
			CstArrayEditor.arrayInsert(requireArray(target, path), index, value, CstEntryEditor.detectDocNewline(cst()), path);
		}
	}

	@Override
	protected void removeElementAt(DocPath path, int index) {
		CstNavigator.Target target = CstNavigator.requireTarget(cst(), path);
		if (target instanceof CstNavigator.ArrayOfTablesTarget tables) {
			CstSectionEditor.arrayOfTablesRemove(cst(), tables, index);
		} else {
			CstArrayEditor.arrayRemove(requireArray(target, path), index, path);
		}
	}

	@Override
	protected void setCommentAt(DocPath path, String comment) {
		CstEntryEditor.setComment(cst(), path, comment);
	}

	@Override
	protected void reconcileArray(DocPath path, Value.Arr current, Value.Arr model, ReconcilePolicy policy) {
		if (CstNavigator.requireTarget(cst(), path) instanceof CstNavigator.ArrayOfTablesTarget) {
			CstSectionEditor.reconcileArrayOfTables(cst(), path, current, model, policy,
					(table, have, want) -> reconcileMembers(table, have, want, policy));
		} else {
			super.reconcileArray(path, current, model, policy);
		}
	}

	@Override
	protected void addMissing(DocPath prefix, Value.Obj additions, Comments comments) {
		DocumentEditor.materialize(cst(), prefix, additions, comments);
	}

	@Override
	protected void move(DocPath from, DocPath to) {
		DocumentEditor.rename(cst(), from, to);
	}

	private static Cst.Arr requireArray(CstNavigator.Target target, DocPath path) {
		Cst.Arr array = target.asArray();
		if (array == null) throw new EditException("path is not an array: " + path, path);
		return array;
	}
}
