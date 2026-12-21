package dev.deadbean.mapping;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.Remapper;

/**
 * Renames things throughout a workspace so that the program still works afterwards.
 *
 * <p>Methods that override each other are renamed together. Methods that implement something from a library keep
 * their name, because the library would no longer find them. References in lambdas, annotations, reflection
 * strings and resource files follow along.
 */
public final class MappingApplier {
    /**
     * @param updateStrings   also change string constants that are exactly the name of a renamed class
     * @param updateResources also change class names in the manifest, service files and other text files
     */
    public record Options(boolean updateStrings, boolean updateResources) {
        public static final Options DEFAULT = new Options(true, true);
    }

    /** @param effective what will really be renamed, with overrides added and impossible names left out */
    public record Plan(Mappings effective, List<String> warnings) {
    }

    /** @param applied null-free mappings from old to new names, for exporting later */
    public record Result(Mappings applied, int classesChanged, int filesChanged, List<String> warnings) {
    }

    private static final Set<String> CLASS_ATTRIBUTES = Set.of("Main-Class", "Premain-Class", "Agent-Class", "Launcher-Agent-Class", "Start-Class");
    private static final Pattern QUALIFIED = Pattern.compile("[\\p{L}\\p{N}_$]+(?:[./][\\p{L}\\p{N}_$]+)+");
    private static final int LARGEST_TEXT = 4 << 20;

    private final Workspace workspace;
    private final Hierarchy hierarchy;
    private final Mappings effective = new Mappings();
    private final Set<String> warnings = new LinkedHashSet<>();
    private final OverrideGroups groups;

    private MappingApplier(Workspace workspace) {
        this.workspace = workspace;
        this.hierarchy = workspace.hierarchy();
        this.groups = new OverrideGroups(workspace);
    }

    // ---- planning

    /** Works out what a set of renames would do, without changing anything. */
    public static Plan plan(Workspace workspace, Mappings requested) {
        MappingApplier applier = new MappingApplier(workspace);
        applier.planClasses(requested);
        applier.planFields(requested);
        applier.planMethods(requested);
        applier.planRecords();
        applier.takeBackConflicts();
        return new Plan(applier.effective, List.copyOf(applier.warnings));
    }

    private boolean isEditable(String className) {
        Workspace.Location location = workspace.find(className);
        return location != null && location.container().role() != Container.Role.LIBRARY;
    }

    private void planClasses(Mappings requested) {
        Set<String> taken = new HashSet<>();
        for (Container container : workspace.containers()) {
            taken.addAll(container.classes().keySet());
        }
        taken.removeAll(requested.classes().keySet());
        int missing = 0;
        for (Map.Entry<String, String> rename : requested.classes().entrySet()) {
            String from = rename.getKey();
            String to = rename.getValue();
            if (!isEditable(from)) {
                if (workspace.find(from) != null) {
                    warnings.add(Names.dotted(from) + " belongs to a library and keeps its name");
                } else {
                    missing++;
                }
                continue;
            }
            if (!isLegalClassName(to)) {
                warnings.add("'" + to + "' is not a possible class name, so " + Names.dotted(from) + " keeps its name");
            } else if (!taken.add(to)) {
                warnings.add("There is already a class " + Names.dotted(to) + ", so " + Names.dotted(from) + " keeps its name");
                taken.add(from);
            } else {
                effective.mapClass(from, to);
            }
        }
        if (missing > 0) {
            warnings.add(missing + (missing == 1 ? " class in the mappings is" : " classes in the mappings are") + " not in this workspace");
        }
        // Nested classes move with their outer class unless they have a name of their own.
        for (Container container : workspace.editable()) {
            for (String name : container.classes().keySet()) {
                String implied = effective.mapClass(name);
                if (!implied.equals(name) && !effective.classes().containsKey(name)) {
                    effective.mapClass(name, implied);
                }
            }
        }
    }

    private static boolean isLegalClassName(String name) {
        if (name.isEmpty() || name.startsWith("/") || name.endsWith("/") || name.contains("//")) {
            return false;
        }
        return name.chars().noneMatch(c -> c == '.' || c == ';' || c == '[' || c == '<' || c == '>' || c == ':' || Character.isWhitespace(c));
    }

    private static boolean isLegalMemberName(String name) {
        return !name.isEmpty() && name.chars().noneMatch(c -> c == '.' || c == ';' || c == '[' || c == '/' || c == '<' || c == '>' || Character.isWhitespace(c));
    }

    private void planFields(Mappings requested) {
        requested.fields().forEach((member, to) -> {
            Hierarchy.Declaration declaration = findField(member);
            if (declaration == null) {
                return;
            }
            String owner = declaration.owner().name();
            MemberInfo field = declaration.member();
            if (!isEditable(owner)) {
                warnings.add(Names.dotted(owner) + "." + field.name() + " belongs to a library and keeps its name");
            } else if (!isLegalMemberName(to)) {
                warnings.add("'" + to + "' is not a possible field name, so " + member + " keeps its name");
            } else if (isTaken(declaration.owner(), false, to, field.desc(), requested)) {
                warnings.add(Names.dotted(owner) + " already has a field " + to + ", so " + field.name() + " keeps its name");
            } else {
                effective.mapField(owner, field.name(), field.desc(), to);
            }
        });
    }

    private Hierarchy.Declaration findField(Mappings.Member member) {
        ClassEntry entry = workspace.resolve(member.owner());
        if (entry == null) {
            return null;
        }
        if (member.desc() != null) {
            return hierarchy.findField(member.owner(), member.name(), member.desc());
        }
        MemberInfo own = entry.info().field(member.name(), null);
        return own != null ? new Hierarchy.Declaration(entry, own) : null;
    }

    /** Whether a class has a member that already goes by the new name and is not being renamed itself. */
    private static boolean isTaken(ClassEntry owner, boolean method, String name, String desc, Mappings requested) {
        MemberInfo existing = method ? owner.info().method(name, desc) : owner.info().field(name, desc);
        if (existing == null) {
            return false;
        }
        return method ? requested.method(owner.name(), name, desc) == null : requested.field(owner.name(), name, desc) == null;
    }

    private void planMethods(Mappings requested) {
        requested.methods().forEach((member, to) -> {
            if (member.name().startsWith("<")) {
                warnings.add("Constructors and initializers cannot be renamed");
                return;
            }
            Hierarchy.Declaration declaration = hierarchy.findMethod(member.owner(), member.name(), member.desc());
            if (declaration == null) {
                return;
            }
            String label = Names.dotted(declaration.owner().name()) + "." + member.name();
            if (!isLegalMemberName(to)) {
                warnings.add("'" + to + "' is not a possible method name, so " + label + " keeps its name");
                return;
            }
            if (to.equals(effective.method(declaration.owner().name(), member.name(), member.desc()))) {
                // Planned together with another method of its group.
                return;
            }
            if (isFoundByName(declaration.owner(), declaration.member())) {
                warnings.add("The JVM looks for " + label + " by its name, so it keeps it");
                return;
            }
            Set<ClassEntry> group = groups.of(declaration);
            for (ClassEntry entry : group) {
                if (!isEditable(entry.name())) {
                    warnings.add(label + " implements " + Names.dotted(entry.name()) + "." + member.name() + " from a library and keeps its name");
                    return;
                }
            }
            for (ClassEntry entry : group) {
                String planned = effective.method(entry.name(), member.name(), member.desc());
                if (planned != null && !planned.equals(to)) {
                    warnings.add(label + " overrides a method already renamed to " + planned + ", so " + to + " is ignored");
                    return;
                }
                if (isTaken(entry, true, to, member.desc(), requested)) {
                    warnings.add(Names.dotted(entry.name()) + " already has a method " + to + " with these parameters, so " + label + " keeps its name");
                    return;
                }
            }
            for (ClassEntry entry : group) {
                warnAboutMissingParents(entry, member.name());
                effective.mapMethod(entry.name(), member.name(), member.desc(), to);
            }
        });
    }

    /** The two methods every enum has, which {@code EnumMap}, switches and many others rely on. */
    static boolean isFoundByName(ClassEntry owner, MemberInfo method) {
        return owner.info().isEnum() && (method.name().equals("values") && method.desc().equals("()[L" + owner.name() + ";")
                || method.name().equals("valueOf") && method.desc().equals("(Ljava/lang/String;)L" + owner.name() + ";"));
    }

    private void takeBackConflicts() {
        Set<String> changed = null;
        while (true) {
            Map<Mappings.Member, String> conflicts = NameConflicts.find(workspace, effective, changed);
            if (conflicts.isEmpty()) {
                return;
            }
            // Every member that gets its old name back can stand in the way of another one.
            changed = new TreeSet<>();
            for (Map.Entry<Mappings.Member, String> conflict : conflicts.entrySet()) {
                Mappings.Member member = conflict.getKey();
                String to = (member.isMethod() ? effective.methods() : effective.fields()).get(member);
                if (to != null) {
                    warnings.add(Names.dotted(member.owner()) + "." + member.name() + " keeps its name, because as " + to + " it " + conflict.getValue());
                    takeBack(member, changed);
                }
            }
        }
    }

    private void takeBack(Mappings.Member member, Set<String> changed) {
        ClassEntry owner = workspace.resolve(member.owner());
        if (!member.isMethod()) {
            effective.forget(member);
            changed.add(member.owner());
            MemberInfo accessor = owner.info().isRecord() ? owner.info().method(member.name(), "()" + member.desc()) : null;
            if (accessor != null && effective.method(member.owner(), accessor.name(), accessor.desc()) != null) {
                takeBack(new Mappings.Member(member.owner(), accessor.name(), accessor.desc()), changed);
            }
            return;
        }
        for (ClassEntry entry : groups.of(new Hierarchy.Declaration(owner, owner.info().method(member.name(), member.desc())))) {
            effective.forget(new Mappings.Member(entry.name(), member.name(), member.desc()));
            changed.add(entry.name());
            Mappings.Member field = new Mappings.Member(entry.name(), member.name(), member.desc().substring(member.desc().indexOf(')') + 1));
            if (entry.info().isRecord() && member.desc().startsWith("()")) {
                effective.forget(field);
            }
        }
    }

    /** Names of one or two letters come from an obfuscator, never from a library. */
    private void warnAboutMissingParents(ClassEntry entry, String method) {
        if (method.length() > 2 && !hierarchy.isComplete(entry.name())) {
            String parent = hierarchy.ancestors(entry.name()).stream().filter(name -> !hierarchy.isKnown(name)).findFirst().orElse("?");
            warnings.add(Names.dotted(entry.name()) + "." + method + " may implement something from " + Names.dotted(parent)
                    + ", which is missing; add that library to be sure");
        }
    }

    /** A record's field, accessor and component share one name. */
    private void planRecords() {
        Map<Mappings.Member, String> fields = new TreeMap<>(effective.fields());
        fields.forEach((field, to) -> {
            ClassEntry entry = workspace.resolve(field.owner());
            String accessor = "()" + field.desc();
            if (entry != null && entry.info().isRecord() && entry.info().method(field.name(), accessor) != null
                    && effective.method(field.owner(), field.name(), accessor) == null
                    && entry.info().method(to, accessor) == null) {
                effective.mapMethod(field.owner(), field.name(), accessor, to);
            }
        });
        new TreeMap<>(effective.methods()).forEach((method, to) -> {
            ClassEntry entry = workspace.resolve(method.owner());
            if (entry != null && entry.info().isRecord() && method.desc().startsWith("()")) {
                String desc = method.desc().substring(2);
                if (entry.info().field(method.name(), desc) != null && effective.field(method.owner(), method.name(), desc) == null
                        && entry.info().field(to, desc) == null) {
                    effective.mapField(method.owner(), method.name(), desc, to);
                }
            }
        });
    }

    // ---- applying

    /** Applies renames as one undoable step. */
    public static Result apply(Workspace workspace, Mappings requested, String label, Options options, Work work) {
        Plan plan = plan(workspace, requested);
        return new MappingApplier(workspace).apply(plan, label, options, work);
    }

    private Result apply(Plan plan, String label, Options options, Work work) {
        warnings.addAll(plan.warnings());
        Mappings names = plan.effective();
        if (names.isEmpty()) {
            return new Result(names, 0, 0, List.copyOf(warnings));
        }
        record Rewritten(Container container, Entry before, byte[] after, String path) {
        }
        record Item(Container container, Entry entry) {
        }
        List<Item> items = new ArrayList<>();
        for (Container container : workspace.editable()) {
            container.entries().values().forEach(entry -> items.add(new Item(container, entry)));
        }
        Map<String, String> memo = new ConcurrentHashMap<>();
        List<Rewritten> rewritten = Parallel.map(items, work, "Renaming", item -> {
            if (item.entry() instanceof ClassEntry type) {
                byte[] bytes = rename(type, names, options, memo);
                return bytes == null ? null : new Rewritten(item.container(), type, bytes, null);
            }
            if (options.updateResources() && item.entry() instanceof FileEntry file) {
                String path = renamePath(file.path(), names);
                byte[] bytes = renameText(file, names);
                return bytes == null && path.equals(file.path()) ? null : new Rewritten(item.container(), file, bytes == null ? file.bytes() : bytes, path);
            }
            return null;
        });
        workspace.edit(label, edit -> {
            edit.renames(names);
            for (Rewritten change : rewritten) {
                if (change.before() instanceof ClassEntry type) {
                    edit.replaceClass(change.container(), type, change.after());
                } else {
                    if (!change.path().equals(change.before().path())) {
                        edit.remove(change.container(), change.before().path());
                    }
                    byte[] content = change.after();
                    edit.put(change.container(), new FileEntry(change.path(), () -> content, change.before().meta()));
                }
            }
        });
        if (!workspace.notes().all().isEmpty()) {
            workspace.notes().rekey(key -> renameNote(key, names));
        }
        int classes = (int) rewritten.stream().filter(change -> change.before() instanceof ClassEntry).count();
        return new Result(names, classes, rewritten.size() - classes, List.copyOf(warnings));
    }

    private static String renameNote(String key, Mappings names) {
        int dot = key.indexOf('.');
        if (dot < 0) {
            return names.mapClass(key);
        }
        String owner = key.substring(0, dot);
        String member = key.substring(dot + 1);
        int open = member.indexOf('(');
        String renamed;
        if (open < 0) {
            renamed = names.fields().entrySet().stream().filter(e -> e.getKey().owner().equals(owner) && e.getKey().name().equals(member))
                    .map(Map.Entry::getValue).findFirst().orElse(member);
        } else {
            String to = names.method(owner, member.substring(0, open), member.substring(open));
            renamed = (to == null ? member.substring(0, open) : to) + names.mapDescriptor(member.substring(open));
        }
        return names.mapClass(owner) + "." + renamed;
    }

    /** The class with new names, or null when none of them occur in it. */
    private byte[] rename(ClassEntry entry, Mappings names, Options options, Map<String, String> memo) {
        if (!entry.isReadable()) {
            if (names.classes().containsKey(entry.name())) {
                synchronized (warnings) {
                    warnings.add(Names.dotted(entry.name()) + " is damaged and could not be renamed");
                }
            }
            return null;
        }
        boolean[] changed = new boolean[1];
        WorkspaceRemapper remapper = new WorkspaceRemapper(entry.name(), names, memo, changed);
        try {
            return write(entry, remapper, options, changed);
        } catch (RuntimeException e) {
            // Usually a malformed generic signature, which is only decoration.
            remapper.skipSignatures = true;
            return write(entry, remapper, options, changed);
        }
    }

    private static byte[] write(ClassEntry entry, WorkspaceRemapper renamer, Options options, boolean[] changed) {
        ClassWriter writer = new ClassWriter(0);
        entry.reader().accept(new ClassRemapper(Opcodes.ASM9, writer, renamer) {
            @Override
            public FieldVisitor visitField(int access, String name, String desc, String signature, Object value) {
                Object constant = value instanceof String text && options.updateStrings() ? renamer.text(text) : value;
                return super.visitField(access, name, desc, signature, constant);
            }

            @Override
            protected MethodVisitor createMethodRemapper(MethodVisitor method) {
                return new MethodRemapper(Opcodes.ASM9, method, renamer) {
                    @Override
                    public void visitLdcInsn(Object value) {
                        super.visitLdcInsn(value instanceof String text && options.updateStrings() ? renamer.text(text) : value);
                    }
                };
            }

            @Override
            protected AnnotationVisitor createAnnotationRemapper(String desc, AnnotationVisitor annotation) {
                AnnotationVisitor renamed = super.createAnnotationRemapper(desc, annotation);
                if (!options.updateStrings() || renamed == null) {
                    return renamed;
                }
                return new AnnotationVisitor(Opcodes.ASM9, renamed) {
                    @Override
                    public void visit(String name, Object value) {
                        super.visit(name, value instanceof String text ? renamer.text(text) : value);
                    }
                };
            }
        }, 0);
        return changed[0] ? writer.toByteArray() : null;
    }

    private final class WorkspaceRemapper extends Remapper {
        private final String self;
        private final Mappings names;
        private final Map<String, String> memo;
        private final boolean[] changed;
        private boolean skipSignatures;

        WorkspaceRemapper(String self, Mappings names, Map<String, String> memo, boolean[] changed) {
            super(Opcodes.ASM9);
            this.self = self;
            this.names = names;
            this.memo = memo;
            this.changed = changed;
        }

        private String note(String from, String to) {
            if (to == null || to.equals(from)) {
                return from;
            }
            changed[0] = true;
            return to;
        }

        @Override
        public String map(String internalName) {
            return note(internalName, names.classes().getOrDefault(internalName, internalName));
        }

        @Override
        public String mapSignature(String signature, boolean typeSignature) {
            return skipSignatures ? null : super.mapSignature(signature, typeSignature);
        }

        @Override
        public String mapMethodName(String owner, String name, String desc) {
            if (names.methods().isEmpty() || owner.startsWith("[") || name.startsWith("<")) {
                return name;
            }
            return note(name, memo.computeIfAbsent("m " + owner + ' ' + name + desc, key -> {
                String direct = names.method(owner, name, desc);
                if (direct != null) {
                    return direct;
                }
                Hierarchy.Declaration declaration = hierarchy.findMethod(owner, name, desc);
                String inherited = declaration == null ? null : names.method(declaration.owner().name(), name, desc);
                return inherited == null ? name : inherited;
            }));
        }

        @Override
        public String mapFieldName(String owner, String name, String desc) {
            if (names.fields().isEmpty()) {
                return name;
            }
            return note(name, memo.computeIfAbsent("f " + owner + ' ' + name + ' ' + desc, key -> {
                String direct = names.field(owner, name, desc);
                if (direct != null) {
                    return direct;
                }
                Hierarchy.Declaration declaration = hierarchy.findField(owner, name, desc);
                String inherited = declaration == null ? null : names.field(declaration.owner().name(), name, desc);
                return inherited == null ? name : inherited;
            }));
        }

        @Override
        public String mapRecordComponentName(String owner, String name, String desc) {
            return mapFieldName(owner, name, desc);
        }

        @Override
        public String mapAnnotationAttributeName(String annotation, String name) {
            if (names.methods().isEmpty() || annotation.length() < 3) {
                return name;
            }
            String owner = annotation.substring(1, annotation.length() - 1);
            ClassEntry entry = workspace.resolve(owner);
            MemberInfo element = entry == null ? null : entry.info().method(name, null);
            return element == null ? name : note(name, names.method(owner, name, element.desc()));
        }

        /** Class names in strings are used for reflection. Short names could mean anything, so they are left alone. */
        String text(String value) {
            if (value.length() > 512 || value.indexOf('.') < 0 && value.indexOf('/') < 0) {
                return value;
            }
            String neighbour = fileOfNeighbour(value);
            if (neighbour != null) {
                return note(value, neighbour);
            }
            String start = value.startsWith("/") ? "/" : "";
            return note(value, start + renameQualified(value.substring(start.length()), names, true));
        }

        /** With {@code getResource("Settings.class")}, classes ask for their own file or for one in the same package. */
        private String fileOfNeighbour(String value) {
            int end = value.length() - ".class".length();
            if (end <= 0 || !value.endsWith(".class") || value.indexOf('/') >= 0 || value.indexOf('.') != end) {
                return null;
            }
            String folder = Names.packageOf(self);
            String to = names.classes().get((folder.isEmpty() ? "" : folder + "/") + value.substring(0, end));
            return to == null || !Names.packageOf(to).equals(Names.packageOf(names.mapClass(self))) ? null : Names.simple(to) + ".class";
        }
    }

    // ---- resources

    /**
     * Renames a class name written with dots or slashes, possibly followed by a member or file extension.
     *
     * @param whole only accept the class name itself, or with {@code .class} after it
     */
    private static String renameQualified(String text, Mappings names, boolean whole) {
        int end = text.length();
        while (end > 0) {
            String candidate = text.substring(0, end).replace('.', '/');
            String mapped = candidate.indexOf('/') < 0 ? null : names.classes().get(candidate);
            if (mapped != null) {
                String rest = text.substring(end);
                if (whole && !rest.isEmpty() && !rest.equals(".class")) {
                    return text;
                }
                boolean dotted = text.substring(0, end).indexOf('/') < 0;
                return (dotted ? mapped.replace('/', '.') : mapped) + rest;
            }
            end = Math.max(text.lastIndexOf('.', end - 1), text.lastIndexOf('/', end - 1));
        }
        return text;
    }

    private static String renamePath(String path, Mappings names) {
        int services = path.indexOf("META-INF/services/");
        if (services < 0) {
            return path;
        }
        String service = path.substring(services + 18);
        return path.substring(0, services + 18) + names.mapClass(service.replace('.', '/')).replace('/', '.');
    }

    /** New content, or null when nothing in the file changed. */
    private static byte[] renameText(FileEntry file, Mappings names) {
        byte[] bytes = file.bytes();
        if (bytes.length == 0 || bytes.length > LARGEST_TEXT || names.classes().isEmpty()) {
            return null;
        }
        if (file.path().equalsIgnoreCase("META-INF/MANIFEST.MF")) {
            return renameManifest(bytes, names);
        }
        String text = file.text();
        if (text == null) {
            return null;
        }
        boolean isService = file.path().contains("META-INF/services/");
        StringBuilder result = new StringBuilder(text.length());
        if (isService) {
            for (String line : text.split("(?<=\n)")) {
                String name = line.strip();
                String mapped = names.mapClass(name.replace('.', '/')).replace('/', '.');
                result.append(name.isEmpty() || name.startsWith("#") ? line : line.replace(name, mapped));
            }
        } else {
            Matcher matcher = QUALIFIED.matcher(text);
            while (matcher.find()) {
                matcher.appendReplacement(result, Matcher.quoteReplacement(renameQualified(matcher.group(), names, false)));
            }
            matcher.appendTail(result);
        }
        String renamed = result.toString();
        return renamed.equals(text) ? null : renamed.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] renameManifest(byte[] bytes, Mappings names) {
        try {
            Manifest manifest = new Manifest(new ByteArrayInputStream(bytes));
            Attributes attributes = manifest.getMainAttributes();
            boolean changed = false;
            for (String attribute : CLASS_ATTRIBUTES) {
                String value = attributes.getValue(attribute);
                if (value != null) {
                    String mapped = names.mapClass(value.strip().replace('.', '/')).replace('/', '.');
                    if (!mapped.equals(value.strip())) {
                        attributes.putValue(attribute, mapped);
                        changed = true;
                    }
                }
            }
            if (!changed) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            manifest.write(out);
            return out.toByteArray();
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }
}
