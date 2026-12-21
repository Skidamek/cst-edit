package pl.skidam.cstedit;

import java.util.Objects;

/**
 * Thrown when a parsed value tree violates expected types, value bounds, or required keys during
 * typed reading with {@link ValueReader}.
 */
public final class ValidationException extends CstException {
	private static final long serialVersionUID = 1L;

	/**
	 * Creates a validation exception for {@code path}.
	 *
	 * @param path offending document path (non-null)
	 * @param detail human-readable validation failure description
	 */
	public ValidationException(DocPath path, String detail) {
		this(path, detail, null);
	}

	/**
	 * Creates a validation exception for {@code path} with an underlying cause.
	 *
	 * @param path offending document path (non-null)
	 * @param detail human-readable validation failure description
	 * @param cause underlying cause, or {@code null}
	 */
	public ValidationException(DocPath path, String detail, Throwable cause) {
		super(Objects.requireNonNull(path, "path") + ": " + Objects.requireNonNull(detail, "detail"), path, cause);
	}
}
