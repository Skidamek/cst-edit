package pl.skidam.cstedit;

/**
 * Functional interface for canonical format serialization of a semantic {@link Value.Obj} tree
 * with optional {@link Comments}.
 */
@FunctionalInterface
public interface CanonicalSerializer {
	/**
	 * Serializes {@code root} and {@code comments} to canonical UTF-8 bytes.
	 *
	 * @param root semantic root object/table
	 * @param comments banner and per-path comment declarations
	 * @return UTF-8 canonical bytes
	 */
	byte[] serialize(Value.Obj root, Comments comments);
}
