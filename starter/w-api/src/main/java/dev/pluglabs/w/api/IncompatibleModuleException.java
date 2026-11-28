package dev.pluglabs.w.api;

/** A module needs a w-api version this Kernel does not provide. */
public class IncompatibleModuleException extends Exception {
  public IncompatibleModuleException(String message) {
    super(message);
  }
}
