package dev.pluglabs.w.api;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Named groups of players, registered with Bukkit's ServicesManager by W Claims. Each group belongs
 * to one player, who adds and removes its members. Trusting a group in one of the owner's claims
 * trusts every member, including players added later.
 *
 * <p>Calls are safe from any thread and never block: groups are kept in memory.
 */
public interface GroupService {

  Optional<Group> group(UUID id);

  /** The group {@code owner} called {@code name}, ignoring case. */
  Optional<Group> group(UUID owner, String name);

  /** {@code owner}'s groups, by name. */
  List<Group> groupsOf(UUID owner);

  /**
   * @param id stands for the group in {@link RegionService.Region#trust()}
   * @param members the players in it; the owner is not one of them
   */
  record Group(UUID id, UUID owner, String name, Set<UUID> members) {

    public Group {
      if (id == null || owner == null || name == null) {
        throw new IllegalArgumentException("a group needs an id, an owner and a name");
      }
      members = Set.copyOf(members);
    }
  }
}
