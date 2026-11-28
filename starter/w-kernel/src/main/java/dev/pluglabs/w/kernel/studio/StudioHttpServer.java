package dev.pluglabs.w.kernel.studio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Executors;
import org.bukkit.command.CommandSender;

/**
 * Opt-in loopback-only ({@code 127.0.0.1}) HTTP bridge for connecting the local WStudio web
 * workbench live to a running server. Disabled by default; requires a fresh 256-bit Bearer token.
 */
public final class StudioHttpServer {
  private static final int MAX_BODY_BYTES = 1024 * 1024;
  private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

  private final StudioBridge bridge;
  private final CommandSender operator;
  private final Runnable reloadAll;
  private final int port;
  private final String token;
  private HttpServer server;

  public StudioHttpServer(StudioBridge bridge, CommandSender operator, Runnable reloadAll, int port) {
    this.bridge = bridge;
    this.operator = operator;
    this.reloadAll = reloadAll;
    this.port = port;
    byte[] raw = new byte[32];
    new SecureRandom().nextBytes(raw);
    this.token = HexFormat.of().formatHex(raw);
  }

  public void start() throws IOException {
    // Strictly bind 127.0.0.1 — never 0.0.0.0.
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.createContext("/api/health", this::handleHealth);
    server.createContext("/api/snapshot", this::handleSnapshot);
    server.createContext("/api/preview", this::handlePreview);
    server.createContext("/api/apply", this::handleApply);
    server.createContext("/api/rollback", this::handleRollback);
    server.start();
  }

  public void stop() {
    if (server != null) {
      server.stop(0);
      server = null;
    }
  }

  public int port() {
    return server != null ? server.getAddress().getPort() : port;
  }

  public String token() {
    return token;
  }

  private void handleHealth(HttpExchange ex) throws IOException {
    if (preflight(ex)) return;
    JsonObject res = new JsonObject();
    res.addProperty("ok", true);
    res.addProperty("service", "wstudio-bridge");
    sendJson(ex, 200, res);
  }

  private void handleSnapshot(HttpExchange ex) throws IOException {
    if (preflight(ex) || !authorized(ex)) return;
    if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
      sendError(ex, 405, "Method not allowed");
      return;
    }
    try {
      JsonObject snapshot = bridge.buildSnapshot().join();
      sendJson(ex, 200, snapshot);
    } catch (Exception e) {
      sendError(ex, 500, e.getMessage());
    }
  }

  private void handlePreview(HttpExchange ex) throws IOException {
    if (preflight(ex) || !authorized(ex)) return;
    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
      sendError(ex, 405, "Method not allowed");
      return;
    }
    String body = readBody(ex);
    if (body == null) return;
    StudioBridge.PatchPlan plan = bridge.previewPatch(body);
    sendJson(ex, plan.ok() ? 200 : 422, GSON.toJsonTree(plan));
  }

  private void handleApply(HttpExchange ex) throws IOException {
    if (preflight(ex) || !authorized(ex)) return;
    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
      sendError(ex, 405, "Method not allowed");
      return;
    }
    String body = readBody(ex);
    if (body == null) return;
    StudioBridge.ApplyResult result = bridge.applyPatch(body, operator, reloadAll);
    sendJson(ex, result.ok() ? 200 : 422, GSON.toJsonTree(result));
  }

  private void handleRollback(HttpExchange ex) throws IOException {
    if (preflight(ex) || !authorized(ex)) return;
    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
      sendError(ex, 405, "Method not allowed");
      return;
    }
    String body = readBody(ex);
    if (body == null) return;
    JsonObject req = JsonParser.parseString(body).getAsJsonObject();
    String id = req.has("rollbackId") ? req.get("rollbackId").getAsString() : "";
    List<String> errs = bridge.rollback(id, operator, reloadAll);
    JsonObject out = new JsonObject();
    out.addProperty("ok", errs.isEmpty());
    out.add("errors", GSON.toJsonTree(errs));
    sendJson(ex, errs.isEmpty() ? 200 : 400, out);
  }

  private boolean preflight(HttpExchange ex) throws IOException {
    addCors(ex);
    if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
      ex.sendResponseHeaders(204, -1);
      ex.close();
      return true;
    }
    return false;
  }

  private boolean authorized(HttpExchange ex) throws IOException {
    String auth = ex.getRequestHeaders().getFirst("Authorization");
    if (auth == null || !auth.startsWith("Bearer ")) {
      sendError(ex, 401, "Missing Bearer session token");
      return false;
    }
    byte[] given = auth.substring("Bearer ".length()).trim().getBytes(StandardCharsets.UTF_8);
    byte[] expected = token.getBytes(StandardCharsets.UTF_8);
    if (!MessageDigest.isEqual(given, expected)) {
      sendError(ex, 403, "Invalid session token");
      return false;
    }
    return true;
  }

  private static void addCors(HttpExchange ex) {
    Headers h = ex.getResponseHeaders();
    String origin = ex.getRequestHeaders().getFirst("Origin");
    if (origin != null && (origin.startsWith("http://localhost") || origin.startsWith("http://127.0.0.1"))) {
      h.set("Access-Control-Allow-Origin", origin);
      h.set("Vary", "Origin");
    }
    h.set("Access-Control-Allow-Headers", "Authorization, Content-Type");
    h.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
  }

  private String readBody(HttpExchange ex) throws IOException {
    byte[] buf = ex.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
    if (buf.length > MAX_BODY_BYTES) {
      sendError(ex, 413, "Request payload exceeds 1 MB limit");
      return null;
    }
    return new String(buf, StandardCharsets.UTF_8);
  }

  private static void sendError(HttpExchange ex, int status, String message) throws IOException {
    JsonObject err = new JsonObject();
    err.addProperty("ok", false);
    err.addProperty("error", message == null ? "error" : message);
    sendJson(ex, status, err);
  }

  private static void sendJson(HttpExchange ex, int status, JsonElement payload) throws IOException {
    byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
    ex.sendResponseHeaders(status, bytes.length);
    ex.getResponseBody().write(bytes);
    ex.close();
  }
}
