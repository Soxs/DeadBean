package dev.deadbean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import dev.deadbean.mapping.MappingApplier;
import dev.deadbean.mapping.NameGenerator;
import dev.deadbean.search.SearchService;
import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceExporter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A program with 1,300 classes has to do exactly the same after DeadBean has been through all of it. */
class RealProgramTest {
    @TempDir
    Path folder;

    private String run(Path program, Path input) {
        try {
            Process process = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-jar", program.toString(), input.toString()).redirectErrorStream(true).start();
            process.getOutputStream().close();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.waitFor(), output);
            return output;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void renameEverything(Workspace workspace) {
        NameGenerator.Proposal proposal = NameGenerator.propose(workspace, new NameGenerator.Options(true, SearchService.Scope.ALL), Work.NONE);
        assertTrue(proposal.mappings().size() > 9_000, proposal.mappings().toString());
        MappingApplier.Result result = MappingApplier.apply(workspace, proposal.mappings(), "Rename everything", MappingApplier.Options.DEFAULT, Work.NONE);
        assertEquals(List.of(), result.warnings(), "Made up names never clash");
    }

    private static void deobfuscate(DeadBean app, Workspace workspace) {
        var result = app.transformers().run(workspace, app.transformers().select(List.of()), SearchService.Scope.ALL, Work.NONE);
        assertEquals(List.of(), result.warnings());
        result.apply(workspace);
    }

    @Test
    void aDecompilerStillWorksAfterRewritingIt() throws Exception {
        Path original = TestClasses.jarOf(org.benf.cfr.reader.Main.class);
        Path input = folder.resolve("Input.class");
        Files.write(input, WorkspaceExporter.class.getResourceAsStream("WorkspaceExporter.class").readAllBytes());
        try (DeadBean app = new DeadBean(folder.resolve("home"))) {
            Workspace workspace = app.open(original, Work.NONE);
            deobfuscate(app, workspace);
            Path cleaned = folder.resolve("cleaned.jar");
            WorkspaceExporter.export(workspace, cleaned, Work.NONE);
            renameEverything(workspace);
            Path renamed = folder.resolve("renamed.jar");
            WorkspaceExporter.export(workspace, renamed, Work.NONE);

            CompletableFuture<String> expected = CompletableFuture.supplyAsync(() -> run(original, input));
            CompletableFuture<String> afterCleaning = CompletableFuture.supplyAsync(() -> run(cleaned, input));
            String afterRenaming = run(renamed, input);
            assertTrue(expected.get().contains("class WorkspaceExporter"), expected.get());
            assertEquals(expected.get(), afterCleaning.get());
            assertEquals(expected.get(), afterRenaming);
        }
    }
}
