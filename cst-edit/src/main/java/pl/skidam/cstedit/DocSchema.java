package pl.skidam.cstedit;

import pl.skidam.cstedit.internal.ValueTrees;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;

/**
 * Describes the settings a config file has: their default values and the comments above them. Use it
 * to write a new file and to bring an existing one up to date.
 *
 * <p>A setting is declared with {@link Builder#field(DocPath, Value, String)}, and a section whose
 * keys are chosen by the user, such as {@code [groups.<name>]}, with
 * {@link Builder#dynamicTable(DocPath, DocSchema)}. The entries of such a section can have a schema of
 * their own, whose root comment goes above each entry.
 *
 * <p>A schema does not check values. Use {@link ValueReader} for typed reads, required keys, and
 * unknown keys.
 *
 * <p>Comments are added together with the values they describe. Existing values and their comments are
 * never given new comments, and the banner is only part of newly written files.
 */
public final class DocSchema {
	private final String banner;
	private final Node root;

	private DocSchema(String banner, Node root) {
		this.banner = banner;
		this.root = root;
	}

	/**
	 * Creates a new fluent {@link Builder}.
	 *
	 * @return new schema builder
	 */
	public static Builder builder() {
		return new Builder();
	}

	/**
	 * Returns all declared default values in declaration order. Changing the returned object does not
	 * change this schema.
	 *
	 * @return fresh copy of the default values
	 */
	public Value.Obj defaultTree() {
		Value.Obj rootTable = Value.obj();
		addDefaults(root, rootTable);
		return rootTable;
	}

	/**
	 * Returns the banner and all declared comments.
	 *
	 * @return comments of this schema
	 */
	public Comments comments() {
		Comments.Builder builder = Comments.builder();
		if (banner != null) builder.banner(banner);
		addCommentsTo(builder, DocPath.root());
		return builder.build();
	}

	/**
	 * Adds all declared comments to {@code builder}, with {@code prefix} in front of their paths. The
	 * root comment is added only when {@code prefix} is not the document root.
	 *
	 * @param builder destination comments builder
	 * @param prefix path prefix (use {@link DocPath#root()} for top-level)
	 */
	public void addCommentsTo(Comments.Builder builder, DocPath prefix) {
		Objects.requireNonNull(builder, "builder");
		Objects.requireNonNull(prefix, "prefix");
		addDeclaredComments(root, builder, prefix);
	}

	/**
	 * Writes a new file with the default values and declared comments.
	 *
	 * @param writer write method of a format, such as {@code TomlEdit::write}
	 * @return UTF-8 file content
	 */
	public byte[] write(BiFunction<Value.Obj, Comments, byte[]> writer) {
		return write(defaultTree(), writer);
	}

	/**
	 * Writes a new file with the values of {@code tree} and declared comments, including the comments
	 * of dynamic sections.
	 *
	 * @param tree values to write
	 * @param writer write method of a format, such as {@code TomlEdit::write}
	 * @return UTF-8 file content
	 */
	public byte[] write(Value.Obj tree, BiFunction<Value.Obj, Comments, byte[]> writer) {
		Objects.requireNonNull(tree, "tree");
		Objects.requireNonNull(writer, "writer");
		return writer.apply(tree, commentsFor(tree));
	}

	/**
	 * Adds every declared setting that {@code doc} lacks, with its default value and comments. Dynamic
	 * sections are left alone, because only {@link #apply(Document, Value.Obj)} knows their entries.
	 *
	 * @param doc document to complete
	 */
	public void ensureDefaults(Document doc) {
		ensureDefaults(doc, DocPath.root());
	}

	/**
	 * Works like {@link #ensureDefaults(Document)} for a schema that describes the section at
	 * {@code prefix}.
	 *
	 * @param doc document to complete
	 * @param prefix path of the section, created when missing
	 */
	public void ensureDefaults(Document doc, DocPath prefix) {
		Objects.requireNonNull(doc, "doc");
		Objects.requireNonNull(prefix, "prefix");
		doc.atomic(d -> {
			Value currentVal = d.get(prefix);
			if (currentVal != null && !(currentVal instanceof Value.Obj)) {
				throw new EditException("ancestor is not a table: " + prefix, prefix);
			}
			Value.Obj currentSub = currentVal instanceof Value.Obj table ? table : null;
			Planner plan = plan(currentSub, prefix, null);
			d.merge(prefix, plan.additions, plan.comments.build());
		});
	}

	/**
	 * Brings {@code doc} up to date with {@code model}:
	 * <ul>
	 *   <li>values the document already has are changed to those in {@code model};</li>
	 *   <li>declared settings the document lacks are added with their comments, using the value from
	 *       {@code model} or else the default;</li>
	 *   <li>dynamic sections that {@code model} contains end up with exactly its entries, each completed
	 *       with the defaults of the entry schema.</li>
	 * </ul>
	 *
	 * <p>Other keys of the document stay as they are. A key that only {@code model} has and that this
	 * schema does not declare is not added.
	 *
	 * @param doc document to update
	 * @param model wanted values
	 * @throws EditException if {@code model} contains itself, is nested too deeply, or does not fit the
	 *                       structure of the document
	 */
	public void apply(Document doc, Value.Obj model) {
		Objects.requireNonNull(doc, "doc");
		Objects.requireNonNull(model, "model");
		ValueTrees.validateAcyclicAndDepth(model, ValueTrees.DEFAULT_MAX_DEPTH, true);
		doc.atomic(d -> {
			Planner plan = plan(d.tree(), DocPath.root(), model);
			plan.removals.forEach(d::remove);
			Value.Obj wanted = existingOnly(d.tree(), model);
			mergeInto(wanted, plan.additions);
			d.merge(DocPath.root(), wanted, plan.comments.build());
		});
	}

	/** Returns the part of {@code model} whose keys {@code current} has. */
	private static Value.Obj existingOnly(Value.Obj current, Value.Obj model) {
		Value.Obj out = Value.obj();
		for (Map.Entry<String, Value> entry : current.members().entrySet()) {
			Value want = model.get(entry.getKey());
			if (want == null) continue;
			boolean nested = entry.getValue() instanceof Value.Obj && want instanceof Value.Obj;
			out.put(entry.getKey(), nested ? existingOnly((Value.Obj) entry.getValue(), (Value.Obj) want) : ValueTrees.deepCopy(want));
		}
		return out;
	}

	// ------------------------------------------------------------------ planning additions and removals

	private Planner plan(Value.Obj currentDoc, DocPath prefix, Value.Obj model) {
		Planner planner = new Planner();
		planner.plan(root, currentDoc, prefix, model);
		return planner;
	}

	private static final class Planner {
		private final List<DocPath> removals = new ArrayList<>();
		private final Value.Obj additions = Value.obj();
		private final Comments.Builder comments = Comments.builder();

		private void plan(Node root, Value.Obj currentDoc, DocPath prefix, Value.Obj model) {
			planNode(root, currentDoc, model, prefix, additions);
			if (currentDoc == null && !prefix.isRoot() && root.comment() != null && !additions.isEmpty()) {
				comments.put(prefix, root.comment());
			}
		}

		private void planNode(Node node, Value.Obj currentDoc, Value.Obj model, DocPath abs,
				Value.Obj additions) {
			for (Map.Entry<String, Node> entry : node.children().entrySet()) {
				String key = entry.getKey();
				Node child = entry.getValue();
				DocPath childAbs = abs.appended(key);
				Value docVal = currentDoc == null ? null : currentDoc.get(key);
				Value modelVal = model == null ? null : model.get(key);

				if (child.dynamic()) {
					if (modelVal != null) {
						planDynamic(child, key, docVal, modelVal, childAbs, additions);
					}
					continue;
				}

				if (child.defaultValue() != null) {
					if (docVal == null) {
						Value source = modelVal != null ? modelVal : child.defaultValue();
						if (child.comment() != null) comments.put(childAbs, child.comment());
						Value base = (child.hasChildren() && source instanceof Value.Obj sourceTbl)
								? planRefinedTableDefault(child, sourceTbl,
										modelVal instanceof Value.Obj mt ? mt : null, childAbs)
								: ValueTrees.deepCopy(source);
						additions.put(key, base);
					} else if (child.hasChildren()) {
						if (!(docVal instanceof Value.Obj) && modelVal instanceof Value.Obj modelSub) {
							removals.add(childAbs);
							if (child.comment() != null) comments.put(childAbs, child.comment());
							additions.put(key, planRefinedTableDefault(child, modelSub, modelSub, childAbs));
						} else {
							planChildrenIntoExisting(child, key, docVal, modelVal, childAbs, additions);
						}
					}
					continue;
				}

				if (child.hasChildren()) {
					if (docVal == null) {
						Value.Obj childAdditions = Value.obj();
						planNode(child, null, modelVal instanceof Value.Obj mt ? mt : null, childAbs, childAdditions);
						if (!childAdditions.isEmpty()) {
							if (child.comment() != null) comments.put(childAbs, child.comment());
							additions.put(key, childAdditions);
						}
					} else if (!(docVal instanceof Value.Obj) && modelVal instanceof Value.Obj modelSub) {
						Value.Obj childAdditions = Value.obj();
						planNode(child, null, modelSub, childAbs, childAdditions);
						if (!childAdditions.isEmpty()) {
							removals.add(childAbs);
							if (child.comment() != null) comments.put(childAbs, child.comment());
							additions.put(key, childAdditions);
						}
					} else {
						planChildrenIntoExisting(child, key, docVal, modelVal, childAbs, additions);
					}
				}
			}
		}

		private Value.Obj planRefinedTableDefault(Node child, Value.Obj sourceTbl,
				Value.Obj modelTbl, DocPath childAbs) {
			Value.Obj baseTbl = Value.obj();
			planDynamicEntryModelMembers(child, null, sourceTbl, childAbs, baseTbl);
			Value.Obj refined = Value.obj();
			if (modelTbl != null) {
				// Model values take precedence; child fields fill only keys absent from the model.
				planNode(child, baseTbl, modelTbl, childAbs, refined);
				mergeInto(baseTbl, refined);
			} else {
				// No model: child field defaults refine/override keys from the parent's table default.
				planNode(child, null, null, childAbs, refined);
				mergeOverwrite(baseTbl, refined);
			}
			return baseTbl;
		}

		private void planChildrenIntoExisting(Node child, String key, Value docVal, Value modelVal,
				DocPath childAbs, Value.Obj additions) {
			Value.Obj modelSub = modelVal instanceof Value.Obj mt ? mt : null;
			if (!(docVal instanceof Value.Obj docSub)) {
				if (addsDescendant(child, modelSub)) {
					throw new EditException("ancestor is not a table: " + childAbs, childAbs);
				}
				return;
			}
			Value.Obj childAdditions = Value.obj();
			planNode(child, docSub, modelSub, childAbs, childAdditions);
			if (!childAdditions.isEmpty()) {
				additions.put(key, childAdditions);
			}
		}

		private void planDynamic(Node node, String key, Value docVal, Value modelVal, DocPath abs,
				Value.Obj additions) {
			if (!(modelVal instanceof Value.Obj modelMap)) {
				throw new EditException("dynamic table model must be a table: " + abs, abs);
			}
			Value.Obj docMap;
			if (docVal == null) {
				docMap = null;
			} else if (docVal instanceof Value.Obj table) {
				docMap = table;
			} else {
				removals.add(abs);
				docMap = null;
			}

			if (docMap != null) {
				for (String existingKey : docMap.members().keySet()) {
					if (!modelMap.containsKey(existingKey)) {
						removals.add(abs.appended(existingKey));
					}
				}
			}

			DocSchema entrySchema = node.entrySchema();
			Value.Obj mapAdditions = Value.obj();

			for (Map.Entry<String, Value> entry : modelMap.members().entrySet()) {
				String entryKey = entry.getKey();
				Value entryModelVal = entry.getValue();
				DocPath entryAbs = abs.appended(entryKey);
				if (!(entryModelVal instanceof Value.Obj entryModel)) {
					throw new EditException("dynamic table entry must be a table: " + entryAbs, entryAbs);
				}
				Value docEntryVal = docMap == null ? null : docMap.get(entryKey);
				Value.Obj docEntry;
				if (docEntryVal == null) {
					docEntry = null;
				} else if (docEntryVal instanceof Value.Obj table) {
					docEntry = table;
				} else {
					removals.add(entryAbs);
					docEntry = null;
				}
				Value.Obj entryAdditions = Value.obj();

				planDynamicEntryModelMembers(entrySchema == null ? null : entrySchema.root,
						docEntry, entryModel, entryAbs, entryAdditions);

				if (entrySchema != null) {
					Value.Obj effectiveDoc = mergeView(docEntry, entryAdditions);
					Value.Obj schemaAdditions = Value.obj();
					planNode(entrySchema.root, effectiveDoc, entryModel, entryAbs, schemaAdditions);
					mergeInto(entryAdditions, schemaAdditions);
				}

				if (docEntry == null) {
					if (entrySchema != null && entrySchema.root.comment() != null) {
						comments.put(entryAbs, entrySchema.root.comment());
					}
					mapAdditions.put(entryKey, entryAdditions);
				} else if (!entryAdditions.isEmpty()) {
					mapAdditions.put(entryKey, entryAdditions);
				}
			}

			if (!mapAdditions.isEmpty()) {
				if (docMap == null && node.comment() != null) {
					comments.put(abs, node.comment());
				}
				additions.put(key, mapAdditions);
			}
		}

		private void planDynamicEntryModelMembers(Node schemaNode, Value.Obj docTable, Value.Obj modelTable,
				DocPath abs, Value.Obj outAdditions) {
			for (Map.Entry<String, Value> entry : modelTable.members().entrySet()) {
				String key = entry.getKey();
				Value value = entry.getValue();
				Node schemaChild = schemaNode == null ? null : schemaNode.children().get(key);
				if (schemaChild != null && schemaChild.dynamic()) {
					continue;
				}
				DocPath childAbs = abs.appended(key);
				Value docVal = docTable == null ? null : docTable.get(key);
				if (docVal == null) {
					if (schemaChild != null && schemaChild.comment() != null) {
						comments.put(childAbs, schemaChild.comment());
					}
					if (value instanceof Value.Obj modelSub && schemaChild != null && schemaChild.hasChildren()) {
						Value.Obj childAdditions = Value.obj();
						planDynamicEntryModelMembers(schemaChild, null, modelSub, childAbs, childAdditions);
						outAdditions.put(key, childAdditions);
					} else {
						outAdditions.put(key, ValueTrees.deepCopy(value));
					}
				} else if (docVal instanceof Value.Obj docSub && value instanceof Value.Obj modelSub) {
					Value.Obj childAdditions = Value.obj();
					planDynamicEntryModelMembers(schemaChild, docSub, modelSub, childAbs, childAdditions);
					if (!childAdditions.isEmpty()) {
						outAdditions.put(key, childAdditions);
					}
				} else if (!(docVal instanceof Value.Obj) && value instanceof Value.Obj modelSub) {
					removals.add(childAbs);
					if (schemaChild != null && schemaChild.comment() != null) {
						comments.put(childAbs, schemaChild.comment());
					}
					Value.Obj childAdditions = Value.obj();
					planDynamicEntryModelMembers(schemaChild, null, modelSub, childAbs, childAdditions);
					outAdditions.put(key, childAdditions);
				}
			}
		}
	}

	private static boolean addsDescendant(Node node, Value.Obj model) {
		for (Map.Entry<String, Node> entry : node.children().entrySet()) {
			Node child = entry.getValue();
			Value modelVal = model == null ? null : model.get(entry.getKey());
			if (child.dynamic()) {
				if (modelVal != null) return true;
			} else if (child.defaultValue() != null) {
				return true;
			} else if (child.hasChildren()
					&& addsDescendant(child, modelVal instanceof Value.Obj mt ? mt : null)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Builds the effective post-addition view of an existing dynamic entry so {@code entrySchema}
	 * skips defaults already supplied by either {@code existing} or {@code additions} (from the
	 * model). Uses a fresh copy so {@code entryAdditions} cannot alias {@code view}.
	 */
	private static Value.Obj mergeView(Value.Obj existing, Value.Obj additions) {
		if (existing == null) return additions;
		if (additions.isEmpty()) return existing;
		Value.Obj view = (Value.Obj) ValueTrees.deepCopy(existing);
		mergeOverwrite(view, (Value.Obj) ValueTrees.deepCopy(additions));
		return view;
	}

	private static void mergeInto(Value.Obj target, Value.Obj source) {
		for (Map.Entry<String, Value> entry : source.members().entrySet()) {
			String key = entry.getKey();
			Value srcVal = entry.getValue();
			Value dstVal = target.get(key);
			if (dstVal == null) {
				target.put(key, srcVal);
			} else if (dstVal instanceof Value.Obj dstTbl && srcVal instanceof Value.Obj srcTbl) {
				mergeInto(dstTbl, srcTbl);
			}
		}
	}

	private static void mergeOverwrite(Value.Obj target, Value.Obj source) {
		for (Map.Entry<String, Value> entry : source.members().entrySet()) {
			String key = entry.getKey();
			Value srcVal = entry.getValue();
			Value dstVal = target.get(key);
			if (dstVal instanceof Value.Obj dstTbl && srcVal instanceof Value.Obj srcTbl) {
				mergeOverwrite(dstTbl, srcTbl);
			} else {
				target.put(key, srcVal);
			}
		}
	}

	// ------------------------------------------------------------------ comments & defaults

	private Comments commentsFor(Value.Obj model) {
		Comments.Builder builder = Comments.builder();
		if (banner != null) builder.banner(banner);
		addCommentsTo(builder, DocPath.root());
		addDynamicComments(root, model, DocPath.root(), builder);
		return builder.build();
	}

	private static void addDynamicComments(Node node, Value.Obj model, DocPath path, Comments.Builder builder) {
		for (Map.Entry<String, Node> entry : node.children().entrySet()) {
			Node child = entry.getValue();
			Value modelValue = model.get(entry.getKey());
			DocPath childPath = path.appended(entry.getKey());
			if (child.dynamic()) {
				if (child.entrySchema() == null || !(modelValue instanceof Value.Obj map)) continue;
				for (Map.Entry<String, Value> mapEntry : map.members().entrySet()) {
					if (!(mapEntry.getValue() instanceof Value.Obj entryTable)) continue;
					DocPath entryPath = childPath.appended(mapEntry.getKey());
					child.entrySchema().addCommentsTo(builder, entryPath);
					addDynamicComments(child.entrySchema().root, entryTable, entryPath, builder);
				}
			} else if (child.hasChildren() && modelValue instanceof Value.Obj table) {
				addDynamicComments(child, table, childPath, builder);
			}
		}
	}

	private static void addDeclaredComments(Node node, Comments.Builder builder, DocPath path) {
		String comment = node.comment();
		if (comment != null && !path.isRoot()) builder.put(path, comment);
		for (Map.Entry<String, Node> entry : node.children().entrySet()) {
			addDeclaredComments(entry.getValue(), builder, path.appended(entry.getKey()));
		}
	}

	private static void addDefaults(Node node, Value.Obj target) {
		for (Map.Entry<String, Node> entry : node.children().entrySet()) {
			Node child = entry.getValue();
			Value value;
			if (child.defaultValue() != null) {
				value = ValueTrees.deepCopy(child.defaultValue());
				if (child.hasChildren() && value instanceof Value.Obj table) {
					addDefaults(child, table);
				}
			} else if (child.hasChildren()) {
				if (target.get(entry.getKey()) instanceof Value.Obj existingSub) {
					addDefaults(child, existingSub);
					continue;
				}
				Value.Obj sub = Value.obj();
				addDefaults(child, sub);
				if (sub.isEmpty()) continue;
				value = sub;
			} else {
				continue;
			}
			target.put(entry.getKey(), value);
		}
	}

	private int maxDepth() {
		return maxDepth(root);
	}

	private static int maxDepth(Node node) {
		int max = 0;
		for (Node child : node.children().values()) {
			int childDepth = 1 + (child.dynamic()
					? 1 + (child.entrySchema() != null ? child.entrySchema().maxDepth() : 0)
					: maxDepth(child));
			if (childDepth > max) max = childDepth;
		}
		return max;
	}

	private static void requireKeyOnlyPath(DocPath path, boolean allowRoot) {
		Objects.requireNonNull(path, "path");
		if (path.isRoot()) {
			if (allowRoot) return;
			throw new IllegalArgumentException("schema path must not be root");
		}
		if (path.size() > ValueTrees.DEFAULT_MAX_DEPTH) {
			throw new IllegalArgumentException("key nesting exceeds " + ValueTrees.DEFAULT_MAX_DEPTH);
		}
		for (DocPath.Segment segment : path.segments()) {
			if (!(segment instanceof DocPath.Segment.Key)) {
				throw new IllegalArgumentException("schema path must contain only key segments: " + path);
			}
		}
	}

	private static final class Node {
		private final Value defaultValue;
		private final String comment;
		private final boolean dynamic;
		private final DocSchema entrySchema;
		private final Map<String, Node> children;

		private Node(Value defaultValue, String comment, boolean dynamic, DocSchema entrySchema,
				Map<String, Node> children) {
			this.defaultValue = defaultValue;
			this.comment = comment;
			this.dynamic = dynamic;
			this.entrySchema = entrySchema;
			this.children = children;
		}

		private Value defaultValue() {
			return defaultValue;
		}

		private String comment() {
			return comment;
		}

		private boolean dynamic() {
			return dynamic;
		}

		private DocSchema entrySchema() {
			return entrySchema;
		}

		private Map<String, Node> children() {
			return children;
		}

		private boolean hasChildren() {
			return !children.isEmpty();
		}
	}

	/** Fluent builder for {@link DocSchema}. */
	public static final class Builder {
		private String banner;
		private final BuilderNode root = new BuilderNode();

		/** Creates an empty schema builder. */
		public Builder() {}

		/**
		 * Sets the top-of-file banner comment.
		 *
		 * @param banner banner text, or {@code null} for none
		 * @return this builder
		 */
		public Builder banner(String banner) {
			this.banner = banner;
			return this;
		}

		/**
		 * Declares a field with a default value and no comment.
		 *
		 * @param path key-only path to the field
		 * @param defaultValue default value
		 * @return this builder
		 */
		public Builder field(DocPath path, Value defaultValue) {
			return field(path, defaultValue, null);
		}

		/**
		 * Declares a field with a default value and an optional attached comment. Each path may be
		 * declared once. A table default may be refined by more specific field declarations below
		 * the same path; a non-table default may not have nested fields.
		 *
		 * @param path key-only path to the field
		 * @param defaultValue default value
		 * @param comment optional attached comment text, or {@code null}
		 * @return this builder
		 */
		public Builder field(DocPath path, Value defaultValue, String comment) {
			requireKeyOnlyPath(path, false);
			Objects.requireNonNull(defaultValue, "defaultValue");
			ValueTrees.validateAcyclicAndDepth(defaultValue, path.size(), ValueTrees.DEFAULT_MAX_DEPTH, false);
			requireNoDynamicAncestor(path, true);
			BuilderNode existing = findNode(path);
			if (existing != null) {
				if (existing.defaultValue != null) throw new IllegalArgumentException("field already declared: " + path);
				if (existing.hasChildren() && !(defaultValue instanceof Value.Obj)) {
					throw new IllegalArgumentException("field with non-table default cannot have nested fields: " + path);
				}
			}
			BuilderNode node = existing != null ? existing : nodeAt(path);
			node.defaultValue = ValueTrees.deepCopy(defaultValue);
			if (comment != null) node.comment = comment;
			return this;
		}

		/**
		 * Declares a comment for a section header or field path without attaching a default value.
		 * The root comment of an entry schema goes above each entry; use {@link #banner(String)} for a
		 * comment at the top of the file. Declaring a comment again replaces the earlier one.
		 *
		 * @param path key-only path to the table/section/field, or {@link DocPath#root()} for a
		 *             sub-schema root comment
		 * @param comment comment text
		 * @return this builder
		 */
		public Builder comment(DocPath path, String comment) {
			requireKeyOnlyPath(path, true);
			Objects.requireNonNull(comment, "comment");
			requireNoDynamicAncestor(path, false);
			nodeAt(path).comment = comment;
			return this;
		}

		/**
		 * Declares a section whose keys are chosen by the user, for example {@code [groups.<name>]},
		 * without a schema for its entries.
		 *
		 * @param path key-only path of the section that holds the entries
		 * @return this builder
		 */
		public Builder dynamicTable(DocPath path) {
			return dynamicTable(path, null);
		}

		/**
		 * Declares a section whose keys are chosen by the user. The entry schema supplies the defaults
		 * and comments of every entry, and its root comment goes above the entry itself.
		 *
		 * <p>A path can be registered only once and cannot overlap declared fields.
		 *
		 * @param path key-only path of the section that holds the entries
		 * @param entrySchema schema of one entry, or {@code null}
		 * @return this builder
		 */
		public Builder dynamicTable(DocPath path, DocSchema entrySchema) {
			requireKeyOnlyPath(path, false);
			int entryDepth = entrySchema == null ? 0 : entrySchema.maxDepth();
			if (path.size() + 1 + entryDepth > ValueTrees.DEFAULT_MAX_DEPTH) {
				throw new IllegalArgumentException("key nesting exceeds " + ValueTrees.DEFAULT_MAX_DEPTH);
			}
			requireNoDynamicAncestor(path, false);
			BuilderNode existing = findNode(path);
			if (existing != null) {
				if (existing.dynamic) throw new IllegalArgumentException("dynamic table already declared: " + path);
				if (existing.defaultValue != null) throw new IllegalArgumentException("dynamic table conflicts with a field default: " + path);
				if (existing.hasChildren()) throw new IllegalArgumentException("dynamic table conflicts with nested field declarations: " + path);
			}
			BuilderNode node = existing != null ? existing : nodeAt(path);
			node.dynamic = true;
			node.entrySchema = entrySchema;
			return this;
		}

		/**
		 * Builds an immutable {@link DocSchema}.
		 *
		 * @return built {@link DocSchema}
		 */
		public DocSchema build() {
			return new DocSchema(banner, root.freeze());
		}

		private BuilderNode findNode(DocPath path) {
			BuilderNode current = root;
			for (DocPath.Segment segment : path.segments()) {
				current = current.children.get(((DocPath.Segment.Key) segment).name());
				if (current == null) return null;
			}
			return current;
		}

		private BuilderNode nodeAt(DocPath path) {
			BuilderNode current = root;
			for (DocPath.Segment segment : path.segments()) {
				current = current.children.computeIfAbsent(((DocPath.Segment.Key) segment).name(), unused -> new BuilderNode());
			}
			return current;
		}

		private void requireNoDynamicAncestor(DocPath path, boolean includeTarget) {
			BuilderNode current = root;
			List<DocPath.Segment> segments = path.segments();
			for (int i = 0; i < segments.size(); i++) {
				BuilderNode next = current.children.get(((DocPath.Segment.Key) segments.get(i)).name());
				if (next == null) return;
				boolean last = i == segments.size() - 1;
				if (next.dynamic && (includeTarget || !last)) {
					throw new IllegalArgumentException("schema path must not enter a dynamic table: " + path);
				}
				if (!last && next.defaultValue != null && !(next.defaultValue instanceof Value.Obj)) {
					throw new IllegalArgumentException("schema path passes through a non-table default: " + path);
				}
				current = next;
			}
		}

		private static final class BuilderNode {
			private final LinkedHashMap<String, BuilderNode> children = new LinkedHashMap<>();
			private Value defaultValue;
			private String comment;
			private boolean dynamic;
			private DocSchema entrySchema;

			private boolean hasChildren() {
				return !children.isEmpty();
			}

			private Node freeze() {
				LinkedHashMap<String, Node> frozenChildren = new LinkedHashMap<>(children.size());
				for (Map.Entry<String, BuilderNode> entry : children.entrySet()) {
					frozenChildren.put(entry.getKey(), entry.getValue().freeze());
				}
				Value frozenDefault = defaultValue == null ? null : ValueTrees.deepCopy(defaultValue);
				return new Node(frozenDefault, comment, dynamic, entrySchema, Collections.unmodifiableMap(frozenChildren));
			}
		}
	}
}
