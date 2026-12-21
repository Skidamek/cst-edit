package pl.skidam.cstedit;

import java.util.Optional;
import java.util.function.Consumer;

/**
 * Format-neutral lossless concrete syntax tree (CST) document.
 *
 * <p>Every mutating operation is atomic: if an invalid argument, unsupported value type, or invalid
 * path throws {@link EditException}, the document's bytes and tree remain unchanged. Multiple
 * operations can be grouped into one atomic transaction with {@link #atomic(Consumer)}. Edited
 * output is parsed again before it is accepted, so it always reads back as the data that was written.
 * Implementations are not thread-safe.
 */
public interface Document {

	/**
	 * Returns the current document bytes, exact.
	 *
	 * @return UTF-8 document bytes
	 */
	byte[] text();

	/**
	 * Returns the current document decoded as a UTF-8 {@link String}.
	 *
	 * @return exact document text
	 */
	String textString();

	/**
	 * Returns the semantic root object/table derived from the CST as a fresh copy.
	 *
	 * @return semantic root {@link Value.Obj}
	 */
	Value.Obj tree();

	/**
	 * Returns a typed {@link ValueReader} over a fresh semantic snapshot of this document.
	 *
	 * @return root {@link ValueReader}
	 */
	default ValueReader reader() {
		return ValueReader.of(tree());
	}

	/**
	 * Returns {@code true} if {@code path} resolves to an existing node in this document.
	 *
	 * @param path target path
	 * @return {@code true} when present
	 */
	boolean has(DocPath path);

	/**
	 * Executes multiple edits against this document as a single atomic transaction. If {@code edits}
	 * throws any {@link RuntimeException} or {@link Error}, all changes made within the block are
	 * rolled back so the document stays byte-for-byte unchanged.
	 *
	 * @param edits batch of document mutations
	 */
	void atomic(Consumer<Document> edits);

	/**
	 * Replaces the value at {@code path}, preserving surrounding formatting and comments.
	 *
	 * @param path existing target path (non-root)
	 * @param value replacement value
	 */
	void set(DocPath path, Value value);

	/**
	 * Returns the source text of the value at {@code path}, spelled exactly as the document has it.
	 * A table spread over TOML section headers is returned in its inline form.
	 *
	 * @param path existing target path (non-root)
	 * @return source text of the value
	 */
	String source(DocPath path);

	/**
	 * Replaces the value at {@code path} with one value given as source text, keeping its spelling.
	 * JSON text using syntax this document's dialect lacks is respelled in that dialect.
	 *
	 * @param path existing target path (non-root)
	 * @param source source text of exactly one value, as returned by {@link #source(DocPath)}
	 */
	void setSource(DocPath path, String source);

	/**
	 * Inserts {@code value} into the array at {@code path} before {@code index}
	 * ({@code index == size} appends).
	 *
	 * @param path path to an existing array
	 * @param index insertion index in {@code [0, size]}
	 * @param value element to insert
	 */
	void arrayInsert(DocPath path, int index, Value value);

	/**
	 * Removes the element at {@code index} from the array at {@code path}.
	 *
	 * @param path path to an existing array
	 * @param index element index in {@code [0, size)}
	 */
	void arrayRemove(DocPath path, int index);

	/**
	 * Reads the contiguous attached comment block above {@code path}, if any.
	 *
	 * @param path target path
	 * @return optional comment text
	 */
	Optional<String> attachedComment(DocPath path);

	/**
	 * Sets or removes ({@code comment == null}) the attached comment block above {@code path}.
	 *
	 * @param path existing target path
	 * @param comment new comment text, or {@code null} to remove
	 */
	void setComment(DocPath path, String comment);

	/**
	 * Inserts a new member into {@code parentPath} with an optional attached comment.
	 *
	 * @param parentPath path to an existing object/table (or {@link DocPath#root()})
	 * @param key member key name
	 * @param value member value
	 * @param comment optional attached comment text, or {@code null}
	 */
	void insertMember(DocPath parentPath, String key, Value value, String comment);

	/**
	 * Removes an existing member at {@code path}.
	 *
	 * @param path existing member path
	 */
	void removeMember(DocPath path);

	/**
	 * Aligns existing document members with {@code model}. Unknown keys stay untouched; absent keys
	 * are not added.
	 *
	 * @param model target semantic root object
	 * @param policy array reconciliation strategy
	 */
	void reconcile(Value.Obj model, ReconcilePolicy policy);

	/**
	 * Materializes {@code path} with {@code defaultValue} and optional {@code comment} if absent;
	 * no-op if present.
	 *
	 * @param path target member path
	 * @param defaultValue value to insert when absent
	 * @param comment optional attached comment text, or {@code null}
	 */
	void ensure(DocPath path, Value defaultValue, String comment);

	/**
	 * Additively materializes {@code additions} under {@code prefix}, attaching any comments from
	 * {@code comments} onto newly created nodes without overwriting existing entries.
	 *
	 * @param prefix target object prefix (use {@link DocPath#root()} for root)
	 * @param additions members to add if absent
	 * @param comments comment declarations for newly materialized nodes
	 */
	void materialize(DocPath prefix, Value.Obj additions, Comments comments);

	/**
	 * Moves or renames a member or subtree from {@code from} to {@code to}, preserving layout and
	 * comments.
	 *
	 * @param from source member path (no-op if absent)
	 * @param to destination member path (if already present, drops {@code from} and keeps {@code to})
	 */
	void rename(DocPath from, DocPath to);

	/**
	 * Idempotent removal of a member at {@code path}; no-op if absent.
	 *
	 * @param path target member path
	 */
	void remove(DocPath path);
}
