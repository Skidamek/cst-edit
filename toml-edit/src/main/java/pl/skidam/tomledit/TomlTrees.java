package pl.skidam.tomledit;

import pl.skidam.cstedit.*;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Shared validation and deep-copy helpers over {@link Value} trees.
 *
 * <p>Validation is enforced at public input boundaries (builder declarations, document edits,
 * schema application, and public {@link Value#copy()}); internal copies operate on
 * already-validated trees without re-allocating cycle-tracking maps.
 */
final class TomlTrees {
	private TomlTrees() {}

	/**
	 * Validates {@code value} for cycles and TOML nesting depth when placed at {@code baseTableDepth},
	 * throwing {@link EditException} on failure.
	 *
	 * <p>Pass {@code baseTableDepth = 0} for a document root table, or {@code path.size()} for a
	 * value placed at a table member path.
	 */
	static void validateForEdit(Value value, int baseTableDepth) {
		validate(value, baseTableDepth, true);
	}

	/**
	 * Validates {@code value} for cycles and TOML nesting depth when declared in a schema builder at
	 * {@code baseTableDepth}, throwing {@link IllegalArgumentException} on failure.
	 */
	static void validateForBuilder(Value value, int baseTableDepth) {
		validate(value, baseTableDepth, false);
	}

	/**
	 * Plain deep copy for already-validated acyclic {@link Value} trees. Scalars are immutable
	 * and returned directly.
	 */
	static Value deepCopy(Value value) {
		return ValueTrees.deepCopy(value);
	}

	private static void validate(Value value, int baseTableDepth, boolean editException) {
		IdentityHashMap<Value, Boolean> active = new IdentityHashMap<>();
		if (value instanceof Value.Null) {
			throw depthFailure("TOML does not support null values", editException);
		}
		if (value instanceof Value.Obj table) {
			if (baseTableDepth > TomlParser.MAX_DEPTH) {
				throw depthFailure("TOML key nesting exceeds " + TomlParser.MAX_DEPTH, editException);
			}
			validateTable(table, baseTableDepth, 0, active, editException);
		} else if (value instanceof Value.Arr array) {
			if (Cst.isArrayOfTables(array)) {
				if (baseTableDepth > TomlParser.MAX_DEPTH) {
					throw depthFailure("TOML key nesting exceeds " + TomlParser.MAX_DEPTH, editException);
				}
				validateArrayOfTables(array, baseTableDepth, active, editException);
			} else {
				validateValue(array, baseTableDepth, 0, active, editException);
			}
		}
	}

	private static void validateValue(Value value, int tableDepth, int inlineDepth,
			IdentityHashMap<Value, Boolean> active, boolean editException) {
		if (value instanceof Value.Null) {
			throw depthFailure("TOML does not support null values", editException);
		}
		if (value instanceof Value.Obj table) {
			if (inlineDepth > 0) {
				int nextInline = inlineDepth + 1;
				if (nextInline > TomlParser.MAX_DEPTH) {
					throw depthFailure("TOML container nesting exceeds " + TomlParser.MAX_DEPTH, editException);
				}
				validateTable(table, tableDepth, nextInline, active, editException);
			} else {
				int nextTable = tableDepth + 1;
				if (nextTable > TomlParser.MAX_DEPTH) {
					throw depthFailure("TOML key nesting exceeds " + TomlParser.MAX_DEPTH, editException);
				}
				validateTable(table, nextTable, 0, active, editException);
			}
		} else if (value instanceof Value.Arr array) {
			if (inlineDepth == 0 && Cst.isArrayOfTables(array)) {
				int nextTable = tableDepth + 1;
				if (nextTable > TomlParser.MAX_DEPTH) {
					throw depthFailure("TOML key nesting exceeds " + TomlParser.MAX_DEPTH, editException);
				}
				validateArrayOfTables(array, nextTable, active, editException);
			} else {
				int nextInline = inlineDepth + 1;
				if (nextInline > TomlParser.MAX_DEPTH) {
					throw depthFailure("TOML container nesting exceeds " + TomlParser.MAX_DEPTH, editException);
				}
				enterActive(array, active, editException);
				try {
					for (Value element : array.elements()) {
						validateValue(element, tableDepth, nextInline, active, editException);
					}
				} finally {
					active.remove(array);
				}
			}
		}
	}

	private static void validateArrayOfTables(Value.Arr array, int tableDepth,
			IdentityHashMap<Value, Boolean> active, boolean editException) {
		enterActive(array, active, editException);
		try {
			for (Value element : array.elements()) {
				validateTable((Value.Obj) element, tableDepth, 0, active, editException);
			}
		} finally {
			active.remove(array);
		}
	}

	private static void validateTable(Value.Obj table, int tableDepth, int inlineDepth,
			IdentityHashMap<Value, Boolean> active, boolean editException) {
		enterActive(table, active, editException);
		try {
			for (Value member : table.members().values()) {
				validateValue(member, tableDepth, inlineDepth, active, editException);
			}
		} finally {
			active.remove(table);
		}
	}

	private static void enterActive(Value container, IdentityHashMap<Value, Boolean> active, boolean editException) {
		if (active.put(container, Boolean.TRUE) != null) {
			throw cycleFailure(editException);
		}
	}

	private static RuntimeException depthFailure(String message, boolean editException) {
		return editException ? new EditException(message) : new IllegalArgumentException(message);
	}

	private static RuntimeException cycleFailure(boolean editException) {
		String message = "cyclic TOML values are not supported";
		return editException ? new EditException(message) : new IllegalArgumentException(message);
	}
}
