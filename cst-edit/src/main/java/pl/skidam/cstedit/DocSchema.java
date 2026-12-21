package pl.skidam.cstedit;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Declarative schema of defaults and comments for fresh canonical generation and lossless
 * convergence of existing {@link Document}s.
 *
 * <p>A schema is an immutable tree of keyed nodes. Each node can carry a default value, a comment
 * used both for canonical output and when the value or section is materialized, and a dynamic
 * map-of-tables entry schema ({@link Builder#dynamicTable(DocPath, DocSchema)}).
 *
 * <p>A {@code DocSchema} can describe a full document (with an optional top-of-file banner) or a
 * reusable sub-table, such as a single dynamic section entry. The {@code prefix} overloads
 * {@link #ensureDefaults(Document, DocPath)} and {@link #addCommentsTo(Comments.Builder, DocPath)}
 * apply a sub-schema manually at a known path. A root-path comment on a sub-schema is emitted above
 * the section header where that schema is attached, so dynamic entry headers and materialized
 * sub-schema headers can be documented.
 *
 * <p>This type declares defaults, comments, and dynamic shape; it is not a validator. Use
 * {@link ValueReader} for typed reads, required-key checks, and unknown-key reporting.
 *
 * <p>Banners are part of canonical generation only and are never prepended to an existing document.
 * During {@link #ensureDefaults(Document)} and {@link #apply(Document, Value.Obj, ReconcilePolicy)},
 * declared field and section comments are attached whenever the corresponding value or section is
 * newly materialized; existing nodes and their comments are never replaced or retrofitted.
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
	 * Returns a fresh {@link Value.Obj} populated with all declared default values in
	 * declaration order. Mutating the returned table does not affect this schema.
	 *
	 * @return default semantic table
	 */
	public Value.Obj defaultTree() {
		Value.Obj rootTable = Value.obj();
		addDefaults(root, rootTable);
		return rootTable;
	}

	/**
	 * Builds a {@link Comments} specification containing this schema's banner, section comments,
	 * and field comments.
	 *
	 * @return immutable {@link Comments}
	 */
	public Comments comments() {
		Comments.Builder builder = Comments.builder();
		if (banner != null) builder.banner(banner);
		addCommentsTo(builder, DocPath.root());
		return builder.build();
	}

	/**
	 * Appends all comments declared in this schema to {@code builder}, prefixed with {@code prefix}.
	 * A root-path comment is appended only when {@code prefix} is not the document root, which is
	 * what makes it usable as a dynamic entry header comment.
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
	 * Generates canonical bytes for {@link #defaultTree()} with this schema's comments.
	 *
	 * @param serializer canonical format serializer
	 * @return UTF-8 canonical bytes
	 */
	public byte[] canonical(CanonicalSerializer serializer) {
		Objects.requireNonNull(serializer, "serializer");
		Value.Obj model = defaultTree();
		return serializer.serialize(model, commentsFor(model));
	}

	/**
	 * Generates canonical bytes for {@code model} with this schema's comments, including
	 * entry comments declared by {@link Builder#dynamicTable(DocPath, DocSchema)}.
	 *
	 * @param model root table to serialize
	 * @param serializer canonical format serializer
	 * @return UTF-8 canonical bytes
	 */
	public byte[] canonical(Value.Obj model, CanonicalSerializer serializer) {
		Objects.requireNonNull(serializer, "serializer");
		Objects.requireNonNull(model, "model");
		return serializer.serialize(model, commentsFor(model));
	}

	/**
	 * Generates canonical text for {@link #defaultTree()} with this schema's comments.
	 *
	 * @param serializer canonical format serializer
	 * @return canonical text
	 */
	public String canonicalString(CanonicalSerializer serializer) {
		Objects.requireNonNull(serializer, "serializer");
		Value.Obj model = defaultTree();
		return new String(serializer.serialize(model, commentsFor(model)), StandardCharsets.UTF_8);
	}

	/**
	 * Generates canonical text for {@code model} with this schema's comments, including
	 * entry comments declared by {@link Builder#dynamicTable(DocPath, DocSchema)}.
	 *
	 * @param model root table to serialize
	 * @param serializer canonical format serializer
	 * @return canonical text
	 */
	public String canonicalString(Value.Obj model, CanonicalSerializer serializer) {
		Objects.requireNonNull(serializer, "serializer");
		Objects.requireNonNull(model, "model");
		return new String(serializer.serialize(model, commentsFor(model)), StandardCharsets.UTF_8);
	}

	/**
	 * Materializes every declared field that is absent from {@code doc} with its default value and
	 * declared field/section comments. Existing fields, sections, and their comments are left
	 * untouched. Dynamic sections are only materialized by
	 * {@link #apply(Document, Value.Obj, ReconcilePolicy)} because they need a model to define
	 * their entries.
	 *
	 * @param doc target document
	 */
	public void ensureDefaults(Document doc) {
		ensureDefaults(doc, DocPath.root());
	}

	/**
	 * Atomically materializes every declared field that is absent under {@code prefix} in {@code doc}
	 * with its default value and declared field/section comments. Existing fields, sections, and
	 * their comments are left untouched. Dynamic sections are not materialized by this method.
	 *
	 * @param doc target document
	 * @param prefix path prefix for this schema
	 */
	public void ensureDefaults(Document doc, DocPath prefix) {
		Objects.requireNonNull(doc, "doc");
		Objects.requireNonNull(prefix, "prefix");
		doc.atomic(d -> {
			Value currentVal = doc.tree().get(prefix);
			if (currentVal != null && !(currentVal instanceof Value.Obj)) {
				throw new EditException("ancestor is not a table: " + prefix, prefix);
			}
			Value.Obj currentSub = currentVal instanceof Value.Obj table ? table : null;
			Planner plan = plan(currentSub, prefix, null, ReconcilePolicy.INSERT_ONLY);
			d.materialize(prefix, plan.additions, plan.comments.build());
		});
	}

	/**
	 * Atomically converges {@code doc} toward {@code model} and this schema:
	 * <ul>
	 *   <li>existing values and arrays are reconciled with {@code DocumentEditor.reconcile};</li>
	 *   <li>missing declared fields take the model value when present, otherwise the schema default,
	 *       with declared field and section comments on newly materialized nodes;</li>
	 *   <li>a dynamic section is managed only when {@code model} contains its path. Entries absent
	 *       from the model are removed under {@link ReconcilePolicy#SYNC} and preserved under
	 *       {@link ReconcilePolicy#INSERT_ONLY}; entries present in the model receive missing model
	 *       members and entry-schema defaults.</li>
	 * </ul>
	 *
	 * <p>Keys present only in {@code model} are not inserted outside dynamic sections; declare them
	 * as schema fields or materialize them explicitly with {@link Document#ensure}. Extra document
	 * keys are never removed, except stale dynamic entries under {@link ReconcilePolicy#SYNC}.
	 *
	 * @param doc target document
	 * @param model updated semantic model
	 * @param policy reconciliation strategy
	 * @throws EditException if {@code model} contains a cycle, exceeds the maximum nesting
	 *                           depth, or conflicts with the document structure
	 */
	public void apply(Document doc, Value.Obj model, ReconcilePolicy policy) {
		Objects.requireNonNull(doc, "doc");
		Objects.requireNonNull(model, "model");
		Objects.requireNonNull(policy, "policy");
		ValueTrees.validateAcyclicAndDepth(model, ValueTrees.DEFAULT_MAX_DEPTH, true);
		doc.atomic(d -> {
			Value.Obj before = doc.tree();
			Planner plan = plan(before, DocPath.root(), model, policy);
			for (DocPath removal : plan.removals) {
				d.remove(removal);
			}
			d.reconcile(model, policy);
			d.materialize(DocPath.root(), plan.additions, plan.comments.build());
		});
	}

	// ------------------------------------------------------------------ pure convergence planner

	private Planner plan(Value.Obj currentDoc, DocPath prefix, Value.Obj model, ReconcilePolicy policy) {
		Planner planner = new Planner(policy);
		planner.plan(root, currentDoc, prefix, model);
		return planner;
	}

	private static final class Planner {
		private final ReconcilePolicy policy;
		private final List<DocPath> removals = new ArrayList<>();
		private final Value.Obj additions = Value.obj();
		private final Comments.Builder comments = Comments.builder();

		private Planner(ReconcilePolicy policy) {
			this.policy = policy;
		}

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
				if (hasMaterializableDescendant(child, modelSub)) {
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

			if (policy == ReconcilePolicy.SYNC && docMap != null) {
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

			// Entries preserved by INSERT_ONLY still receive declared entry-schema defaults and comments.
			if (entrySchema != null && policy != ReconcilePolicy.SYNC && docMap != null) {
				for (Map.Entry<String, Value> existing : docMap.members().entrySet()) {
					String existingKey = existing.getKey();
					if (modelMap.containsKey(existingKey) || !(existing.getValue() instanceof Value.Obj existingEntry)) {
						continue;
					}
					DocPath entryAbs = abs.appended(existingKey);
					Value.Obj entryAdditions = Value.obj();
					planNode(entrySchema.root, existingEntry, existingEntry, entryAbs, entryAdditions);
					if (!entryAdditions.isEmpty()) {
						mapAdditions.put(existingKey, entryAdditions);
					}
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

	private static boolean hasMaterializableDescendant(Node node, Value.Obj model) {
		for (Map.Entry<String, Node> entry : node.children().entrySet()) {
			Node child = entry.getValue();
			Value modelVal = model == null ? null : model.get(entry.getKey());
			if (child.dynamic()) {
				if (modelVal != null) return true;
			} else if (child.defaultValue() != null) {
				return true;
			} else if (child.hasChildren()
					&& hasMaterializableDescendant(child, modelVal instanceof Value.Obj mt ? mt : null)) {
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

	// ------------------------------------------------------------------ canonical comments & defaults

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
		 * A root-path comment documents the header of a sub-schema when it is attached as a dynamic
		 * entry or materialized at a non-root prefix; top-level document comments belong in
		 * {@link #banner(String)}. Repeated declarations for the same path replace the earlier
		 * comment.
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
		 * Declares a dynamic map-of-tables section (for example {@code [groups.<id>]}) without an
		 * entry schema. On {@link DocSchema#apply(Document, Value.Obj, ReconcilePolicy)}
		 * entries present in the model are inserted, missing members of existing entries are added,
		 * and under {@link ReconcilePolicy#SYNC} entries absent from the model are removed. A model
		 * that does not contain this path leaves the document section untouched.
		 *
		 * @param path key-only path to the parent map table
		 * @return this builder
		 */
		public Builder dynamicTable(DocPath path) {
			return dynamicTable(path, null);
		}

		/**
		 * Declares a dynamic map-of-tables section with an optional per-entry schema. The entry
		 * schema supplies defaults and comments for every entry in the model; an entry's section
		 * header uses the entry schema's root comment. Under {@link ReconcilePolicy#INSERT_ONLY},
		 * entries absent from the model are preserved and still receive entry-schema defaults.
		 *
		 * <p>A path may be registered only once, and may not overlap declared fields.
		 *
		 * @param path key-only path to the parent map table
		 * @param entrySchema optional entry schema for defaults and comments, or {@code null}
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
