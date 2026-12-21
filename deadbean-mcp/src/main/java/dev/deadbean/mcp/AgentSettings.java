package dev.deadbean.mcp;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;

import dev.deadbean.Settings;

/** What the user has decided about agents. Shared by the workbench and the command line. */
public final class AgentSettings {
    public static final int DEFAULT_PORT = 23260;

    private final Settings settings;

    public AgentSettings(Settings settings) {
        this.settings = settings;
    }

    public Access access() {
        try {
            return Access.parse(settings.get("mcp.access", "full"));
        } catch (IllegalArgumentException e) {
            // Somebody edited the file. The cautious reading of a typo is the lowest level.
            return Access.READ;
        }
    }

    public void setAccess(Access access) {
        settings.set("mcp.access", access.name().toLowerCase(Locale.ROOT));
    }

    /** The port for HTTP. It stays the same, so that applications only have to be set up once. */
    public int port() {
        int port = settings.get("mcp.port", DEFAULT_PORT);
        return port < 0 || port > 65_535 ? DEFAULT_PORT : port;
    }

    /** The token for HTTP. Created on first use, and kept for the same reason. */
    public String token() {
        String token = settings.get("mcp.token", "");
        return token.isBlank() ? newToken() : token;
    }

    /** Locks out everyone who knows the current token. */
    public String newToken() {
        byte[] secret = new byte[24];
        new SecureRandom().nextBytes(secret);
        String token = HexFormat.of().formatHex(secret);
        settings.set("mcp.token", token);
        return token;
    }
}
