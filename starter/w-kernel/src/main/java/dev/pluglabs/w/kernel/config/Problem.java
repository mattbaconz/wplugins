package dev.pluglabs.w.kernel.config;

/**
 * One config problem, located in the file. {@code line} and {@code column} start at 1, and are 0
 * when the problem has no position (the file could not be read).
 */
public record Problem(
    Severity severity, String file, int line, int column, String path, String message, String hint) {

  public enum Severity {
    ERROR,
    WARNING
  }

  public boolean isError() {
    return severity == Severity.ERROR;
  }

  /** {@code config.yml:3:15: error: limits.max-claims must be a whole number, got "lots"}. */
  @Override
  public String toString() {
    StringBuilder b = new StringBuilder(file);
    if (line > 0) b.append(':').append(line).append(':').append(column);
    b.append(": ").append(isError() ? "error" : "warning").append(": ");
    if (!path.isEmpty()) b.append(path).append(' ');
    b.append(message);
    if (!hint.isEmpty()) b.append(" (").append(hint).append(')');
    return b.toString();
  }
}
