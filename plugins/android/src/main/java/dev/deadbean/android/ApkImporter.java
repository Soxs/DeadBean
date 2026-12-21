package dev.deadbean.android;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipFile;

import com.googlecode.d2j.dex.BaseDexExceptionHandler;
import com.googlecode.d2j.dex.Dex2jar;
import com.googlecode.d2j.reader.DexFileReader;
import com.googlecode.d2j.reader.MultiDexFileReader;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Importer;
import dev.deadbean.workspace.WorkspaceLoader;

/** Opens Android packages and DEX files. The code is converted to ordinary classes, and binary XML to text. */
final class ApkImporter implements Importer {
    /** Counts the methods that could not be converted. Each of them throws an exception that says so. */
    private static final class Failures extends BaseDexExceptionHandler {
        private int methods;

        @Override
        public void handleMethodTranslateException(com.googlecode.d2j.Method method, com.googlecode.d2j.node.DexMethodNode node, org.objectweb.asm.MethodVisitor out, Exception problem) {
            methods++;
            super.handleMethodTranslateException(method, node, out, problem);
        }
    }

    @Override
    public String name() {
        return "Android app";
    }

    @Override
    public List<String> extensions() {
        return List.of("apk", "dex");
    }

    private static boolean isDex(byte[] data) {
        return data.length > 112 && data[0] == 'd' && data[1] == 'e' && data[2] == 'x' && data[3] == '\n';
    }

    @Override
    public boolean accepts(Path file, byte[] data) {
        if (isDex(data)) {
            return true;
        }
        if (data.length < 22 || data[0] != 'P' || data[1] != 'K') {
            return false;
        }
        try (ZipFile zip = new ZipFile(file.toFile())) {
            return zip.getEntry("classes.dex") != null;
        } catch (IOException e) {
            // Some apps are damaged on purpose, so that ordinary zip programs give up. DeadBean's own reader copes.
            return file.toString().toLowerCase(Locale.ROOT).endsWith(".apk");
        }
    }

    @Override
    public Imported load(Path file, byte[] data, Work work) throws IOException {
        List<String> notes = new ArrayList<>();
        List<Entry> entries = new ArrayList<>();
        List<DexFileReader> code = new ArrayList<>();
        if (isDex(data)) {
            code.add(new DexFileReader(data));
        } else {
            for (Entry entry : WorkspaceLoader.readArchive(data, notes, work)) {
                byte[] bytes = entry.bytes();
                if (entry.path().matches("classes\\d*\\.dex") && isDex(bytes)) {
                    code.add(new DexFileReader(bytes));
                } else if (BinaryXml.isBinaryXml(bytes)) {
                    String text = BinaryXml.decode(bytes);
                    entries.add(text == null ? entry : new FileEntry(entry.path(), text.getBytes(StandardCharsets.UTF_8)));
                } else {
                    entries.add(entry);
                }
            }
        }
        if (code.isEmpty()) {
            notes.add("This package contains no code");
        } else {
            work.progress(0, 0, "Converting Android code");
            entries.addAll(convert(code, notes, work));
        }
        notes.add("Android code was converted to Java classes. Saving writes a jar, not an app that can be installed");
        return new Imported(entries, notes);
    }

    private static List<Entry> convert(List<DexFileReader> code, List<String> notes, Work work) throws IOException {
        Failures failures = new Failures();
        Path folder = Files.createTempDirectory("deadbean-android");
        Path jar = folder.resolve("classes.jar");
        try {
            Dex2jar.from(new MultiDexFileReader(code)).withExceptionHandler(failures).reUseReg(false).topoLogicalSort().skipDebug(false).optimizeSynchronized(true).computeFrames(true).to(jar);
            work.check();
            if (failures.methods > 0) {
                notes.add(failures.methods + (failures.methods == 1 ? " method" : " methods") + " could not be converted and only throw an exception now");
            }
            return WorkspaceLoader.readArchive(Files.readAllBytes(jar), notes, work).stream().filter(entry -> entry instanceof ClassEntry).toList();
        } catch (RuntimeException e) {
            throw new IOException("The Android code could not be converted: " + e.getMessage(), e);
        } finally {
            Files.deleteIfExists(jar);
            Files.deleteIfExists(folder);
        }
    }
}
