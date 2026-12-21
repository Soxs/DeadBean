package dev.deadbean.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.android.dx.cf.direct.DirectClassFile;
import com.android.dx.cf.direct.StdAttributeFactory;
import com.android.dx.command.dexer.DxContext;
import com.android.dx.dex.DexOptions;
import com.android.dx.dex.cf.CfOptions;
import com.android.dx.dex.cf.CfTranslator;
import com.android.dx.dex.file.DexFile;
import dev.deadbean.compile.CompileService;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Workspace;

/** Builds a small Android app from source, so that no binary has to be kept in the repository. */
final class SampleApp {
    private static final String SOURCE = """
            package com.example.notes;

            public class MainActivity {
                private int visits;

                public String greet(String name) {
                    visits++;
                    try {
                        return "Hello " + name.trim() + ", visit " + visits;
                    } catch (NullPointerException e) {
                        return "Hello nobody";
                    }
                }

                public static int sum(int[] values) {
                    int sum = 0;
                    for (int value : values) {
                        sum += value > 10 ? value : value * 2;
                    }
                    return sum;
                }

                static class Helper implements Runnable {
                    public void run() {
                        System.out.println("helping");
                    }
                }
            }
            """;

    private SampleApp() {
    }

    static byte[] dex() throws IOException {
        Workspace empty = new Workspace(new Container("e", "e", Container.Role.PRIMARY, null, null, List.of(), List.of()), List.of());
        CompileService.Output output = new CompileService().compile(Map.of("com/example/notes/MainActivity", SOURCE), empty, 51, Work.NONE);
        if (!output.ok()) {
            throw new IllegalStateException(output.diagnostics().toString());
        }
        DexOptions options = new DexOptions();
        DexFile file = new DexFile(options);
        for (Map.Entry<String, byte[]> type : output.classes().entrySet()) {
            DirectClassFile parsed = new DirectClassFile(type.getValue(), type.getKey() + ".class", true);
            parsed.setAttributeFactory(StdAttributeFactory.THE_ONE);
            file.add(CfTranslator.translate(new DxContext(), parsed, type.getValue(), new CfOptions(), options, file));
        }
        return file.toDex(null, false);
    }

    static Path apk(Path target) throws IOException {
        try (OutputStream out = Files.newOutputStream(target); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> file : Map.of("classes.dex", dex(), "AndroidManifest.xml", manifest(true), "res/raw/note.txt", "hi".getBytes(StandardCharsets.UTF_8)).entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return target;
    }

    // ---- binary XML

    /** Writes the format that {@link BinaryXml} reads. */
    private static final class Writer {
        private final List<String> strings = new ArrayList<>();
        private final ByteArrayOutputStream body = new ByteArrayOutputStream();

        int string(String text) {
            if (text == null) {
                return -1;
            }
            if (!strings.contains(text)) {
                strings.add(text);
            }
            return strings.indexOf(text);
        }

        private static ByteBuffer chunk(int type, int header, int size) {
            return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).putShort((short) type).putShort((short) header).putInt(size);
        }

        /** @param attributes name, then a text, a number or a boolean */
        Writer start(String name, Object... attributes) {
            ByteBuffer chunk = chunk(0x0102, 16, 16 + 20 + attributes.length / 2 * 20).putInt(1).putInt(-1);
            chunk.putInt(-1).putInt(string(name)).putShort((short) 20).putShort((short) 20).putShort((short) (attributes.length / 2)).putShort((short) 0).putShort((short) 0).putShort((short) 0);
            for (int i = 0; i < attributes.length; i += 2) {
                String key = (String) attributes[i];
                boolean android = key.startsWith("android:");
                chunk.putInt(android ? string("http://schemas.android.com/apk/res/android") : -1).putInt(string(key.replace("android:", "")));
                Object value = attributes[i + 1];
                chunk.putInt(value instanceof String text ? string(text) : -1).putShort((short) 8).put((byte) 0);
                chunk.put((byte) (value instanceof String ? 3 : value instanceof Boolean ? 0x12 : 0x10));
                chunk.putInt(value instanceof String text ? string(text) : value instanceof Boolean flag ? flag ? -1 : 0 : (Integer) value);
            }
            body.writeBytes(chunk.array());
            return this;
        }

        Writer end(String name) {
            body.writeBytes(chunk(0x0103, 16, 24).putInt(1).putInt(-1).putInt(-1).putInt(string(name)).array());
            return this;
        }

        byte[] finish(boolean utf8) {
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            int[] offsets = new int[strings.size()];
            for (int i = 0; i < offsets.length; i++) {
                offsets[i] = text.size();
                String string = strings.get(i);
                if (utf8) {
                    byte[] bytes = string.getBytes(StandardCharsets.UTF_8);
                    text.write(string.length());
                    text.write(bytes.length);
                    text.writeBytes(bytes);
                    text.write(0);
                } else {
                    text.writeBytes(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) string.length()).array());
                    text.writeBytes(string.getBytes(StandardCharsets.UTF_16LE));
                    text.write(0);
                    text.write(0);
                }
            }
            while (text.size() % 4 != 0) {
                text.write(0);
            }
            int header = 28;
            ByteBuffer pool = chunk(0x0001, header, header + offsets.length * 4 + text.size()).putInt(offsets.length).putInt(0).putInt(utf8 ? 0x100 : 0).putInt(header + offsets.length * 4).putInt(0);
            for (int offset : offsets) {
                pool.putInt(offset);
            }
            pool.put(text.toByteArray());
            ByteBuffer namespace = chunk(0x0100, 16, 24).putInt(1).putInt(-1).putInt(strings.indexOf("android")).putInt(strings.indexOf("http://schemas.android.com/apk/res/android"));
            ByteBuffer file = chunk(0x0003, 8, 8 + pool.capacity() + 24 + body.size());
            return file.put(pool.array()).put(namespace.array()).put(body.toByteArray()).array();
        }
    }

    static byte[] manifest(boolean utf8) {
        Writer xml = new Writer();
        xml.string("android");
        xml.start("manifest", "package", "com.example.notes", "android:versionCode", 7, "android:versionName", "1.2 <beta> \"ü\"");
        xml.start("uses-sdk", "android:minSdkVersion", 21, "android:targetSdkVersion", 34).end("uses-sdk");
        xml.start("uses-permission", "android:name", "android.permission.INTERNET").end("uses-permission");
        xml.start("uses-permission", "android:name", "android.permission.READ_SMS").end("uses-permission");
        xml.start("application", "android:debuggable", true, "android:allowBackup", false);
        xml.start("activity", "android:name", ".MainActivity", "android:exported", true);
        xml.start("intent-filter");
        xml.start("action", "android:name", "android.intent.action.MAIN").end("action");
        xml.start("category", "android:name", "android.intent.category.LAUNCHER").end("category");
        xml.end("intent-filter").end("activity");
        xml.start("service", "android:name", "com.example.notes.Sync", "android:exported", false).end("service");
        return xml.end("application").end("manifest").finish(utf8);
    }
}
