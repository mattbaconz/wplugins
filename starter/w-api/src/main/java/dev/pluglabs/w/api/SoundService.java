package dev.pluglabs.w.api;

import net.kyori.adventure.audience.Audience;

/**
 * The owner's feedback sounds from {@code theme.yml}, returned by {@link WKernel#sounds()}. Cues
 * the W modules play: {@code success}, {@code error}, {@code money}, {@code request}, {@code
 * teleport}, {@code countdown}, {@code cancel}, {@code combat-start}, {@code combat-end}, {@code
 * click}, {@code crate-tick}, {@code crate-win} and {@code crate-rare}.
 */
public interface SoundService {

  /** Plays nothing, for kernels without sounds. */
  SoundService NONE = (who, cue) -> {};

  /**
   * Plays the cue to {@code who}. Silent for the console, an unknown cue, or one the owner turned
   * off. Safe to call from any thread.
   */
  void play(Audience who, String cue);
}
