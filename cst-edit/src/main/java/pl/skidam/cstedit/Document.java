package pl.skidam.cstedit;

import java.util.Optional;
import java.util.function.Consumer;

/**
 * A config file that can be changed without disturbing the parts you did not touch.
 *
 * <p>Every edit either works completely or throws {@link EditException} and leaves the document as it
 * was. The result of an edit is read back and compared before it is kept, so a document never ends up
 * holding text that means something else. Use {@link #atomic(Consumer)} to make several edits count as
 * one. Documents are not thread-safe.
 */
public interface Document {

	/**
	 * Returns the document as text.
	 *
	 * @return document text
	 */
	String text();

	/**
	 * Returns the document as UTF-8 bytes, ready to be written to a file.
	 *
	 * @return fresh copy of the document bytes
	 */
	byte[] bytes();

	// ------------------------------------------------------------------ reading

	/**
	 * Returns all values of the document. Changing the returned object does not change the document.
	 *
	 * @return fresh copy of the values
	 * @throws EditException if the document is a JSON file that holds a list or a single value; read it
	 *                       with {@link #get(DocPath) get(DocPath.root())}
	 */
	Value.Obj tree();

	/**
	 * Returns a typed {@link ValueReader} over the current values.
	 *
	 * @return reader starting at the root
	 */
	default ValueReader reader() {
		return ValueReader.of(tree());
	}

	/**
	 * Returns the value at {@code path}.
	 *
	 * @param path path to read
	 * @return fresh copy of the value, or {@code null} when there is none
	 */
	Value get(DocPath path);

	/**
	 * Returns whether there is a value at {@code path}.
	 *
	 * @param path path to look up
	 * @return {@code true} when present
	 */
	boolean has(DocPath path);

	/**
	 * Returns the value at {@code path} exactly as the file spells it. A TOML table spread over
	 * {@code [section]} headers is returned in its inline form.
	 *
	 * @param path existing path, not the root
	 * @return text of the value
	 */
	String source(DocPath path);

	/**
	 * Returns the comment lines directly above {@code path}, without their comment markers.
	 *
	 * @param path path to look up
	 * @return comment text, or empty when there is none
	 */
	Optional<String> comment(DocPath path);

	// ------------------------------------------------------------------ editing

	/**
	 * Makes {@code path} hold {@code value}. A missing key is added together with the objects or
	 * sections it needs. A list, object, or section is changed only where it differs, so whatever stays
	 * keeps its comments and layout. A replaced string keeps its kind of quotes.
	 *
	 * @param path path of the value; list items must exist
	 * @param value wanted value
	 */
	void set(DocPath path, Value value);

	/**
	 * Works like {@link #set(DocPath, Value)}, but takes the value as text and keeps its spelling, such
	 * as {@code 0xFF} or {@code 1_000}. JSON text that uses syntax this document does not allow is
	 * spelled in a way it does allow.
	 *
	 * @param path path of the value; list items must exist
	 * @param source text of exactly one value, as returned by {@link #source(DocPath)}
	 */
	void setSource(DocPath path, String source);

	/**
	 * Adds {@code value} at {@code path} if nothing is there yet.
	 *
	 * @param path path of the value
	 * @param value value to add when missing
	 */
	default void ensure(DocPath path, Value value) {
		ensure(path, value, null);
	}

	/**
	 * Adds {@code value} with a comment above it if there is nothing at {@code path} yet.
	 *
	 * @param path path of the value
	 * @param value value to add when missing
	 * @param comment comment for the added value, or {@code null} for none
	 */
	void ensure(DocPath path, Value value, String comment);

	/**
	 * Updates and adds every value in {@code tree}. Keys that {@code tree} does not mention stay as
	 * they are.
	 *
	 * @param tree values to update or add
	 */
	default void merge(Value.Obj tree) {
		merge(DocPath.root(), tree, Comments.NONE);
	}

	/**
	 * Updates and adds every value in {@code members} below {@code path}, like {@link #merge(Value.Obj)}.
	 *
	 * @param path path of the object or section, created when missing
	 * @param members values to update or add
	 * @param comments comments for values that get added, by full path; existing values keep theirs
	 */
	void merge(DocPath path, Value.Obj members, Comments comments);

	/**
	 * Removes the key or list item at {@code path} together with the comment above it.
	 *
	 * @param path path to remove, not the root
	 * @return whether there was something to remove
	 */
	boolean remove(DocPath path);

	/**
	 * Moves the key {@code from} to {@code to}, keeping its comment and spelling. If {@code to} already
	 * exists it wins, and {@code from} is removed. Nothing happens when {@code from} is missing.
	 *
	 * @param from current path of the key
	 * @param to new path of the key; missing parents are created
	 */
	void rename(DocPath from, DocPath to);

	/**
	 * Inserts a list item. The path ends with the position of the new item, so
	 * {@code insert(DocPath.of("packs", 0), value)} makes {@code value} the first item of
	 * {@code packs}. A missing list is created when the position is 0.
	 *
	 * @param path path of the list followed by a position from 0 to the size of the list
	 * @param value new item
	 */
	void insert(DocPath path, Value value);

	/**
	 * Adds an item to the end of a list, creating the list when it is missing.
	 *
	 * @param path path of the list
	 * @param value new item
	 */
	void append(DocPath path, Value value);

	/**
	 * Replaces the comment lines directly above {@code path}.
	 *
	 * @param path existing path
	 * @param comment new comment text, or {@code null} to remove the comment
	 */
	void setComment(DocPath path, String comment);

	/**
	 * Runs several edits as one. If anything is thrown, all of them are undone.
	 *
	 * @param edits edits to run on this document
	 */
	void atomic(Consumer<Document> edits);
}
