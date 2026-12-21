package dev.deadbean.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import dev.deadbean.DeadBean;
import dev.deadbean.util.Names;

/** Installs plugins from wherever people get them. */
public final class PluginSource {
    private PluginSource() {
    }

    /** The catalog the user has chosen. */
    public static PluginCatalog catalog(DeadBean app) {
        return new PluginCatalog(app.settings().get("plugins.catalog", PluginCatalog.DEFAULT));
    }

    /**
     * Installs or updates a plugin and starts it.
     *
     * @param source the path of a jar, a GitHub repository written {@code owner/repository}, or an id from the catalog
     */
    public static PluginManager.Loaded install(DeadBean app, String source) throws IOException {
        String wanted = source.strip();
        if (wanted.endsWith(".jar")) {
            Path jar = Path.of(wanted).toAbsolutePath().normalize();
            if (!Files.isRegularFile(jar)) {
                throw new IOException("There is no file " + jar);
            }
            return app.plugins().install(jar);
        }
        PluginCatalog catalog = catalog(app);
        if (wanted.contains("/")) {
            String repository = wanted.replaceFirst("^(https://)?github\\.com/", "").replaceFirst("(\\.git)?/?$", "");
            return installDownload(app, catalog.download(catalog.latestRelease(repository), null));
        }
        List<PluginCatalog.Item> items = catalog.fetch();
        for (PluginCatalog.Item item : items) {
            if (item.id().equals(wanted)) {
                if (item.api() > Plugin.API_VERSION) {
                    throw new IOException(item.name() + " needs a newer version of DeadBean");
                }
                return installDownload(app, catalog.download(item));
            }
        }
        String closest = Names.closest(wanted, items.stream().map(PluginCatalog.Item::id).toList());
        throw new IOException("There is no plugin " + wanted + " in the catalog" + (closest == null ? "" : "; did you mean " + closest + "?"));
    }

    private static PluginManager.Loaded installDownload(DeadBean app, Path file) throws IOException {
        try {
            return app.plugins().install(file);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
