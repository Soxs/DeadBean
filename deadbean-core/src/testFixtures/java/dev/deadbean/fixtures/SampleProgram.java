package dev.deadbean.fixtures;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import dev.deadbean.compile.CompileService;

/** A small program for tests to work on. */
public final class SampleProgram {
    private static final String MAIN = """
            package com.example;

            import java.util.List;

            public class Main implements Runnable {
                private static final int LIMIT = 3;
                private final License license = new License("trial");
                int runs;

                public static void main(String[] args) {
                    Main main = new Main();
                    main.run();
                    System.out.println(greet(args.length == 0 ? "world" : args[0]));
                    System.out.println("licensed: " + main.license.isValid());
                }

                static String greet(String name) {
                    return "Hello " + name + "!";
                }

                @Override
                public void run() {
                    runs++;
                    if (runs > LIMIT && !license.isValid()) {
                        throw new IllegalStateException("The trial is over");
                    }
                }

                public int total(List<Integer> numbers) {
                    int sum = 0;
                    for (int number : numbers) {
                        sum += number;
                    }
                    return sum;
                }

                public int total(int a, int b) {
                    return a + b;
                }
            }
            """;
    private static final String LICENSE = """
            package com.example;

            public class License {
                private final String key;

                public License(String key) {
                    this.key = key;
                }

                public boolean isValid() {
                    return Secrets.reveal("khoor").equals(key);
                }

                public String key() {
                    return key;
                }
            }
            """;
    private static final String SECRETS = """
            package com.example;

            public final class Secrets {
                public static final String URL = "https://licenses.example.com/check";

                public static String reveal(String text) {
                    char[] chars = text.toCharArray();
                    for (int i = 0; i < chars.length; i++) {
                        chars[i] = (char) (chars[i] - 3);
                    }
                    return new String(chars);
                }
            }
            """;

    private SampleProgram() {
    }

    /** Writes {@code sample.jar} with a main class, a licence check with a hidden string, and two other files. */
    public static Path create(Path folder) throws IOException {
        CompileService.Output output = new CompileService().compileForHost(Map.of("com/example/Main", MAIN, "com/example/License", LICENSE, "com/example/Secrets", SECRETS), List.of());
        if (!output.ok()) {
            throw new IllegalStateException(output.diagnostics().toString());
        }
        Map<String, byte[]> files = new TreeMap<>();
        output.classes().forEach((name, bytes) -> files.put(name + ".class", bytes));
        files.put("config/app.properties", "server=licenses.example.com\ntimeout=30\n".getBytes(StandardCharsets.UTF_8));
        files.put("icon.bin", new byte[] {1, 2, 3, 0, (byte) 0xFF});
        Path target = folder.resolve("sample.jar");
        try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write("Manifest-Version: 1.0\r\nMain-Class: com.example.Main\r\n\r\n".getBytes(StandardCharsets.UTF_8));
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
