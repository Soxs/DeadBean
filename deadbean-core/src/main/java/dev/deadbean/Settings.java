package dev.deadbean;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/** Preferences in a JSON file. Every change is written at once, so nothing is lost when the program is killed. */
public final class Settings {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private final Path file;
    private final JsonObject values;
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();

    /** Reads settings from a file, or starts empty when there is none or it is damaged. */
    public Settings(Path file) {
        this.file = file;
        JsonObject loaded = new JsonObject();
        if (Files.isRegularFile(file)) {
            try {
                JsonElement parsed = JsonParser.parseString(Files.readString(file));
                if (parsed.isJsonObject()) {
                    loaded = parsed.getAsJsonObject();
                }
            } catch (IOException | JsonParseException e) {
                keepDamagedCopy();
            }
        }
        this.values = loaded;
    }

    private void keepDamagedCopy() {
        try {
            Files.copy(file, file.resolveSibling(file.getFileName() + ".damaged"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // Nothing more can be done for it.
        }
    }

    private synchronized JsonPrimitive primitive(String key) {
        JsonElement value = values.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsJsonPrimitive() : null;
    }

    public String get(String key, String fallback) {
        JsonPrimitive value = primitive(key);
        return value == null ? fallback : value.getAsString();
    }

    public boolean get(String key, boolean fallback) {
        JsonPrimitive value = primitive(key);
        return value == null || !value.isBoolean() ? fallback : value.getAsBoolean();
    }

    public int get(String key, int fallback) {
        JsonPrimitive value = primitive(key);
        try {
            return value == null ? fallback : value.getAsInt();
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public synchronized List<String> list(String key) {
        List<String> items = new ArrayList<>();
        if (values.get(key) instanceof JsonArray array) {
            array.forEach(item -> items.add(item.getAsString()));
        }
        return items;
    }

    public void set(String key, String value) {
        store(key, value == null ? null : new JsonPrimitive(value));
    }

    public void set(String key, boolean value) {
        store(key, new JsonPrimitive(value));
    }

    public void set(String key, int value) {
        store(key, new JsonPrimitive(value));
    }

    public void set(String key, List<String> items) {
        JsonArray array = new JsonArray();
        items.forEach(array::add);
        store(key, array);
    }

    private void store(String key, JsonElement value) {
        synchronized (this) {
            if (value == null) {
                values.remove(key);
            } else if (value.equals(values.get(key))) {
                return;
            } else {
                values.add(key, value);
            }
            write();
        }
        listeners.forEach(listener -> listener.accept(key));
    }

    private void write() {
        try {
            Files.createDirectories(file.getParent());
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temporary, GSON.toJson(values) + "\n", StandardCharsets.UTF_8);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // Read-only homes are fine; the settings then last until the program ends.
        }
    }

    /** @param listener receives the key of every setting that changes */
    public void addListener(Consumer<String> listener) {
        listeners.add(listener);
    }

    public void removeListener(Consumer<String> listener) {
        listeners.remove(listener);
    }

    /** A view in which every key starts with a prefix. Plugins get one each. */
    public Scoped scoped(String prefix) {
        return new Scoped(prefix);
    }

    public final class Scoped {
        private final String prefix;

        private Scoped(String prefix) {
            this.prefix = prefix;
        }

        public String get(String key, String fallback) {
            return Settings.this.get(prefix + key, fallback);
        }

        public boolean get(String key, boolean fallback) {
            return Settings.this.get(prefix + key, fallback);
        }

        public int get(String key, int fallback) {
            return Settings.this.get(prefix + key, fallback);
        }

        public void set(String key, String value) {
            Settings.this.set(prefix + key, value);
        }

        public void set(String key, boolean value) {
            Settings.this.set(prefix + key, value);
        }

        public void set(String key, int value) {
            Settings.this.set(prefix + key, value);
        }
    }
}
