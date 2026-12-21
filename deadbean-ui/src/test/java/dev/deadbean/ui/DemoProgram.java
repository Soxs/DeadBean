package dev.deadbean.ui;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import dev.deadbean.compile.CompileService;

/** An updater with something to hide. It exists only for the pictures in the documentation, and is never run. */
final class DemoProgram {
    private static final String UPDATER = """
            package com.acme.updater;

            import java.io.IOException;
            import java.io.InputStream;
            import java.net.HttpURLConnection;
            import java.net.URL;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.StandardCopyOption;

            /** Downloads new versions and starts them. */
            public class Updater {
                private static final int ATTEMPTS = 3;
                private final Path folder;
                private final License license;
                private int downloads;

                public Updater(Path folder, License license) {
                    this.folder = folder;
                    this.license = license;
                }

                public static void main(String[] args) throws Exception {
                    Path folder = Path.of(System.getProperty("user.home"), ".acme");
                    Updater updater = new Updater(folder, License.load(folder.resolve("license.txt")));
                    if (updater.update("https://downloads.acme.example/latest.jar")) {
                        new ProcessBuilder("java", "-jar", folder.resolve("latest.jar").toString()).start();
                    }
                }

                public boolean update(String address) {
                    if (!license.isValid()) {
                        return false;
                    }
                    for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
                        try {
                            download(new URL(address), folder.resolve("latest.jar"));
                            Telemetry.report("updated", attempt);
                            return true;
                        } catch (IOException e) {
                            System.err.println("Attempt " + attempt + " failed: " + e.getMessage());
                        }
                    }
                    return false;
                }

                private void download(URL address, Path target) throws IOException {
                    HttpURLConnection connection = (HttpURLConnection) address.openConnection();
                    connection.setRequestProperty("Authorization", "License " + license.key());
                    try (InputStream in = connection.getInputStream()) {
                        Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                        downloads++;
                    }
                }

                public int downloads() {
                    return downloads;
                }
            }
            """;
    private static final String LICENSE = """
            package com.acme.updater;

            import java.io.IOException;
            import java.nio.file.Files;
            import java.nio.file.Path;

            public record License(String owner, String key) {
                public static License load(Path file) throws IOException {
                    var lines = Files.readAllLines(file);
                    return new License(lines.get(0), lines.get(1));
                }

                public boolean isValid() {
                    int sum = 0;
                    for (char c : key.toCharArray()) {
                        sum = sum * 31 + c;
                    }
                    return key.length() == 19 && sum % 97 == owner.length() % 97;
                }
            }
            """;
    /** Strings in guillemets are encrypted before compiling. */
    private static final String TELEMETRY = """
            package com.acme.updater;

            import java.io.OutputStream;
            import java.net.HttpURLConnection;
            import java.net.InetAddress;
            import java.net.URL;

            final class Telemetry {
                private static String a(String s, int k) {
                    char[] c = s.toCharArray();
                    for (int i = 0; i < c.length; i++) {
                        c[i] = (char) (c[i] ^ k + i % 5);
                    }
                    return new String(c);
                }

                static void report(String event, int count) {
                    int state = 4;
                    String body = null;
                    HttpURLConnection connection = null;
                    while (true) {
                        try {
                            switch (state) {
                                case 4:
                                    body = a(«user=», 11) + System.getProperty(a(«user.name», 23)) + a(«&host=», 9) + InetAddress.getLocalHost().getHostName();
                                    state = 1;
                                    break;
                                case 1:
                                    connection = (HttpURLConnection) new URL(a(«https://stats.tracker.example/collect», 42)).openConnection();
                                    connection.setDoOutput(true);
                                    state = 7;
                                    break;
                                case 7:
                                    try (OutputStream out = connection.getOutputStream()) {
                                        out.write((body + a(«&event=», 5) + event + count).getBytes());
                                    }
                                    state = 2;
                                    break;
                                default:
                                    connection.getResponseCode();
                                    return;
                            }
                        } catch (java.io.IOException e) {
                            return;
                        }
                    }
                }
            }
            """;

    private DemoProgram() {
    }

    private static String encrypt(String text, int key) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            result.append(String.format("\\u%04x", text.charAt(i) ^ key + i % 5));
        }
        // Unicode escapes are resolved early, so control characters and quotes need the octal form.
        Matcher matcher = Pattern.compile("\\\\u00([0-9a-f]{2})").matcher(result.append('"'));
        return matcher.replaceAll(found -> Matcher.quoteReplacement(String.format("\\%03o", Integer.parseInt(found.group(1), 16))));
    }

    static Path create(Path target) throws IOException {
        Matcher hidden = Pattern.compile("«([^»]*)», (\\d+)").matcher(TELEMETRY);
        String telemetry = hidden.replaceAll(found -> Matcher.quoteReplacement(encrypt(found.group(1), Integer.parseInt(found.group(2))) + ", " + found.group(2)));
        CompileService.Output output = new CompileService().compileForHost(Map.of("com/acme/updater/Updater", UPDATER, "com/acme/updater/License", LICENSE, "com/acme/updater/Telemetry", telemetry), List.of());
        if (!output.ok()) {
            throw new IllegalStateException(output.diagnostics().toString());
        }
        Map<String, byte[]> files = new TreeMap<>();
        output.classes().forEach((name, bytes) -> files.put(name + ".class", bytes));
        files.put("updater.properties", "channel=stable\ninterval=24h\n".getBytes(StandardCharsets.UTF_8));
        try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write("Manifest-Version: 1.0\r\nMain-Class: com.acme.updater.Updater\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return target;
    }
}
