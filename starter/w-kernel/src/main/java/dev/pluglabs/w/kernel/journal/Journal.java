package dev.pluglabs.w.kernel.journal;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.WStorage;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import org.bukkit.plugin.Plugin;

/**
 * {@link JournalService} on one {@link WStorage} table, {@code w_journal}. A trigger refuses every
 * {@code UPDATE}; only the retention prune deletes.
 */
public final class Journal implements JournalService {

  static final List<String> MIGRATIONS = List.of("""
      CREATE TABLE w_journal (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        at INTEGER NOT NULL,
        module TEXT NOT NULL,
        type TEXT NOT NULL,
        actor TEXT NOT NULL,
        actor_uuid TEXT,
        subject TEXT,
        subject_uuid TEXT,
        cause TEXT NOT NULL,
        state_before TEXT,
        state_after TEXT);
      CREATE INDEX w_journal_at ON w_journal (at);
      CREATE INDEX w_journal_actor ON w_journal (actor_uuid);
      CREATE INDEX w_journal_subject ON w_journal (subject_uuid);
      CREATE TRIGGER w_journal_append_only BEFORE UPDATE ON w_journal
      BEGIN
        SELECT RAISE(ABORT, 'the W journal is append-only; record a new event instead');
      END;
      """);

  /** Rows per prune write, so other writes run between batches. */
  static final int PRUNE_BATCH = 5_000;

  private static final Gson STRICT = new GsonBuilder().setStrictness(Strictness.STRICT).create();
  private static final Pattern TYPE_FILTER = Pattern.compile("[a-z0-9_]+(\\.[a-z0-9_]+)*");
  private static final String COLUMNS =
      "id, at, module, type, actor, actor_uuid, subject, subject_uuid, cause, state_before, state_after";

  /** A validated event with its time and normalized state, ready to insert. */
  private record Row(long at, String module, JournalEvent event, String before, String after) {}

  private final WStorage storage;
  private final Clock clock;
  private final CompletableFuture<Integer> ready;

  /** Creates the table if it is missing; {@link #ready()} says when that is done. */
  public Journal(WStorage storage, Clock clock) {
    this.storage = storage;
    this.clock = clock;
    ready = storage.migrate("w-journal", MIGRATIONS);
  }

  /** Completes when the table is ready, and fails if its migration failed. */
  public CompletableFuture<Integer> ready() {
    return ready;
  }

  @Override
  public CompletableFuture<Long> record(Plugin module, JournalEvent event) {
    return record(module.getName(), event);
  }

  @Override
  public CompletableFuture<Long> record(String module, JournalEvent event) {
    Row row = row(module, event);
    if (ready.isCompletedExceptionally()) {
      return CompletableFuture.failedFuture(new IllegalStateException(
          "the W journal is unavailable because its table could not be created; see the startup log"));
    }
    // Writes run in submission order, so this queues behind the migration even while it is pending.
    return storage.write(c -> insert(c, row));
  }

  @Override
  public long record(Connection connection, Plugin module, JournalEvent event) throws SQLException {
    return record(connection, module.getName(), event);
  }

  @Override
  public long record(Connection connection, String module, JournalEvent event) throws SQLException {
    Row row = row(module, event);
    if (connection.getAutoCommit()) {
      throw new IllegalStateException("record(connection, ...) belongs inside WStorage.write");
    }
    return insert(connection, row);
  }

  @Override
  public CompletableFuture<List<Entry>> recent(String type, UUID player, int limit) {
    if (limit < 1 || limit > 1000) {
      throw new IllegalArgumentException("limit must be between 1 and 1000, got " + limit);
    }
    if (type != null && !TYPE_FILTER.matcher(type).matches()) {
      throw new IllegalArgumentException("journal type filter \"" + type + "\" must be lowercase dotted words, like economy");
    }
    StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM w_journal WHERE 1 = 1");
    List<Object> args = new ArrayList<>();
    if (type != null) {
      // The filter has no GLOB wildcards: it matched TYPE_FILTER.
      sql.append(" AND (type = ? OR type GLOB ?)");
      args.add(type);
      args.add(type + ".*");
    }
    if (player != null) {
      sql.append(" AND (actor_uuid = ? OR subject_uuid = ?)");
      args.add(player.toString());
      args.add(player.toString());
    }
    sql.append(" ORDER BY id DESC LIMIT ?");
    args.add(limit);
    return ready.thenCompose(v -> storage.read(c -> {
      try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
        for (int i = 0; i < args.size(); i++) {
          ps.setObject(i + 1, args.get(i));
        }
        List<Entry> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            out.add(entry(rs));
          }
        }
        return out;
      }
    }));
  }

  /** Deletes the events older than {@code keep}. @return how many were deleted */
  public CompletableFuture<Integer> prune(Duration keep) {
    long cutoff = clock.millis() - keep.toMillis();
    return ready.thenCompose(v -> prune(cutoff, 0));
  }

  private CompletableFuture<Integer> prune(long cutoff, int deleted) {
    return storage.write(c -> {
      try (PreparedStatement ps = c.prepareStatement(
          "DELETE FROM w_journal WHERE id IN (SELECT id FROM w_journal WHERE at < ? LIMIT ?)")) {
        ps.setLong(1, cutoff);
        ps.setInt(2, PRUNE_BATCH);
        return ps.executeUpdate();
      }
    }).thenCompose(n -> n < PRUNE_BATCH ? CompletableFuture.completedFuture(deleted + n) : prune(cutoff, deleted + n));
  }

  private Row row(String module, JournalEvent event) {
    return new Row(clock.millis(), module, event,
        state(event.before(), "before", event.type()), state(event.after(), "after", event.type()));
  }

  /** The state as compact JSON; anything but a JSON object is refused. */
  private static String state(String json, String which, String type) {
    if (json == null) {
      return null;
    }
    JsonElement parsed;
    try {
      parsed = STRICT.fromJson(json, JsonElement.class);
    } catch (JsonParseException e) {
      parsed = null;
    }
    if (parsed == null || !parsed.isJsonObject()) {
      String shown = json.length() > 80 ? json.substring(0, 80) + "..." : json;
      throw new IllegalArgumentException(
          type + " " + which + " state must be a JSON object, like {\"balance\":5}, got: " + shown);
    }
    return parsed.toString();
  }

  private static long insert(Connection c, Row r) throws SQLException {
    JournalEvent e = r.event();
    try (PreparedStatement ps = c.prepareStatement("INSERT INTO w_journal (at, module, type, actor, actor_uuid,"
        + " subject, subject_uuid, cause, state_before, state_after) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id")) {
      ps.setLong(1, r.at());
      ps.setString(2, r.module());
      ps.setString(3, e.type());
      ps.setString(4, e.actor().name());
      ps.setString(5, uuid(e.actor()));
      ps.setString(6, e.subject() == null ? null : e.subject().name());
      ps.setString(7, e.subject() == null ? null : uuid(e.subject()));
      ps.setString(8, e.cause());
      ps.setString(9, r.before());
      ps.setString(10, r.after());
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    }
  }

  private static String uuid(Actor actor) {
    return actor.uuid() == null ? null : actor.uuid().toString();
  }

  private static Entry entry(ResultSet rs) throws SQLException {
    Actor subject = rs.getString("subject") == null ? null : actor(rs.getString("subject"), rs.getString("subject_uuid"));
    JournalEvent event = new JournalEvent(rs.getString("type"), actor(rs.getString("actor"), rs.getString("actor_uuid")),
        subject, rs.getString("cause"), rs.getString("state_before"), rs.getString("state_after"));
    return new Entry(rs.getLong("id"), Instant.ofEpochMilli(rs.getLong("at")), rs.getString("module"), event);
  }

  private static Actor actor(String name, String uuid) {
    return new Actor(uuid == null ? null : UUID.fromString(uuid), name);
  }
}
