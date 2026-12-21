package dev.deadbean.asm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.module.ModuleDescriptor;
import java.net.URI;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Real code from the JDK and from several compilers must survive disassembly and assembly unchanged. */
class RoundTripTest {
    @ParameterizedTest
    @CsvSource({"java.base,java", "java.base,jdk/internal/org", "java.base,sun/security", "java.desktop,javax/swing", "jdk.compiler,com/sun/tools/javac"})
    void jdkClassesSurvive(String module, String path) {
        List<ClassEntry> classes = TestClasses.jdk(module, path);
        assertTrue(classes.size() > 100, "Too few classes to mean anything: " + classes.size());
        check(classes, TestClasses.of(RoundTripTest.class));
    }

    @Test
    void moduleDeclarationsSurvive() throws Exception {
        List<ClassEntry> modules = new ArrayList<>();
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules"))) {
            for (Path folder : folders) {
                modules.add(ClassEntry.of(Files.readAllBytes(folder.resolve("module-info.class"))));
            }
        }
        assertTrue(modules.size() > 30, "Too few modules to mean anything: " + modules.size());
        check(modules, TestClasses.of(RoundTripTest.class));
        for (ClassEntry entry : modules) {
            String text = Disassembler.disassemble(entry.node(), Disassembler.Options.DEFAULT, null).text();
            byte[] assembled = Assembler.assemble(text, null, TestClasses.of(RoundTripTest.class).hierarchy(), false).bytes();
            assertEquals(ModuleDescriptor.read(new ByteArrayInputStream(entry.bytes())), ModuleDescriptor.read(new ByteArrayInputStream(assembled)), "for Java itself, too");
        }
    }

    /** Assembled output must also satisfy the JVM's own verifier, which checks the computed frames. */
    @Test
    void assembledJarPassesTheVerifier() throws Exception {
        Workspace workspace = TestClasses.open(TestClasses.jarOf(com.google.gson.Gson.class));
        Map<String, byte[]> assembled = new HashMap<>();
        for (ClassEntry entry : workspace.classes(false)) {
            if (entry.info().kind().equals("module")) {
                continue;
            }
            String text = Disassembler.disassemble(entry.node(), Disassembler.Options.DEFAULT, null).text();
            Assembler.Result result = Assembler.assemble(text, null, workspace.hierarchy(), false);
            assertTrue(result.ok(), () -> entry.name() + ": " + result.errors());
            assembled.put(entry.name().replace('/', '.'), result.bytes());
        }
        assertTrue(assembled.size() > 100);
        ClassLoader loader = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = assembled.get(name);
                if (bytes == null) {
                    throw new ClassNotFoundException(name);
                }
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        for (String name : assembled.keySet()) {
            // Listing methods links the class, and linking runs the verifier.
            try {
                Class.forName(name, false, loader).getDeclaredMethods();
            } catch (NoClassDefFoundError optionalDependency) {
                assertTrue(!optionalDependency.getMessage().startsWith("com/google/gson"), name + ": " + optionalDependency);
            }
        }
    }

    private static void check(List<ClassEntry> classes, Workspace workspace) {
        List<String> problems = Parallel.map(classes, Work.NONE, "", entry -> RoundTrip.check(entry, workspace.hierarchy()));
        assertEquals(List.of(), problems.stream().limit(15).toList(), problems.size() + " of " + classes.size() + " classes changed");
    }
}
