package dev.pluglabs.w.doctor.kb;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.PublicKey;
import java.time.Duration;

/**
 * Opt-in KB updater (G10). Sends zero server data — only a plain GET with {@code WDoctor/<version>}
 * User-Agent — and verifies Ed25519 signature + monotonic serial before atomically updating disk.
 */
public final class KbFetcher {
    private static final long MAX_KB_BYTES = 25L * 1024 * 1024;

    private final HttpClient client;
    private final String userAgent;

    public KbFetcher(String pluginVersion) {
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.userAgent = "WDoctor/" + (pluginVersion == null ? "0.1.0" : pluginVersion);
    }

    public record FetchResult(boolean updated, KnowledgeBase kb, String message) {}

    /**
     * Fetches {@code <baseUrl>/latest.json.gz} and {@code <baseUrl>/latest.json.gz.sig}, verifies
     * against {@code pinnedKey} and {@code currentSerial}, and writes verified bytes atomically.
     */
    public FetchResult fetch(String baseUrl, PublicKey pinnedKey, long currentSerial, Path targetGz, Path targetSig)
            throws IOException, InterruptedException {
        String root = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        byte[] gz = getBytes(URI.create(root + "/latest.json.gz"));
        if (gz.length > MAX_KB_BYTES) {
            throw new IOException("Remote KB exceeds " + MAX_KB_BYTES + " bytes");
        }
        String sig = new String(getBytes(URI.create(root + "/latest.json.gz.sig")), StandardCharsets.UTF_8).trim();
        if (!KbSigner.verify(gz, sig, pinnedKey)) {
            throw new IOException("Remote KB Ed25519 signature verification failed");
        }
        KnowledgeBase kb = KnowledgeBase.fromGzipBytes(gz);
        if (kb.serial() <= currentSerial) {
            return new FetchResult(false, kb, "Already up to date (serial " + currentSerial + ")");
        }
        Files.createDirectories(targetGz.toAbsolutePath().getParent());
        Path tmpGz = targetGz.resolveSibling(targetGz.getFileName() + ".tmp");
        Path tmpSig = targetSig.resolveSibling(targetSig.getFileName() + ".tmp");
        Files.write(tmpGz, gz);
        Files.writeString(tmpSig, sig + "\n", StandardCharsets.UTF_8);
        Files.move(tmpGz, targetGz, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        Files.move(tmpSig, targetSig, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return new FetchResult(true, kb, "Updated KB to serial " + kb.serial() + " (" + kb.generatedAt() + ")");
    }

    private byte[] getBytes(URI uri) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", userAgent)
                .GET()
                .build();
        HttpResponse<byte[]> resp = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (resp.statusCode() != 200) {
            throw new IOException("HTTP " + resp.statusCode() + " fetching " + uri);
        }
        return resp.body();
    }
}
