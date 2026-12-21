package pl.skidam.cstedit;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable path into a document tree: {@link Segment.Key} object/table keys interleaved with
 * non-negative {@link Segment.Index} array indices. Dots in key segments are literal characters,
 * never split.
 *
 * @param segments ordered list of typed {@link Segment}s
 */
public record DocPath(List<Segment> segments) {
	private static final DocPath ROOT = new DocPath(List.of());

	/** Typed view of a single {@link DocPath} segment. */
	public sealed interface Segment permits Segment.Key, Segment.Index {
		/**
		 * Object/table key segment.
		 *
		 * @param name literal key name
		 */
		record Key(String name) implements Segment {
			/**
			 * Validates that {@code name} is non-null.
			 *
			 * @param name literal key name
			 */
			public Key {
				Objects.requireNonNull(name, "name");
			}
		}

		/**
		 * Array index segment.
		 *
		 * @param index non-negative element index
		 */
		record Index(int index) implements Segment {
			/**
			 * Validates that {@code index} is non-negative.
			 *
			 * @param index non-negative element index
			 */
			public Index {
				if (index < 0) throw new IllegalArgumentException("array index must be non-negative: " + index);
			}
		}
	}

	/**
	 * Validates and defensively copies {@code segments}.
	 *
	 * @param segments ordered list of non-null {@link Segment}s
	 */
	public DocPath {
		Objects.requireNonNull(segments, "segments");
		for (Segment segment : segments) {
			Objects.requireNonNull(segment, "segment");
		}
		segments = List.copyOf(segments);
	}

	/**
	 * Returns the empty root path.
	 *
	 * @return root path
	 */
	public static DocPath root() {
		return ROOT;
	}

	/**
	 * Creates a non-empty path from {@link String} keys, non-negative {@link Integer} indices, or
	 * {@link Segment} instances.
	 *
	 * @param segments one or more path segments
	 * @return constructed {@link DocPath}
	 */
	public static DocPath of(Object... segments) {
		Objects.requireNonNull(segments, "segments");
		if (segments.length == 0) throw new IllegalArgumentException("empty path");
		List<Segment> list = new ArrayList<>(segments.length);
		for (Object segment : segments) list.add(toSegment(segment));
		return new DocPath(list);
	}

	/**
	 * Returns {@code true} if this path represents the document root.
	 *
	 * @return {@code true} when empty
	 */
	public boolean isRoot() {
		return segments.isEmpty();
	}

	/**
	 * Returns the number of segments in this path.
	 *
	 * @return segment count
	 */
	public int size() {
		return segments.size();
	}

	/**
	 * Returns the parent path (all segments except the last).
	 *
	 * @return parent {@link DocPath}
	 * @throws IllegalArgumentException if this is the root path
	 */
	public DocPath parent() {
		if (segments.isEmpty()) throw new IllegalArgumentException("root path has no parent");
		return new DocPath(segments.subList(0, segments.size() - 1));
	}

	/**
	 * Returns the final {@link Segment}.
	 *
	 * @return final segment
	 * @throws IllegalArgumentException if this is the root path
	 */
	public Segment last() {
		if (segments.isEmpty()) throw new IllegalArgumentException("root path has no last segment");
		return segments.get(segments.size() - 1);
	}

	/**
	 * Returns a new path with {@code segment} appended.
	 *
	 * @param segment {@link String} key, non-negative {@link Integer} index, or {@link Segment}
	 * @return extended {@link DocPath}
	 */
	public DocPath appended(Object segment) {
		List<Segment> next = new ArrayList<>(segments.size() + 1);
		next.addAll(segments);
		next.add(toSegment(segment));
		return new DocPath(next);
	}

	/**
	 * Concatenates {@code other} onto the end of this path.
	 *
	 * @param other suffix path
	 * @return combined {@link DocPath}
	 */
	public DocPath concat(DocPath other) {
		Objects.requireNonNull(other, "other");
		List<Segment> next = new ArrayList<>(segments.size() + other.segments.size());
		next.addAll(segments);
		next.addAll(other.segments);
		return new DocPath(next);
	}

	/**
	 * Returns {@code true} if this path begins with all segments of {@code prefix}.
	 *
	 * @param prefix candidate prefix path
	 * @return {@code true} if {@code prefix} is a prefix of this path
	 */
	public boolean startsWith(DocPath prefix) {
		Objects.requireNonNull(prefix, "prefix");
		if (prefix.segments.size() > segments.size()) return false;
		return segments.subList(0, prefix.segments.size()).equals(prefix.segments);
	}

	@Override
	public String toString() {
		StringBuilder out = new StringBuilder("$");
		for (Segment segment : segments) {
			if (segment instanceof Segment.Index idx) out.append('[').append(idx.index()).append(']');
			else if (segment instanceof Segment.Key key) out.append('.').append(formatKey(key.name()));
		}
		return out.toString();
	}

	private static String formatKey(String key) {
		if (!key.isEmpty() && isBareKey(key)) return key;
		StringBuilder sb = new StringBuilder(key.length() + 2);
		sb.append('"');
		for (int i = 0; i < key.length(); i++) {
			char c = key.charAt(i);
			switch (c) {
				case '\\' -> sb.append("\\\\");
				case '"' -> sb.append("\\\"");
				case '\b' -> sb.append("\\b");
				case '\t' -> sb.append("\\t");
				case '\n' -> sb.append("\\n");
				case '\f' -> sb.append("\\f");
				case '\r' -> sb.append("\\r");
				default -> {
					if (c < 0x20 || c == 0x7F) sb.append(String.format("\\u%04X", (int) c));
					else sb.append(c);
				}
			}
		}
		sb.append('"');
		return sb.toString();
	}

	private static boolean isBareKey(String key) {
		for (int i = 0; i < key.length(); i++) {
			char c = key.charAt(i);
			boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
					|| (c >= '0' && c <= '9') || c == '-' || c == '_';
			if (!ok) return false;
		}
		return true;
	}

	private static Segment toSegment(Object segment) {
		Objects.requireNonNull(segment, "segment");
		if (segment instanceof Segment s) return s;
		if (segment instanceof String k) return new Segment.Key(k);
		if (segment instanceof Integer idx) return new Segment.Index(idx);
		throw new IllegalArgumentException(
				"path segments must be String keys, non-negative Integer indices, or Segment: " + segment);
	}
}
