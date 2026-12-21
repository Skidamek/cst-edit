package pl.skidam.cstedit.internal;

import pl.skidam.cstedit.EditException;
import pl.skidam.cstedit.Value;

import java.util.IdentityHashMap;
import java.util.Map;

/** Shared validation and deep-copy helpers over {@link Value} trees. */
public final class ValueTrees {
	/** Default maximum container nesting depth. */
	public static final int DEFAULT_MAX_DEPTH = 255;

	private ValueTrees() {}

	/**
	 * Plain deep copy for already-validated acyclic {@link Value} trees. Scalars are immutable and
	 * returned directly.
	 *
	 * @param value root value to copy
	 * @return deep copy
	 */
	public static Value deepCopy(Value value) {
		if (value instanceof Value.Obj obj) {
			Value.Obj copy = Value.obj();
			for (Map.Entry<String, Value> entry : obj.members().entrySet()) {
				copy.put(entry.getKey(), deepCopy(entry.getValue()));
			}
			return copy;
		}
		if (value instanceof Value.Arr arr) {
			Value.Arr copy = Value.arr();
			for (Value element : arr.elements()) {
				copy.add(deepCopy(element));
			}
			return copy;
		}
		return value;
	}

	/**
	 * Validates that {@code value} is acyclic and does not exceed {@code maxDepth} container nesting
	 * levels starting from {@code baseDepth}.
	 *
	 * @param value root value to validate
	 * @param baseDepth starting depth (e.g. {@code 0} for root, or {@code path.size()} for a member)
	 * @param maxDepth maximum allowed container depth
	 * @param editException when {@code true} throws {@link EditException}; otherwise {@link IllegalArgumentException}
	 */
	public static void validateAcyclicAndDepth(Value value, int baseDepth, int maxDepth, boolean editException) {
		IdentityHashMap<Value, Boolean> active = new IdentityHashMap<>();
		validateNode(value, baseDepth, maxDepth, active, editException);
	}

	/**
	 * Validates that {@code value} is acyclic and does not exceed {@code maxDepth} container nesting
	 * levels starting from depth {@code 0}.
	 *
	 * @param value root value to validate
	 * @param maxDepth maximum allowed container depth
	 * @param editException when {@code true} throws {@link EditException}; otherwise {@link IllegalArgumentException}
	 */
	public static void validateAcyclicAndDepth(Value value, int maxDepth, boolean editException) {
		validateAcyclicAndDepth(value, 0, maxDepth, editException);
	}

	private static void validateNode(
			Value value, int depth, int maxDepth, IdentityHashMap<Value, Boolean> active, boolean editException) {
		if (value instanceof Value.Obj obj) {
			if (depth > maxDepth) {
				throw failure("container nesting exceeds " + maxDepth, editException);
			}
			if (active.put(obj, Boolean.TRUE) != null) {
				throw failure("cyclic values are not supported", editException);
			}
			try {
				for (Value member : obj.members().values()) {
					validateNode(member, depth + 1, maxDepth, active, editException);
				}
			} finally {
				active.remove(obj);
			}
		} else if (value instanceof Value.Arr arr) {
			if (depth > maxDepth) {
				throw failure("container nesting exceeds " + maxDepth, editException);
			}
			if (active.put(arr, Boolean.TRUE) != null) {
				throw failure("cyclic values are not supported", editException);
			}
			try {
				for (Value element : arr.elements()) {
					validateNode(element, depth + 1, maxDepth, active, editException);
				}
			} finally {
				active.remove(arr);
			}
		}
	}

	private static RuntimeException failure(String message, boolean editException) {
		return editException ? new EditException(message) : new IllegalArgumentException(message);
	}
}
