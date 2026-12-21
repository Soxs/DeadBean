package dev.deadbean.plugin;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/** Plugins that can be installed by name, from a list anyone can add to with a pull request. */
public final class PluginCatalog {
    public static final String DEFAULT = "https://raw.githubusercontent.com/Soxs/DeadBean/main/registry/plugins.json";

    private static final long LARGEST_DOWNLOAD = 200L << 20;

    /** @param sha256 checksum the download must have */
    public record Item(String id, String name, String description, String author, String version, int api, URI url, String sha256,
                       String homepage, List<String> tags) {
    }

    private final URI address;
    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();

    /** @param address where the list is; {@link #DEFAULT} unless someone runs their own */
    public PluginCatalog(String address) {
        this.address = URI.create(address);
    }

    public List<Item> fetch() throws IOException {
        try {
            JsonObject root = JsonParser.parseString(new String(get(address), StandardCharsets.UTF_8)).getAsJsonObject();
            List<Item> items = new ArrayList<>();
            for (JsonElement element : root.getAsJsonArray("plugins")) {
                JsonObject item = element.getAsJsonObject();
                List<String> tags = new ArrayList<>();
                if (item.get("tags") instanceof JsonArray array) {
                    array.forEach(tag -> tags.add(tag.getAsString()));
                }
                items.add(new Item(text(item, "id"), text(item, "name"), text(item, "description"), text(item, "author"), text(item, "version"),
                        item.has("api") ? item.get("api").getAsInt() : 1, URI.create(text(item, "url")), text(item, "sha256"), text(item, "homepage"), tags));
            }
            return items;
        } catch (JsonParseException | IllegalStateException | NullPointerException | IllegalArgumentException e) {
            throw new IOException("The plugin catalog at " + address + " could not be understood", e);
        }
    }

    private static String text(JsonObject item, String key) {
        return item.has(key) ? item.get(key).getAsString() : "";
    }

    /** Downloads a plugin from the catalog and checks that it is the file its author listed. */
    public Path download(Item item) throws IOException {
        if (item.sha256().isBlank()) {
            throw new IOException(item.name() + " has no checksum in the catalog, so it will not be installed");
        }
        return download(item.url(), item.sha256());
    }

    /**
     * Downloads a plugin jar to a temporary file.
     *
     * @param sha256 expected checksum, or null when there is none to check against
     */
    public Path download(URI url, String sha256) throws IOException {
        byte[] content = get(url);
        if (sha256 != null) {
            try {
                String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
                if (!actual.equals(sha256.toLowerCase(Locale.ROOT))) {
                    throw new IOException("The file from " + url + " is not the one that was listed: its checksum is different");
                }
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
        Path file = Files.createTempFile("deadbean-plugin", ".jar");
        Files.write(file, content);
        return file;
    }

    /** The plugin jar in the latest release of a GitHub repository, written {@code owner/repository}. */
    public URI latestRelease(String repository) throws IOException {
        if (!repository.matches("[\\w.-]+/[\\w.-]+")) {
            throw new IOException("'" + repository + "' is not a GitHub repository; write owner/repository");
        }
        try {
            JsonObject release = JsonParser.parseString(new String(get(URI.create("https://api.github.com/repos/" + repository + "/releases/latest")),
                    StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement asset : release.getAsJsonArray("assets")) {
                String name = asset.getAsJsonObject().get("name").getAsString();
                if (name.endsWith(".jar") && !name.endsWith("-sources.jar") && !name.endsWith("-javadoc.jar")) {
                    return URI.create(asset.getAsJsonObject().get("browser_download_url").getAsString());
                }
            }
            throw new IOException("The latest release of " + repository + " contains no jar");
        } catch (JsonParseException | IllegalStateException | NullPointerException e) {
            throw new IOException("The releases of " + repository + " could not be read", e);
        }
    }

    private byte[] get(URI url) throws IOException {
        boolean local = "127.0.0.1".equals(url.getHost()) || "localhost".equals(url.getHost());
        if (!"https".equals(url.getScheme()) && !(local && "http".equals(url.getScheme()))) {
            throw new IOException("Only https addresses are allowed: " + url);
        }
        HttpRequest request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(60)).header("User-Agent", "DeadBean").build();
        try {
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                    throw new IOException(url + " answered with status " + response.statusCode());
                }
                byte[] content = body.readNBytes((int) LARGEST_DOWNLOAD + 1);
                if (content.length > LARGEST_DOWNLOAD) {
                    throw new IOException("The file at " + url + " is larger than 200 MB");
                }
                return content;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
    }
}
