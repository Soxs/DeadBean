package dev.deadbean.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import dev.deadbean.asm.Assembler;
import dev.deadbean.support.Sources;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JvmServiceTest {
    @TempDir
    Path folder;

    /** Starts a small program, copies its classes, changes one while it runs, and watches the output change. */
    @Test
    void aRunningProgramCanBeReadAndChanged() throws Exception {
        Workspace program = Sources.compile("package live; public class Loop { static String word() { return \"before\"; }"
                + " public static void main(String[] a) throws Exception { while (true) { System.out.println(word()); System.out.flush(); Thread.sleep(50); } } }");
        for (ClassEntry entry : program.classes(false)) {
            Path file = folder.resolve("classes").resolve(entry.name() + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, entry.bytes());
        }
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "-XX:+EnableDynamicAgentLoading", "-cp", folder.resolve("classes").toString(), "live.Loop").start();
        try (JvmService service = new JvmService(folder.resolve("cache")); BufferedReader output = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            assertEquals("before", output.readLine());
            String pid = String.valueOf(process.pid());
            assertTrue(service.list().stream().anyMatch(jvm -> jvm.pid().equals(pid) && jvm.name().contains("live.Loop")), service.list().toString());

            Workspace workspace = service.open(pid, null, Work.NONE);
            assertNotNull(workspace.find("live/Loop"));
            assertEquals(1, workspace.classes(false).size(), workspace.classes(false).toString());
            assertTrue(service.isConnected(workspace));

            Assembler.Result edited = Assembler.assemble("static java.lang.String word() {\n ldc \"after\"\n areturn\n}", workspace.find("live/Loop").entry().node(), workspace.hierarchy(), false);
            workspace.edit("patch", edit -> edit.putClass(edited.bytes()));
            assertEquals(Map.of(), service.push(workspace));
            // Attaching can take a while on a busy machine, and all that time the program keeps printing.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            String line = output.readLine();
            while (!line.equals("after") && System.nanoTime() < deadline) {
                line = output.readLine();
            }
            assertEquals("after", line);

            Assembler.Result impossible = Assembler.assemble("static int extra;", workspace.find("live/Loop").entry().node(), workspace.hierarchy(), false);
            workspace.edit("grow", edit -> edit.putClass(impossible.bytes()));
            assertTrue(service.push(workspace).get("live/Loop").contains("schema change") || !service.push(workspace).isEmpty(), "JVMs refuse new fields");
            workspace.close();
            assertTrue(!service.isConnected(workspace));
        } finally {
            // Its files can only be deleted once it has really ended.
            process.destroyForcibly().waitFor();
        }
    }
}
