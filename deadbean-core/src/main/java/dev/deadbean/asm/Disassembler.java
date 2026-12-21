package dev.deadbean.asm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.deadbean.bytecode.MethodAnalysis;
import dev.deadbean.classfile.RawClass;
import dev.deadbean.workspace.Hierarchy;
import org.objectweb.asm.Attribute;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.ModuleExportNode;
import org.objectweb.asm.tree.ModuleNode;
import org.objectweb.asm.tree.ModuleOpenNode;
import org.objectweb.asm.tree.ModuleProvideNode;
import org.objectweb.asm.tree.ModuleRequireNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.ParameterNode;
import org.objectweb.asm.tree.RecordComponentNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;

/** Prints bytecode in DeadBean's assembly language. {@link Assembler} reads the same text back. */
public final class Disassembler {
    /**
     * @param debug  print line numbers and local variable ranges
     * @param frames add a comment with the stack contents to every instruction
     */
    public record Options(boolean debug, boolean frames) {
        public static final Options DEFAULT = new Options(true, false);
        public static final Options COMPACT = new Options(false, false);
    }

    /**
     * The printed text and where things ended up in it.
     *
     * @param lines 1-based line of each method, field and instruction node, by identity
     */
    public record Listing(String text, Map<Object, Integer> lines) {
        /** Line of a node, or 1 when it was not printed. */
        public int lineOf(Object node) {
            return lines.getOrDefault(node, 1);
        }
    }

    private final ClassNode owner;
    private final Options options;
    private final Hierarchy hierarchy;
    private final StringBuilder out = new StringBuilder(4096);
    private final Map<Object, Integer> lines = new IdentityHashMap<>();
    private int line = 1;
    private int indent;

    private Disassembler(ClassNode owner, Options options, Hierarchy hierarchy) {
        this.owner = owner;
        this.options = options;
        this.hierarchy = hierarchy;
    }

    /** @param hierarchy only needed when frames are requested; may be null otherwise */
    public static Listing disassemble(ClassNode node, Options options, Hierarchy hierarchy) {
        Disassembler printer = new Disassembler(node, options, hierarchy);
        printer.printClass();
        return new Listing(printer.out.toString(), printer.lines);
    }

    public static Listing disassemble(ClassNode owner, MethodNode method, Options options, Hierarchy hierarchy) {
        Disassembler printer = new Disassembler(owner, options, hierarchy);
        printer.printMethod(method);
        return new Listing(printer.out.toString(), printer.lines);
    }

    public static Listing disassemble(ClassNode owner, FieldNode field) {
        Disassembler printer = new Disassembler(owner, Options.DEFAULT, null);
        printer.printField(field);
        return new Listing(printer.out.toString(), printer.lines);
    }

    /** One instruction on one line, for search results and traces. */
    public static String instruction(ClassNode owner, MethodNode method, AbstractInsnNode insn) {
        Disassembler printer = new Disassembler(owner, Options.COMPACT, null);
        printer.new MethodPrinter(method).printInstruction(insn, method.instructions.indexOf(insn));
        return printer.out.toString().strip().replaceAll("\\s*\\n\\s*", " ");
    }

    private void line(String text) {
        out.append("    ".repeat(indent)).append(text).append('\n');
        line++;
    }

    private void blank() {
        out.append('\n');
        line++;
    }

    // ---- classes

    /** Flags a class keyword stands for, so they are not repeated as modifiers. */
    static int impliedAccess(String kind, boolean header) {
        int base = switch (kind) {
            case "interface" -> Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT;
            case "@interface" -> Opcodes.ACC_ANNOTATION | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT;
            case "enum" -> Opcodes.ACC_ENUM;
            case "module" -> Opcodes.ACC_MODULE;
            default -> 0;
        };
        boolean hasSuperBit = header && !kind.endsWith("interface") && !kind.equals("module");
        return hasSuperBit ? base | Opcodes.ACC_SUPER : base;
    }

    private static String kind(int access, boolean record) {
        if ((access & Opcodes.ACC_ANNOTATION) != 0) {
            return "@interface";
        }
        if ((access & Opcodes.ACC_INTERFACE) != 0) {
            return "interface";
        }
        return (access & Opcodes.ACC_ENUM) != 0 ? "enum" : record ? "record" : "class";
    }

    static String defaultSuper(String kind) {
        return kind.equals("enum") ? "java/lang/Enum" : kind.equals("record") ? "java/lang/Record" : kind.equals("module") ? null : Hierarchy.OBJECT;
    }

    private static String moduleName(String name) {
        return AsmText.className(name.replace('.', '/'));
    }

    private static String moduleFlags(int access) {
        return AsmText.MODULE_FLAGS.entrySet().stream().filter(flag -> (access & flag.getValue()) != 0).map(flag -> flag.getKey() + ' ').collect(Collectors.joining());
    }

    private void printModule(ModuleNode module) {
        if ((module.access & ~Opcodes.ACC_OPEN) != 0) {
            line(String.format(".module-access 0x%04X", module.access & 0xFFFF));
        }
        if (module.version != null) {
            line(".module-version " + AsmText.string(module.version));
        }
        if (module.mainClass != null) {
            line(".main-class " + AsmText.className(module.mainClass));
        }
        orEmpty(module.packages).forEach(name -> line(".package " + AsmText.className(name)));
        for (ModuleRequireNode require : orEmpty(module.requires)) {
            line("requires " + moduleFlags(require.access) + moduleName(require.module) + (require.version == null ? "" : ' ' + AsmText.string(require.version)));
        }
        for (ModuleExportNode export : orEmpty(module.exports)) {
            line("exports " + moduleFlags(export.access) + AsmText.className(export.packaze) + moduleTargets(export.modules));
        }
        for (ModuleOpenNode open : orEmpty(module.opens)) {
            line("opens " + moduleFlags(open.access) + AsmText.className(open.packaze) + moduleTargets(open.modules));
        }
        orEmpty(module.uses).forEach(service -> line("uses " + AsmText.className(service)));
        for (ModuleProvideNode provide : orEmpty(module.provides)) {
            line("provides " + AsmText.className(provide.service) + " with " + String.join(", ", provide.providers.stream().map(AsmText::className).toList()));
        }
    }

    private static String moduleTargets(List<String> modules) {
        return isEmpty(modules) ? "" : " to " + String.join(", ", modules.stream().map(Disassembler::moduleName).toList());
    }

    private void printClass() {
        int major = owner.version & 0xFFFF;
        int minor = owner.version >>> 16;
        line(".version " + major + (minor == 0 ? "" : "." + minor) + "    // Java " + RawClass.javaVersion(major));
        if (owner.sourceFile != null) {
            line(".source " + AsmText.string(owner.sourceFile));
        }
        if (owner.sourceDebug != null) {
            line(".debug " + AsmText.string(owner.sourceDebug));
        }
        blank();
        annotations(owner.visibleAnnotations, owner.invisibleAnnotations);

        boolean isModule = owner.module != null && owner.name.equals("module-info") && (owner.access & Opcodes.ACC_MODULE) != 0;
        String kind = isModule ? "module" : kind(owner.access, (owner.access & Opcodes.ACC_RECORD) != 0 || owner.recordComponents != null);
        int implied = impliedAccess(kind, true);
        int access = owner.access & ~Opcodes.ACC_RECORD;
        StringBuilder header = new StringBuilder(AsmText.modifiers(access & ~implied, AsmText.Target.CLASS));
        header.append(isModule && (owner.module.access & Opcodes.ACC_OPEN) != 0 ? "open " : "").append(kind).append(' ')
                .append(isModule ? moduleName(owner.module.name) : AsmText.className(owner.name));
        boolean isInterface = kind.endsWith("interface");
        String standardSuper = defaultSuper(kind);
        if (!isInterface && !isModule && owner.superName != null && !owner.superName.equals(standardSuper)) {
            header.append(" extends ").append(AsmText.className(owner.superName));
        }
        if (!owner.interfaces.isEmpty()) {
            header.append(isInterface ? " extends " : " implements ")
                    .append(String.join(", ", owner.interfaces.stream().map(AsmText::className).toList()));
        }
        line(header.append(" {").toString());
        indent++;
        int start = line;
        if ((knownFlags(access & ~implied, AsmText.Target.CLASS) | implied) != access) {
            line(String.format(".access 0x%04X", access & 0xFFFF));
        }
        if (owner.superName == null && !isModule) {
            line(".super none");
        } else if (isInterface && !owner.superName.equals(standardSuper)) {
            line(".super " + AsmText.className(owner.superName));
        }
        if (owner.signature != null) {
            line(".signature " + AsmText.string(owner.signature));
        }
        if (owner.outerClass != null) {
            line(".enclosing " + (owner.outerMethod == null ? AsmText.className(owner.outerClass)
                    : method(owner.outerClass, owner.outerMethod, owner.outerMethodDesc)));
        }
        if (owner.nestHostClass != null) {
            line(".nest-host " + AsmText.className(owner.nestHostClass));
        }
        for (String member : orEmpty(owner.nestMembers)) {
            line(".nest-member " + AsmText.className(member));
        }
        for (String subclass : orEmpty(owner.permittedSubclasses)) {
            line(".permits " + AsmText.className(subclass));
        }
        for (InnerClassNode inner : owner.innerClasses) {
            printInner(inner);
        }
        for (RecordComponentNode component : orEmpty(owner.recordComponents)) {
            printComponent(component);
        }
        printKept(owner.visibleTypeAnnotations, owner.invisibleTypeAnnotations, owner.attrs);
        if (isModule) {
            printModule(owner.module);
        } else if (owner.module != null) {
            line("// The module description of " + owner.module.name + " is kept as it is");
        }
        boolean first = line == start;
        if (!owner.fields.isEmpty()) {
            if (!first) {
                blank();
            }
            first = false;
            owner.fields.forEach(this::printField);
        }
        for (MethodNode method : owner.methods) {
            if (!first) {
                blank();
            }
            first = false;
            printMethod(method);
        }
        indent--;
        line("}");
    }

    /** The part of the flags that has a word. */
    private static int knownFlags(int access, AsmText.Target target) {
        int known = 0;
        for (AsmText.Flag flag : AsmText.flags(target)) {
            known |= access & flag.bit();
        }
        return known;
    }

    private void printInner(InnerClassNode inner) {
        String kind = kind(inner.access, false);
        int implied = impliedAccess(kind, false);
        int rest = inner.access & ~implied;
        String flags = (knownFlags(rest, AsmText.Target.CLASS) | implied) == inner.access
                ? AsmText.modifiers(rest, AsmText.Target.CLASS) + kind : String.format("0x%04X", inner.access);
        line(".inner " + flags + ' ' + AsmText.className(inner.name)
                + (inner.outerName == null ? "" : " in " + AsmText.className(inner.outerName))
                + (inner.innerName == null ? "" : " as " + AsmText.name(inner.innerName)));
    }

    private void printComponent(RecordComponentNode component) {
        String head = ".component " + AsmText.type(Type.getType(component.descriptor)) + ' ' + AsmText.name(component.name);
        boolean plain = component.signature == null && isEmpty(component.visibleAnnotations) && isEmpty(component.invisibleAnnotations)
                && isEmpty(component.visibleTypeAnnotations) && isEmpty(component.invisibleTypeAnnotations) && isEmpty(component.attrs);
        if (plain) {
            line(head);
            return;
        }
        line(head + " {");
        indent++;
        if (component.signature != null) {
            line(".signature " + AsmText.string(component.signature));
        }
        annotations(component.visibleAnnotations, component.invisibleAnnotations);
        printKept(component.visibleTypeAnnotations, component.invisibleTypeAnnotations, component.attrs);
        indent--;
        line("}");
    }

    /** Says what the text leaves out. The assembler carries these over from the original class. */
    private void printKept(List<?> visible, List<?> invisible, List<Attribute> attributes) {
        int types = orEmpty(visible).size() + orEmpty(invisible).size();
        if (types > 0) {
            line("// " + types + (types == 1 ? " type annotation is kept as it is" : " type annotations are kept as they are"));
        }
        for (Attribute attribute : orEmpty(attributes)) {
            line("// The custom attribute " + AsmText.name(attribute.type) + " is kept as it is");
        }
    }

    // ---- fields and annotations

    private void printField(FieldNode field) {
        annotations(field.visibleAnnotations, field.invisibleAnnotations);
        lines.put(field, line);
        StringBuilder text = new StringBuilder(AsmText.modifiers(field.access, AsmText.Target.FIELD));
        Type type = Type.getType(field.desc);
        text.append(AsmText.type(type)).append(' ').append(AsmText.name(field.name));
        if (field.value != null) {
            text.append(" = ").append(fieldValue(type, field.value));
        }
        List<String> extra = new ArrayList<>();
        if (knownFlags(field.access, AsmText.Target.FIELD) != field.access) {
            extra.add(String.format(".access 0x%04X", field.access & 0xFFFF));
        }
        if (field.signature != null) {
            extra.add(".signature " + AsmText.string(field.signature));
        }
        line(text.append(extra.isEmpty() ? ";" : " { " + String.join(" ", extra) + " }").toString());
        printKept(field.visibleTypeAnnotations, field.invisibleTypeAnnotations, field.attrs);
    }

    private static String fieldValue(Type type, Object value) {
        if (value instanceof Integer number) {
            if (type.getSort() == Type.BOOLEAN && (number == 0 || number == 1)) {
                return number == 1 ? "true" : "false";
            }
            if (type.getSort() == Type.CHAR && number >= 0 && number <= 0xFFFF) {
                return AsmText.character((char) number.intValue());
            }
        }
        return value instanceof String text ? AsmText.string(text) : AsmText.number(value);
    }

    private void annotations(List<AnnotationNode> visible, List<AnnotationNode> invisible) {
        for (AnnotationNode annotation : orEmpty(visible)) {
            line("@" + annotation(annotation));
        }
        for (AnnotationNode annotation : orEmpty(invisible)) {
            line("@~" + annotation(annotation));
        }
    }

    private static String annotation(AnnotationNode node) {
        StringBuilder text = new StringBuilder(AsmText.type(Type.getType(node.desc)));
        if (!isEmpty(node.values)) {
            text.append('(');
            for (int i = 0; i + 1 < node.values.size(); i += 2) {
                text.append(i == 0 ? "" : ", ").append(AsmText.name((String) node.values.get(i))).append(" = ")
                        .append(elementValue(node.values.get(i + 1)));
            }
            text.append(')');
        }
        return text.toString();
    }

    private static String elementValue(Object value) {
        return switch (value) {
            case String text -> AsmText.string(text);
            case Character c -> AsmText.character(c);
            case Byte number -> "(byte) " + number;
            case Short number -> "(short) " + number;
            case Type type -> "type " + AsmText.type(type);
            case String[] constant -> "enum " + AsmText.type(Type.getType(constant[0])) + '.' + AsmText.name(constant[1]);
            case AnnotationNode nested -> "@" + annotation(nested);
            case List<?> list -> list.isEmpty() ? "{}"
                    : "{ " + String.join(", ", list.stream().map(Disassembler::elementValue).toList()) + " }";
            default -> AsmText.number(value);
        };
    }

    // ---- methods

    private void printMethod(MethodNode method) {
        annotations(method.visibleAnnotations, method.invisibleAnnotations);
        lines.put(method, line);
        new MethodPrinter(method).print();
    }

    /** Names for a method's parameters: from debug information when it has any, otherwise {@code arg0} and so on. */
    public static List<String> parameterNames(MethodNode method) {
        Type[] arguments = Type.getArgumentTypes(method.desc);
        List<String> names = new ArrayList<>(arguments.length);
        Set<String> used = new HashSet<>();
        int slot = (method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        for (int i = 0; i < arguments.length; i++) {
            String name = null;
            for (LocalVariableNode variable : orEmpty(method.localVariables)) {
                if (variable.index == slot && isAtStart(method, variable.start)) {
                    name = variable.name;
                    break;
                }
            }
            if (name == null && method.parameters != null && i < method.parameters.size()) {
                name = method.parameters.get(i).name;
            }
            if (name == null || name.isEmpty() || !used.add(name)) {
                name = "arg" + i;
                used.add(name);
            }
            names.add(name);
            slot += arguments[i].getSize();
        }
        return names;
    }

    private static boolean isAtStart(MethodNode method, LabelNode label) {
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn == label) {
                return true;
            }
            if (insn.getOpcode() >= 0) {
                return false;
            }
        }
        return false;
    }

    private final class MethodPrinter {
        private final MethodNode method;
        private final Map<LabelNode, String> labels = new IdentityHashMap<>();
        private final LocalNames names = new LocalNames();
        private MethodAnalysis analysis;

        MethodPrinter(MethodNode method) {
            this.method = method;
            nameLabels();
            nameLocals();
        }

        private void nameLabels() {
            Set<LabelNode> used = Collections.newSetFromMap(new IdentityHashMap<>());
            for (AbstractInsnNode insn : method.instructions) {
                switch (insn) {
                    case JumpInsnNode jump -> used.add(jump.label);
                    case TableSwitchInsnNode table -> {
                        used.add(table.dflt);
                        used.addAll(table.labels);
                    }
                    case LookupSwitchInsnNode lookup -> {
                        used.add(lookup.dflt);
                        used.addAll(lookup.labels);
                    }
                    default -> {
                    }
                }
            }
            for (TryCatchBlockNode block : orEmpty(method.tryCatchBlocks)) {
                used.add(block.start);
                used.add(block.end);
                used.add(block.handler);
            }
            if (options.debug()) {
                for (LocalVariableNode variable : orEmpty(method.localVariables)) {
                    used.add(variable.start);
                    used.add(variable.end);
                }
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn instanceof LabelNode label && used.contains(label)) {
                    labels.put(label, "L" + labels.size());
                }
            }
        }

        private void nameLocals() {
            int slot = 0;
            if ((method.access & Opcodes.ACC_STATIC) == 0) {
                names.parameter("this", 0);
                slot = 1;
            }
            if (AsmText.isMethodDescriptor(method.desc)) {
                List<String> parameters = parameterNames(method);
                Type[] types = Type.getArgumentTypes(method.desc);
                for (int i = 0; i < types.length; i++) {
                    names.parameter(parameters.get(i), slot);
                    slot += types[i].getSize();
                }
            }
            if (options.debug()) {
                for (LocalVariableNode variable : orEmpty(method.localVariables)) {
                    names.variable(new LocalNames.Variable(variable.name, variable.index,
                            method.instructions.indexOf(variable.start), method.instructions.indexOf(variable.end)));
                }
            }
        }

        void print() {
            StringBuilder head = new StringBuilder(AsmText.modifiers(method.access, AsmText.Target.METHOD));
            if (AsmText.isMethodDescriptor(method.desc)) {
                head.append(AsmText.type(Type.getReturnType(method.desc))).append(' ').append(AsmText.name(method.name)).append('(');
                Type[] types = Type.getArgumentTypes(method.desc);
                List<String> parameters = parameterNames(method);
                for (int i = 0; i < types.length; i++) {
                    head.append(i == 0 ? "" : ", ");
                    parameterAnnotations(head, method.visibleParameterAnnotations, method.visibleAnnotableParameterCount, types.length, i, "@");
                    parameterAnnotations(head, method.invisibleParameterAnnotations, method.invisibleAnnotableParameterCount, types.length, i, "@~");
                    head.append(AsmText.type(types[i])).append(' ').append(AsmText.name(parameters.get(i)));
                }
                head.append(')');
            } else {
                head.append(AsmText.name(method.name)).append(method.desc);
            }
            if (!isEmpty(method.exceptions)) {
                head.append(" throws ").append(String.join(", ", method.exceptions.stream().map(AsmText::className).toList()));
            }
            if (method.annotationDefault != null) {
                head.append(" default ").append(elementValue(method.annotationDefault));
            }
            boolean hasBody = method.instructions.size() > 0;
            boolean oddAccess = knownFlags(method.access, AsmText.Target.METHOD) != method.access;
            boolean hasKept = !isEmpty(method.visibleTypeAnnotations) || !isEmpty(method.invisibleTypeAnnotations) || !isEmpty(method.attrs);
            boolean oddCount = hasBody || method.visibleAnnotableParameterCount + method.invisibleAnnotableParameterCount > 0;
            if (!hasBody && method.signature == null && isEmpty(method.parameters) && !oddAccess && !hasKept && !oddCount) {
                line(head.append(';').toString());
                return;
            }
            line(head.append(" {").toString());
            indent++;
            if (oddAccess) {
                line(String.format(".access 0x%04X", method.access & 0xFFFF));
            }
            if (method.signature != null) {
                line(".signature " + AsmText.string(method.signature));
            }
            for (ParameterNode parameter : orEmpty(method.parameters)) {
                line(".parameter " + AsmText.modifiers(parameter.access, AsmText.Target.PARAMETER)
                        + (parameter.name == null ? "_" : AsmText.name(parameter.name)));
            }
            printAnnotable("visible", method.visibleParameterAnnotations, method.visibleAnnotableParameterCount);
            printAnnotable("invisible", method.invisibleParameterAnnotations, method.invisibleAnnotableParameterCount);
            printKept(method.visibleTypeAnnotations, method.invisibleTypeAnnotations, method.attrs);
            if (hasBody) {
                printBody();
            } else {
                line(".no-code");
            }
            indent--;
            line("}");
        }

        private void printAnnotable(String kind, List<AnnotationNode>[] all, int count) {
            if (all != null && count > 0 && AsmText.isMethodDescriptor(method.desc) && count < Type.getArgumentCount(method.desc)) {
                line(".annotable " + kind + ' ' + count);
            }
        }

        /** Compilers may record annotations for fewer parameters than the descriptor has; those are the last ones. */
        private static void parameterAnnotations(StringBuilder head, List<AnnotationNode>[] all, int count, int parameters, int index, String marker) {
            if (all == null) {
                return;
            }
            int recorded = count == 0 ? all.length : count;
            int position = index - (parameters - recorded);
            if (position >= 0 && position < all.length && all[position] != null) {
                for (AnnotationNode annotation : all[position]) {
                    head.append(marker).append(annotation(annotation)).append(' ');
                }
            }
        }

        private void printBody() {
            if (options.frames() && hierarchy != null) {
                analysis = MethodAnalysis.of(owner, method, hierarchy);
            }
            for (TryCatchBlockNode block : orEmpty(method.tryCatchBlocks)) {
                line(".catch " + (block.type == null ? "any" : AsmText.className(block.type)) + ' ' + labels.get(block.start)
                        + ".." + labels.get(block.end) + " -> " + labels.get(block.handler));
            }
            int index = 0;
            for (AbstractInsnNode insn : method.instructions) {
                printInstruction(insn, index++);
            }
            if (options.debug()) {
                for (LocalVariableNode variable : orEmpty(method.localVariables)) {
                    line(".var " + AsmText.local(variable.name) + " : " + AsmText.type(Type.getType(variable.desc)) + " @" + variable.index
                            + ' ' + labels.get(variable.start) + ".." + labels.get(variable.end)
                            + (variable.signature == null ? "" : " " + AsmText.string(variable.signature)));
                }
            }
        }

        private String label(LabelNode label) {
            return labels.getOrDefault(label, "L?");
        }

        void printInstruction(AbstractInsnNode insn, int index) {
            lines.put(insn, line);
            if (insn instanceof LabelNode label) {
                if (labels.containsKey(label)) {
                    line(labels.get(label) + ":");
                }
                return;
            }
            if (insn instanceof FrameNode) {
                return;
            }
            indent++;
            if (insn instanceof LineNumberNode number) {
                if (options.debug()) {
                    line(".line " + number.line);
                }
            } else {
                String[] text = (AsmText.mnemonic(insn.getOpcode()) + operands(insn, index)).split("\n");
                line(text[0] + frameComment(insn));
                for (int i = 1; i < text.length; i++) {
                    line(text[i]);
                }
            }
            indent--;
        }

        private String frameComment(AbstractInsnNode insn) {
            if (analysis == null) {
                return "";
            }
            Frame<BasicValue> frame = analysis.before(insn);
            return frame == null ? "    // unreachable" : "    // stack: " + String.join(", ", MethodAnalysis.stack(frame));
        }

        private String operands(AbstractInsnNode insn, int index) {
            return switch (insn) {
                case VarInsnNode var -> ' ' + names.describe(var.var, index, isStore(var.getOpcode()));
                case IincInsnNode iinc -> ' ' + names.describe(iinc.var, index, false) + ' ' + iinc.incr;
                case IntInsnNode number -> ' ' + (number.getOpcode() == Opcodes.NEWARRAY ? arrayType(number.operand) : String.valueOf(number.operand));
                case TypeInsnNode type -> ' ' + AsmText.className(type.desc);
                case FieldInsnNode field -> ' ' + field(field.owner, field.name, field.desc);
                case MethodInsnNode call -> ' ' + (call.itf && call.getOpcode() != Opcodes.INVOKEINTERFACE ? "interface " : "")
                        + method(call.owner, call.name, call.desc);
                case JumpInsnNode jump -> ' ' + label(jump.label);
                case LdcInsnNode constant -> ' ' + constant(constant.cst, "");
                case MultiANewArrayInsnNode array -> ' ' + AsmText.className(array.desc) + ' ' + array.dims;
                case InvokeDynamicInsnNode dynamic -> ' ' + AsmText.name(dynamic.name) + AsmText.signature(dynamic.desc)
                        + bootstrap(dynamic.bsm, dynamic.bsmArgs, "");
                case TableSwitchInsnNode table -> {
                    StringBuilder text = new StringBuilder(" {\n");
                    for (int i = 0; i < table.labels.size(); i++) {
                        text.append("    case ").append(table.min + i).append(" -> ").append(label(table.labels.get(i))).append('\n');
                    }
                    yield text.append("    default -> ").append(label(table.dflt)).append("\n}").toString();
                }
                case LookupSwitchInsnNode lookup -> {
                    StringBuilder text = new StringBuilder(" {\n");
                    for (int i = 0; i < lookup.labels.size(); i++) {
                        text.append("    case ").append(lookup.keys.get(i)).append(" -> ").append(label(lookup.labels.get(i))).append('\n');
                    }
                    yield text.append("    default -> ").append(label(lookup.dflt)).append("\n}").toString();
                }
                default -> "";
            };
        }
    }

    static boolean isStore(int opcode) {
        return opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE;
    }

    private static String arrayType(int operand) {
        return switch (operand) {
            case Opcodes.T_BOOLEAN -> "boolean";
            case Opcodes.T_CHAR -> "char";
            case Opcodes.T_FLOAT -> "float";
            case Opcodes.T_DOUBLE -> "double";
            case Opcodes.T_BYTE -> "byte";
            case Opcodes.T_SHORT -> "short";
            case Opcodes.T_INT -> "int";
            case Opcodes.T_LONG -> "long";
            default -> String.valueOf(operand);
        };
    }

    /** {@code java.lang.System.out : java.io.PrintStream} */
    public static String field(String owner, String name, String desc) {
        return AsmText.member(owner, name) + " : " + AsmText.type(Type.getType(desc));
    }

    /** {@code java.lang.String.charAt(int) : char} */
    public static String method(String owner, String name, String desc) {
        return AsmText.member(owner, name) + (AsmText.isMethodDescriptor(desc) ? AsmText.signature(desc) : desc);
    }

    private static String handle(Handle handle) {
        boolean isField = handle.getTag() <= Opcodes.H_PUTSTATIC;
        String target = isField ? field(handle.getOwner(), handle.getName(), handle.getDesc())
                : method(handle.getOwner(), handle.getName(), handle.getDesc());
        boolean marker = handle.isInterface() && handle.getTag() != Opcodes.H_INVOKEINTERFACE;
        return AsmText.handleKind(handle.getTag()) + ' ' + (marker ? "interface " : "") + target;
    }

    private static String constant(Object value, String margin) {
        return switch (value) {
            case String text -> AsmText.string(text);
            case Type type when type.getSort() == Type.METHOD -> "methodtype " + AsmText.signature(type.getDescriptor());
            case Type type -> "type " + AsmText.type(type);
            case Handle handle -> "handle " + handle(handle);
            case ConstantDynamic dynamic -> {
                Object[] arguments = new Object[dynamic.getBootstrapMethodArgumentCount()];
                for (int i = 0; i < arguments.length; i++) {
                    arguments[i] = dynamic.getBootstrapMethodArgument(i);
                }
                yield "dynamic " + AsmText.name(dynamic.getName()) + " : " + AsmText.type(Type.getType(dynamic.getDescriptor()))
                        + bootstrap(dynamic.getBootstrapMethod(), arguments, margin);
            }
            default -> AsmText.number(value);
        };
    }

    private static String bootstrap(Handle method, Object[] arguments, String margin) {
        String name = null;
        for (Map.Entry<String, Handle> known : AsmText.BOOTSTRAPS.entrySet()) {
            if (known.getValue().equals(method)) {
                name = known.getKey();
            }
        }
        String inner = margin + "    ";
        StringBuilder text = new StringBuilder(" {\n").append(inner).append("bootstrap ").append(name != null ? name : handle(method)).append('\n');
        for (Object argument : arguments) {
            text.append(inner).append(constant(argument, inner)).append('\n');
        }
        return text.append(margin).append('}').toString();
    }

    static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }

    static boolean isEmpty(List<?> list) {
        return list == null || list.isEmpty();
    }
}
