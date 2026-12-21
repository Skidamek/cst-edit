package pl.skidam.cstedit;

/**
 * Base class for path-aware failures raised while editing or validating document values.
 *
 * <p>{@link EditException} reports invalid arguments or edit operations;
 * {@link ValidationException} reports typed-reading failures. Both expose the offending
 * {@link DocPath} through {@link #path()}.
 */
public abstract sealed class CstException extends RuntimeException permits EditException, ValidationException {
	private static final long serialVersionUID = 1L;
	private final transient DocPath path;

	/**
	 * Creates a path-aware exception.
	 *
	 * @param message detail message
	 * @param path offending document path, or {@code null}
	 * @param cause underlying cause, or {@code null}
	 */
	protected CstException(String message, DocPath path, Throwable cause) {
		super(message, cause);
		this.path = path;
	}

	/**
	 * Returns the offending path, or {@code null} when the failure is not path-specific.
	 *
	 * @return offending {@link DocPath}, or {@code null}
	 */
	public DocPath path() {
		return path;
	}
}
