package dev.pluglabs.w.api.config;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a config setting as privileged: it is emitted as {@code "x-w-privileged": true} in JSON
 * Schema and refused by remote Studio patch applies so web/AI edits can never escalate privileges,
 * alter runtime guards, or toggle loaded modules remotely.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.RECORD_COMPONENT)
public @interface Privileged {
  String reason() default "Edit this setting directly on the server filesystem.";
}
