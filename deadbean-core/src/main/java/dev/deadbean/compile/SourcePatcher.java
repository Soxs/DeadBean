package dev.deadbean.compile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.decompile.Symbol;
import dev.deadbean.source.JavaOutline;
import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Applies edits made to decompiled Java.
 *
 * <p>Decompiled source seldom compiles as a whole. So only the members that were edited are compiled, with all
 * other bodies left empty, and the results are moved into the original classes. Everything else keeps its
 * original bytecode. When the shape of a class changed, the whole file is compiled instead.
 */
public final class SourcePatcher {
    /**
     * @param classes  new content by internal class name; empty when nothing changed or something failed
     * @param removed  classes that are no longer needed
     * @param changed  names of the members that were compiled, for people
     * @param whole    whether the whole file had to be compiled
     */
    public record Result(Map<String, byte[]> classes, Set<String> removed, List<String> changed, List<Diagnostic> diagnostics, boolean whole) {
        public boolean ok() {
            return diagnostics.stream().noneMatch(Diagnostic::isError);
        }

        public boolean isEmpty() {
            return classes.isEmpty() && removed.isEmpty();
        }

        /** Stores the result in the workspace as one undoable step. */
        public void apply(Workspace workspace, String label) {
            workspace.edit(label, edit -> {
                for (String name : removed) {
                    Workspace.Location location = workspace.find(name);
                    if (location != null) {
                        edit.remove(location.container(), location.entry().path());
                    }
                }
                classes.values().forEach(edit::putClass);
            });
        }
    }

    private final CompileService compiler;

    public SourcePatcher(CompileService compiler) {
        this.compiler = compiler;
    }

    /**
     * @param original what the user saw before editing
     * @param edited   the complete file after editing
     */
    public Result patch(Workspace workspace, Decompilation original, String edited, Work work) {
        SourceEdit edit = new SourceEdit(original.text(), edited);
        if (edit.unchanged) {
            return new Result(Map.of(), Set.of(), List.of(), List.of(), false);
        }
        String outermost = original.className();
        int version = workspace.resolve(outermost).info().major();
        List<Diagnostic> problems = null;
        if (edit.toCompile != null) {
            Set<Integer> withoutImports = new TreeSet<>();
            CompileService.Output output = compiler.compile(Map.of(outermost, edit.stubbed(withoutImports)), workspace, version, work);
            while (!output.ok() && withoutImports.addAll(edit.faultyImports(output.diagnostics()))) {
                output = compiler.compile(Map.of(outermost, edit.stubbed(withoutImports)), workspace, version, work);
            }
            if (output.ok()) {
                try {
                    return graft(workspace, original, edit, output);
                } catch (Graft.NotPossible e) {
                    problems = null;
                }
            } else {
                CompileService.Output partial = compiler.compileDespiteErrors(Map.of(outermost, edit.stubbed(withoutImports)), workspace, version, work);
                if (partial.classes().containsKey(outermost) && partial.diagnostics().stream().noneMatch(problem -> problem.isError() && edit.isEdited(problem.line()))) {
                    List<Diagnostic> harmless = partial.diagnostics().stream().filter(problem -> !problem.isError()).toList();
                    try {
                        return graft(workspace, original, edit, new CompileService.Output(partial.classes(), harmless));
                    } catch (Graft.NotPossible e) {
                        // The mistakes are in something the edit needs.
                    }
                }
                problems = output.diagnostics();
                if (problems.stream().anyMatch(problem -> problem.isError() && edit.isEdited(problem.line()))) {
                    problems = problems.stream().filter(problem -> edit.isEdited(problem.line())).toList();
                }
            }
        }
        CompileService.Output output = compiler.compile(Map.of(outermost, edited), workspace, version, work);
        if (output.ok()) {
            return replaceAll(workspace, outermost, output, version);
        }
        // Errors from the reduced source are about the edit itself, so they are the ones worth showing.
        return new Result(Map.of(), Set.of(), List.of(), problems != null ? problems : output.diagnostics(), problems == null);
    }

    /**
     * Replaces or adds one member.
     *
     * @param member the member's complete source, such as {@code public int size() { return 1; }}
     */
    public Result patchMember(Workspace workspace, Decompilation original, String owner, String name, String desc, String member, Work work) {
        Symbol declaration = name == null ? null : original.declaration(owner, name, desc);
        String text = original.text();
        JavaOutline.Node target = null;
        JavaOutline.Node container = null;
        Symbol ownerDeclaration = original.declaration(owner, null, null);
        for (JavaOutline.Node top : JavaOutline.parse(text)) {
            for (JavaOutline.Node node : top.flatten()) {
                if (declaration != null && node.kind() != JavaOutline.Kind.CLASS && contains(node, declaration)) {
                    target = node;
                }
                boolean isOwner = ownerDeclaration != null ? contains(node, ownerDeclaration) : container == null;
                if (node.kind() == JavaOutline.Kind.CLASS && isOwner) {
                    container = node;
                }
            }
        }
        if (target != null) {
            String edited = text.substring(0, target.start()) + member.strip() + text.substring(target.end());
            return relativeTo(patch(workspace, original, edited, work), edited, target.start(), member);
        }
        if (name != null || container == null) {
            return new Result(Map.of(), Set.of(), List.of(), List.of(new Diagnostic(Diagnostic.Severity.ERROR, 1, 1, 1,
                    (name == null ? Names.dotted(owner) : name) + " does not appear in the decompiled source", "use the assembler for hidden members")), false);
        }
        int close = text.lastIndexOf('}', container.end() - 1);
        String edited = text.substring(0, close) + "\n" + member.strip() + "\n" + text.substring(close);
        return relativeTo(patch(workspace, original, edited, work), edited, close + 1, member);
    }

    /** Makes line numbers count from the member's first line, which is all the caller has seen. */
    private static Result relativeTo(Result result, String edited, int start, String member) {
        int before = (int) edited.substring(0, start).chars().filter(c -> c == '\n').count();
        long length = member.strip().lines().count();
        List<Diagnostic> moved = result.diagnostics().stream().map(problem -> {
            int line = problem.line() - before;
            return line >= 1 && line <= length ? new Diagnostic(problem.severity(), line, problem.column(), problem.length(), problem.message(), problem.hint())
                    : new Diagnostic(problem.severity(), 1, 1, 1, "Another part of the class does not compile (line " + problem.line() + "): " + problem.message(),
                            "that is a mistake of the decompiler; another one may do better, and the assembler can make the change without it");
        }).toList();
        return new Result(result.classes(), result.removed(), result.changed(), moved, result.whole());
    }

    /** A class declaration contains the symbol in its header; a member anywhere before its body. */
    private static boolean contains(JavaOutline.Node node, Symbol symbol) {
        return symbol.start() >= node.start() && symbol.start() < (node.hasBody() ? node.bodyStart() : node.end());
    }

    private Result graft(Workspace workspace, Decompilation original, SourceEdit edit, CompileService.Output output) throws Graft.NotPossible {
        Map<String, ClassNode> compiled = new LinkedHashMap<>();
        output.classes().forEach((name, bytes) -> {
            ClassNode node = new ClassNode(Opcodes.ASM9);
            new ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES);
            compiled.put(name, node);
        });
        Map<String, ClassNode> originals = new LinkedHashMap<>();
        for (String name : DecompileService.family(workspace, original.className())) {
            ClassEntry entry = workspace.resolve(name);
            if (entry != null && entry.isReadable()) {
                originals.put(name, entry.node());
            }
        }
        Map<String, String> paths = paths(original.className(), compiled);
        Graft graft = new Graft(originals, compiled, workspace.hierarchy());
        List<String> changed = new ArrayList<>();
        for (SourceEdit.Member member : edit.toCompile) {
            String owner = owner(member, paths, originals);
            MethodNode method = locate(compiled.get(owner), originals.get(owner), member.node(), edit.lines(member.node()));
            graft.method(owner, method);
            changed.add(member.node().name());
        }
        for (String path : edit.implicitConstructors) {
            String owner = paths.get(path);
            if (owner != null && originals.containsKey(owner)) {
                compiled.get(owner).methods.stream().filter(m -> m.name.equals("<init>")).forEach(m -> graft.method(owner, m));
            }
        }
        for (String path : edit.staticInitializers) {
            String owner = paths.get(path);
            if (owner != null && originals.containsKey(owner)) {
                MethodNode initializer = ClassNodes.method(compiled.get(owner), "<clinit>", "()V");
                if (initializer != null) {
                    graft.method(owner, initializer);
                } else {
                    graft.removeMethod(owner, "<clinit>", "()V");
                }
            }
        }
        for (SourceEdit.Member member : edit.changedFields) {
            String owner = owner(member, paths, originals);
            FieldNode field = compiled.get(owner).fields.stream().filter(f -> f.name.equals(member.node().name())).findFirst()
                    .orElseThrow(() -> new Graft.NotPossible("field " + member.node().name() + " was not compiled"));
            graft.field(owner, field);
            changed.add(member.node().name());
        }
        for (SourceEdit.Member member : edit.removed) {
            String owner = owner(member, paths, originals);
            if (member.node().kind() == JavaOutline.Kind.FIELD) {
                graft.removeField(owner, member.node().name());
            } else {
                Symbol symbol = declaredIn(original, member.node());
                if (symbol == null) {
                    throw new Graft.NotPossible("the removed method " + member.node().name() + " could not be identified");
                }
                // A changed signature shows up as one removal and one addition.
                graft.removeMethod(symbol.owner(), symbol.name(), symbol.desc());
            }
            changed.add(member.node().name());
        }
        Graft.Outcome outcome = graft.finish();
        requireComplete(outcome.classes(), originals);
        return new Result(outcome.classes(), outcome.removedClasses(), changed.stream().distinct().toList(), output.diagnostics(), false);
    }

    /** Refuses a result with methods that the compiler replaced because of mistakes in them, in whichever class they are. */
    private static void requireComplete(Map<String, byte[]> classes, Map<String, ClassNode> originals) throws Graft.NotPossible {
        for (Map.Entry<String, byte[]> type : classes.entrySet()) {
            ClassNode node = new ClassNode(Opcodes.ASM9);
            new ClassReader(type.getValue()).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            ClassNode original = originals.get(type.getKey());
            for (MethodNode method : node.methods) {
                MethodNode before = original == null ? null : ClassNodes.method(original, method.name, method.desc);
                if (isPlaceholder(method) && (before == null || !isPlaceholder(before))) {
                    throw new Graft.NotPossible("method " + method.name + " does not compile");
                }
            }
        }
    }

    private static boolean isPlaceholder(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof LdcInsnNode constant && constant.cst instanceof String text && text.startsWith(CompileService.PLACEHOLDER)) {
                return true;
            }
        }
        return false;
    }

    private static String owner(SourceEdit.Member member, Map<String, String> paths, Map<String, ClassNode> originals) throws Graft.NotPossible {
        String owner = paths.get(member.path());
        if (owner == null || !originals.containsKey(owner)) {
            throw new Graft.NotPossible("class " + member.path() + " is new");
        }
        return owner;
    }

    private static Symbol declaredIn(Decompilation original, JavaOutline.Node node) {
        for (Symbol symbol : original.symbols()) {
            if (symbol.declaration() && symbol.kind() == Symbol.Kind.METHOD && contains(node, symbol)) {
                return symbol;
            }
        }
        return null;
    }

    /** Source nesting, such as {@code /Shop/Item}, to compiled class names. */
    private static Map<String, String> paths(String outermost, Map<String, ClassNode> compiled) {
        Map<String, String> pathOf = new HashMap<>();
        pathOf.put(outermost, "/" + Names.simple(outermost));
        boolean grew = true;
        while (grew) {
            grew = false;
            for (ClassNode node : compiled.values()) {
                for (InnerClassNode inner : node.innerClasses) {
                    if (inner.outerName != null && inner.innerName != null && pathOf.containsKey(inner.outerName) && !pathOf.containsKey(inner.name)
                            && compiled.containsKey(inner.name)) {
                        pathOf.put(inner.name, pathOf.get(inner.outerName) + "/" + inner.innerName);
                        grew = true;
                    }
                }
            }
        }
        Map<String, String> classOf = new HashMap<>();
        pathOf.forEach((name, path) -> classOf.put(path, name));
        return classOf;
    }

    /** Finds a source member in the compiled class by its line numbers, which survive every compiler trick. */
    private static MethodNode locate(ClassNode type, ClassNode original, JavaOutline.Node node, int[] lines) throws Graft.NotPossible {
        for (MethodNode method : type.methods) {
            if ((method.access & Opcodes.ACC_SYNTHETIC) != 0) {
                continue;
            }
            int line = firstLine(method);
            if (line >= lines[0] && line <= lines[1]) {
                return method;
            }
        }
        // Abstract and native methods have no lines, but then there are few candidates.
        for (MethodNode method : type.methods) {
            if (method.name.equals(node.name()) && method.instructions.size() == 0) {
                MethodNode before = ClassNodes.method(original, method.name, method.desc);
                if (before == null || before.access != method.access || before.instructions.size() > 0) {
                    return method;
                }
            }
        }
        throw new Graft.NotPossible("method " + node.name() + " was not found in the compiled class");
    }

    private static int firstLine(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof LineNumberNode line) {
                return line.line;
            }
        }
        return -1;
    }

    private static Result replaceAll(Workspace workspace, String outermost, CompileService.Output output, int version) {
        Map<String, byte[]> classes = new TreeMap<>();
        output.classes().forEach((name, bytes) -> classes.put(name, withVersion(bytes, version)));
        Set<String> gone = new TreeSet<>(DecompileService.family(workspace, outermost));
        gone.removeAll(classes.keySet());
        return new Result(classes, gone, List.of(Names.simple(outermost)), output.diagnostics(), true);
    }

    /** Keeps the class loadable where the original was, unless the code needs something newer. */
    private static byte[] withVersion(byte[] bytes, int version) {
        int compiled = (bytes[6] & 0xFF) << 8 | bytes[7] & 0xFF;
        if (compiled == version || version < compiled && version < Opcodes.V1_8) {
            return bytes;
        }
        byte[] copy = bytes.clone();
        copy[6] = (byte) (version >>> 8);
        copy[7] = (byte) version;
        return copy;
    }
}
