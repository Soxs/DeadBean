package dev.deadbean.asm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import dev.deadbean.asm.Lexer.Kind;
import dev.deadbean.asm.Lexer.Token;
import dev.deadbean.util.Names;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.InsnNode;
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

/**
 * Reads assembly text into class file trees. After a mistake it skips to the next line or member, so one run
 * reports as many independent problems as possible.
 */
final class Parser {
    private static final List<String> CLASS_DIRECTIVES = List.of(".access", ".super", ".signature", ".enclosing", ".nest-host",
            ".nest-member", ".permits", ".inner", ".component", ".version", ".source", ".debug", ".module-access", ".module-version", ".main-class", ".package");
    private static final List<String> METHOD_DIRECTIVES = List.of(".access", ".signature", ".parameter", ".annotable", ".catch", ".line", ".var", ".no-code");
    private static final Set<String> MODULE_STATEMENTS = Set.of("requires", "exports", "opens", "uses", "provides");

    private static final class SyntaxException extends RuntimeException {
        final transient Diagnostic diagnostic;

        SyntaxException(Diagnostic diagnostic) {
            super(diagnostic.toString(), null, false, false);
            this.diagnostic = diagnostic;
        }
    }

    private record Annotations(List<AnnotationNode> visible, List<AnnotationNode> invisible) {
        List<AnnotationNode> visibleOrNull() {
            return visible.isEmpty() ? null : visible;
        }

        List<AnnotationNode> invisibleOrNull() {
            return invisible.isEmpty() ? null : invisible;
        }
    }

    private record Member(String owner, String name) {
    }

    private final String source;
    private final List<Token> tokens;
    private final int defaultVersion;
    private int pos;

    final List<Diagnostic> diagnostics = new ArrayList<>();
    /** Where each method, field and instruction was written. */
    final Map<Object, Token> positions = new IdentityHashMap<>();
    /** The class, when the text declares one. */
    ClassNode type;
    /** Members written outside a class declaration. */
    final List<FieldNode> fields = new ArrayList<>();
    final List<MethodNode> methods = new ArrayList<>();

    Parser(String source, int defaultVersion) {
        this.source = source;
        this.tokens = Lexer.tokenize(source);
        this.defaultVersion = defaultVersion;
    }

    // ---- token helpers

    private Token peek() {
        return tokens.get(pos);
    }

    private Token peek(int ahead) {
        return tokens.get(Math.min(pos + ahead, tokens.size() - 1));
    }

    private Token next() {
        Token token = tokens.get(pos);
        if (token.kind() != Kind.END) {
            pos++;
        }
        return token;
    }

    private boolean accept(String symbol) {
        if (peek().is(symbol)) {
            pos++;
            return true;
        }
        return false;
    }

    private boolean acceptWord(String word) {
        if (peek().word(word)) {
            pos++;
            return true;
        }
        return false;
    }

    private Token expect(String symbol, String hint) {
        if (!peek().is(symbol)) {
            throw error(peek(), "Expected '" + symbol + "' but found " + peek().describe(), hint);
        }
        return next();
    }

    private void skipNewlines() {
        while (peek().kind() == Kind.NEWLINE) {
            pos++;
        }
    }

    private static Diagnostic diagnostic(Diagnostic.Severity severity, Token token, String message, String hint) {
        return new Diagnostic(severity, token.line(), token.column(), Math.max(1, token.end() - token.start()), message, hint);
    }

    private static SyntaxException error(Token token, String message, String hint) {
        return new SyntaxException(diagnostic(Diagnostic.Severity.ERROR, token, message, hint));
    }

    private void report(Token token, String message, String hint) {
        diagnostics.add(diagnostic(Diagnostic.Severity.ERROR, token, message, hint));
    }

    private void warn(Token token, String message, String hint) {
        diagnostics.add(diagnostic(Diagnostic.Severity.WARNING, token, message, hint));
    }

    private static String suggest(String word, java.util.Collection<String> options) {
        String closest = Names.closest(word, options);
        return closest == null ? null : "did you mean " + closest + "?";
    }

    private void expectLineEnd() {
        Token token = peek();
        if (token.kind() == Kind.NEWLINE || token.is(";")) {
            pos++;
        } else if (!token.is("}") && token.kind() != Kind.END) {
            throw error(token, "Unexpected " + token.describe() + " at the end of this line", null);
        }
    }

    /** Skips the rest of a broken line, including a block it opened. */
    private void skipLine() {
        int depth = 0;
        while (peek().kind() != Kind.END) {
            Token token = peek();
            if (token.is("{")) {
                depth++;
            } else if (token.is("}")) {
                if (depth == 0) {
                    return;
                }
                depth--;
            } else if (token.kind() == Kind.NEWLINE && depth == 0) {
                pos++;
                return;
            }
            pos++;
        }
    }

    // ---- structure

    void parse() {
        try {
            parseUnit();
        } catch (SyntaxException e) {
            diagnostics.add(e.diagnostic);
        }
    }

    private void parseUnit() {
        int version = defaultVersion;
        String sourceFile = null;
        String sourceDebug = null;
        skipNewlines();
        while (peek().kind() == Kind.DIRECTIVE) {
            Token directive = next();
            switch (directive.text()) {
                case ".version" -> version = parseVersion();
                case ".source" -> sourceFile = expectString("the source file name");
                case ".debug" -> sourceDebug = expectString("debug information");
                default -> throw error(directive, "Unknown directive " + directive.text() + " before the class",
                        suggest(directive.text(), List.of(".version", ".source", ".debug")));
            }
            expectLineEnd();
            skipNewlines();
        }
        while (peek().kind() != Kind.END) {
            Annotations annotations = parseAnnotations();
            List<Token> modifiers = parseModifiers();
            boolean open = peek().word("open") && peek(1).word("module");
            if (open) {
                pos++;
            }
            String kind = classKind();
            if (kind != null) {
                if (type != null) {
                    throw error(peek(), "Only one class fits in one assembly text", null);
                }
                type = new ClassNode(Opcodes.ASM9);
                type.version = version;
                type.sourceFile = sourceFile;
                type.sourceDebug = sourceDebug;
                parseClass(annotations, modifiers, kind, open);
            } else {
                parseMemberSafely(annotations, modifiers, fields, methods);
            }
            skipNewlines();
        }
        if (type != null && !(fields.isEmpty() && methods.isEmpty())) {
            throw error(peek(), "Fields and methods belong inside the class braces", null);
        }
    }

    private int parseVersion() {
        Token token = next();
        if (token.kind() != Kind.NUMBER) {
            throw error(token, "Expected a class file version", "Java 8 is 52, Java 17 is 61, Java 21 is 65");
        }
        String[] parts = token.text().split("\\.");
        int major = Integer.parseInt(parts[0]);
        // The lexer reads 65.65535 as a decimal number, so use the text to get both halves back.
        int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
        if (major < 45 || major > 255) {
            throw error(token, "Class file versions start at 45", "Java 8 is 52, Java 17 is 61, Java 21 is 65");
        }
        return minor << 16 | major;
    }

    /** Consumes a class keyword, if this is one and not the start of a field or method. */
    private String classKind() {
        Token token = peek();
        if (token.word("class") || token.word("interface") || token.word("module")) {
            pos++;
            return token.text();
        }
        if (token.is("@") && peek(1).word("interface")) {
            pos += 2;
            return "@interface";
        }
        if (token.word("enum") || token.word("record")) {
            // "enum a.B {" declares a class, "enum a.B C;" an enum constant.
            int ahead = 1;
            while (peek(ahead).isName() && (peek(ahead + 1).is(".") || peek(ahead + 1).is("/"))) {
                ahead += 2;
            }
            Token after = peek(ahead + 1);
            if (peek(ahead).isName() && (after.is("{") || after.word("extends") || after.word("implements"))) {
                pos++;
                return token.text();
            }
        }
        return null;
    }

    private void parseClass(Annotations annotations, List<Token> modifiers, String kind, boolean open) {
        type.access = access(modifiers, AsmText.Target.CLASS) | Disassembler.impliedAccess(kind, true);
        type.visibleAnnotations = annotations.visibleOrNull();
        type.invisibleAnnotations = annotations.invisibleOrNull();
        type.name = parseClassName();
        type.superName = Disassembler.defaultSuper(kind);
        if (kind.equals("module")) {
            type.module = new ModuleNode(type.name.replace('/', '.'), open ? Opcodes.ACC_OPEN : 0, null);
            type.module.requires = new ArrayList<>();
            type.module.exports = new ArrayList<>();
            type.module.opens = new ArrayList<>();
            type.module.uses = new ArrayList<>();
            type.module.provides = new ArrayList<>();
            type.name = "module-info";
        }
        if (kind.equals("record")) {
            type.access |= Opcodes.ACC_RECORD;
            type.recordComponents = new ArrayList<>();
        }
        boolean isInterface = kind.endsWith("interface");
        while (true) {
            if (acceptWord("extends")) {
                if (isInterface) {
                    type.interfaces.addAll(parseClassNames());
                } else {
                    type.superName = parseClassName();
                }
            } else if (acceptWord("implements")) {
                type.interfaces.addAll(parseClassNames());
            } else if (acceptWord("permits")) {
                type.permittedSubclasses = append(type.permittedSubclasses, parseClassNames());
            } else {
                break;
            }
        }
        skipNewlines();
        expect("{", "a class body goes in braces");
        skipNewlines();
        while (!peek().is("}")) {
            if (peek().kind() == Kind.END) {
                throw error(peek(), "The class is never closed", "add }");
            }
            if (peek().kind() == Kind.DIRECTIVE) {
                try {
                    parseClassDirective();
                    expectLineEnd();
                } catch (SyntaxException e) {
                    diagnostics.add(e.diagnostic);
                    skipLine();
                }
            } else if (type.module != null && peek().kind() == Kind.WORD && MODULE_STATEMENTS.contains(peek().text())) {
                try {
                    parseModuleStatement(type.module);
                    expectLineEnd();
                } catch (SyntaxException e) {
                    diagnostics.add(e.diagnostic);
                    skipLine();
                }
            } else {
                Annotations memberAnnotations = parseAnnotations();
                parseMemberSafely(memberAnnotations, parseModifiers(), type.fields, type.methods);
            }
            skipNewlines();
        }
        next();
    }

    private void parseClassDirective() {
        Token directive = next();
        switch (directive.text()) {
            case ".access" -> type.access = expectInt("the access flags") | type.access & (Opcodes.ACC_RECORD | Opcodes.ACC_DEPRECATED);
            case ".super" -> type.superName = acceptWord("none") ? null : parseClassName();
            case ".signature" -> type.signature = expectString("the generic signature");
            case ".source" -> type.sourceFile = expectString("the source file name");
            case ".debug" -> type.sourceDebug = expectString("debug information");
            case ".version" -> type.version = parseVersion();
            case ".enclosing" -> parseEnclosing();
            case ".nest-host" -> type.nestHostClass = parseClassName();
            case ".nest-member" -> type.nestMembers = append(type.nestMembers, parseClassNames());
            case ".permits" -> type.permittedSubclasses = append(type.permittedSubclasses, parseClassNames());
            case ".inner" -> parseInner();
            case ".component" -> parseComponent();
            case ".module-access", ".module-version", ".main-class", ".package" -> {
                if (type.module == null) {
                    throw error(directive, directive.text() + " belongs into a module", null);
                }
                switch (directive.text()) {
                    case ".module-access" -> type.module.access = expectInt("the access flags");
                    case ".module-version" -> type.module.version = expectString("the version of the module");
                    case ".main-class" -> type.module.mainClass = parseClassName();
                    default -> type.module.packages = append(type.module.packages, parseClassNames());
                }
            }
            default -> throw error(directive, "Unknown class directive " + directive.text(), suggest(directive.text(), CLASS_DIRECTIVES));
        }
    }

    private void parseModuleStatement(ModuleNode module) {
        String statement = next().text();
        int access = 0;
        // "requires transitive;" names a module called transitive.
        while (peek().kind() == Kind.WORD && AsmText.MODULE_FLAGS.containsKey(peek().text()) && peek(1).isName()) {
            access |= AsmText.MODULE_FLAGS.get(next().text());
        }
        String name = parseClassName();
        switch (statement) {
            case "requires" -> module.requires.add(new ModuleRequireNode(name.replace('/', '.'), access, peek().kind() == Kind.STRING ? expectString("a version") : null));
            case "exports" -> module.exports.add(new ModuleExportNode(name, access, parseModuleTargets()));
            case "opens" -> module.opens.add(new ModuleOpenNode(name, access, parseModuleTargets()));
            case "uses" -> module.uses.add(name);
            default -> {
                if (!acceptWord("with")) {
                    throw error(peek(), "Expected 'with' but found " + peek().describe(), "write provides Service with Implementation");
                }
                module.provides.add(new ModuleProvideNode(name, parseClassNames()));
            }
        }
    }

    private List<String> parseModuleTargets() {
        return acceptWord("to") ? parseClassNames().stream().map(name -> name.replace('/', '.')).toList() : null;
    }

    private void parseEnclosing() {
        int start = pos;
        String name = parseClassName();
        if (peek().is("(")) {
            pos = start;
            Member member = parseMemberName();
            type.outerClass = member.owner();
            type.outerMethod = member.name();
            type.outerMethodDesc = parseMethodDescriptor();
        } else {
            type.outerClass = name;
        }
    }

    private void parseInner() {
        int access;
        if (peek().kind() == Kind.NUMBER) {
            access = (Integer) next().value();
        } else {
            access = access(parseModifiers(true), AsmText.Target.CLASS);
            Token kind = peek();
            if (kind.is("@") && peek(1).word("interface")) {
                pos += 2;
                access |= Disassembler.impliedAccess("@interface", false);
            } else if (kind.word("class") || kind.word("interface") || kind.word("enum") || kind.word("record")) {
                pos++;
                access |= Disassembler.impliedAccess(kind.text(), false);
            } else {
                throw error(kind, "Expected class, interface or enum but found " + kind.describe(), null);
            }
        }
        String name = parseClassName();
        String outer = acceptWord("in") ? parseClassName() : null;
        String simple = acceptWord("as") ? expectName("the simple name").text() : null;
        type.innerClasses.add(new InnerClassNode(name, outer, simple, access));
    }

    private void parseComponent() {
        String desc = parseType().getDescriptor();
        RecordComponentNode component = new RecordComponentNode(expectName("the component name").text(), desc, null);
        if (accept("{")) {
            skipNewlines();
            while (!accept("}")) {
                if (peek().kind() == Kind.DIRECTIVE && peek().text().equals(".signature")) {
                    next();
                    component.signature = expectString("the generic signature");
                } else {
                    Annotations annotations = parseAnnotations();
                    if (annotations.visible().isEmpty() && annotations.invisible().isEmpty()) {
                        throw error(peek(), "Expected .signature, an annotation or } but found " + peek().describe(), null);
                    }
                    component.visibleAnnotations = append(component.visibleAnnotations, annotations.visible());
                    component.invisibleAnnotations = append(component.invisibleAnnotations, annotations.invisible());
                }
                skipNewlines();
            }
        }
        if (type.recordComponents == null) {
            type.recordComponents = new ArrayList<>();
        }
        type.recordComponents.add(component);
    }

    private static <T> List<T> append(List<T> list, List<T> more) {
        if (more.isEmpty()) {
            return list;
        }
        List<T> all = list == null ? new ArrayList<>() : list;
        all.addAll(more);
        return all;
    }

    // ---- names, types and modifiers

    private List<Token> parseModifiers() {
        return parseModifiers(false);
    }

    /** @param beforeKind a class keyword must follow, so {@code enum} is that keyword and not a field modifier */
    private List<Token> parseModifiers(boolean beforeKind) {
        List<Token> modifiers = new ArrayList<>();
        while (peek().kind() == Kind.WORD && isModifier(peek().text())) {
            if (peek().text().equals("enum") && (beforeKind || classKindFollows())) {
                break;
            }
            modifiers.add(next());
        }
        return modifiers;
    }

    private boolean classKindFollows() {
        int saved = pos;
        String kind = classKind();
        pos = saved;
        return kind != null;
    }

    private static boolean isModifier(String word) {
        for (AsmText.Target target : AsmText.Target.values()) {
            for (AsmText.Flag flag : AsmText.flags(target)) {
                if (flag.word().equals(word)) {
                    return true;
                }
            }
        }
        return word.equals("default");
    }

    private static int access(List<Token> modifiers, AsmText.Target target) {
        int access = 0;
        next:
        for (Token modifier : modifiers) {
            for (AsmText.Flag flag : AsmText.flags(target)) {
                if (flag.word().equals(modifier.text())) {
                    access |= flag.bit();
                    continue next;
                }
            }
            if (!modifier.text().equals("default")) {
                throw error(modifier, "'" + modifier.text() + "' does not apply to a " + target.name().toLowerCase(), null);
            }
        }
        return access;
    }

    private Token expectName(String what) {
        Token token = peek();
        if (!token.isName()) {
            throw error(token, "Expected " + what + " but found " + token.describe(),
                    token.kind() == Kind.NUMBER ? "names that start with a digit go in `backticks`" : null);
        }
        return next();
    }

    private String expectString(String what) {
        Token token = next();
        if (token.kind() != Kind.STRING) {
            throw error(token, "Expected " + what + " in double quotes but found " + token.describe(), null);
        }
        return token.text();
    }

    private int expectInt(String what) {
        boolean plus = accept("+");
        Token token = next();
        if (token.kind() == Kind.CHAR && !plus) {
            return token.text().charAt(0);
        }
        if (token.kind() != Kind.NUMBER || !(token.value() instanceof Integer value)) {
            throw error(token, "Expected " + what + " but found " + token.describe(), null);
        }
        return value;
    }

    private List<String> parseClassNames() {
        List<String> names = new ArrayList<>();
        do {
            names.add(parseClassName());
        } while (accept(","));
        return names;
    }

    /** A class name with dots or slashes. */
    private String parseClassName() {
        Token first = expectName("a class name");
        if (first.kind() == Kind.WORD && AsmText.PRIMITIVES.containsKey(first.text()) && !peek().is(".") && !peek().is("/")) {
            throw error(first, "'" + first.text() + "' is a primitive type, not a class", null);
        }
        StringBuilder name = new StringBuilder(first.text());
        while ((peek().is(".") || peek().is("/")) && peek(1).isName()) {
            next();
            name.append('/').append(next().text());
        }
        return stripDescriptor(name.toString());
    }

    /** People also write {@code Ljava/lang/String;}. */
    private String stripDescriptor(String name) {
        if (name.length() > 1 && name.charAt(0) == 'L' && peek().is(";") && name.indexOf('/') > 0) {
            next();
            return name.substring(1);
        }
        return name;
    }

    private Type parseType() {
        Token first = peek();
        if (first.is("[")) {
            return rawDescriptor("a type");
        }
        Type base;
        if (first.kind() == Kind.WORD && AsmText.PRIMITIVES.containsKey(first.text()) && !peek(1).is(".") && !peek(1).is("/")) {
            next();
            base = AsmText.PRIMITIVES.get(first.text());
        } else {
            base = Type.getObjectType(parseClassName());
        }
        if (peek().is("<")) {
            throw error(peek(), "Bytecode types have no generics", "drop the <...> here and put it in .signature");
        }
        int dimensions = 0;
        while (peek().is("[") && peek(1).is("]")) {
            pos += 2;
            dimensions++;
        }
        if (accept("...")) {
            dimensions++;
        }
        if (dimensions > 0 && base == Type.VOID_TYPE) {
            throw error(first, "There are no arrays of void", null);
        }
        return dimensions == 0 ? base : Type.getType("[".repeat(dimensions) + base.getDescriptor());
    }

    /** Reads a JVM descriptor straight from the source, up to the next space. */
    private Type rawDescriptor(String what) {
        Token start = peek();
        int end = start.start();
        while (end < source.length() && !Character.isWhitespace(source.charAt(end))) {
            end++;
        }
        String raw = source.substring(start.start(), end);
        while (raw.endsWith(",") || raw.endsWith("{") || raw.endsWith(")")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        try {
            Type parsed = Type.getType(raw);
            if (!parsed.getDescriptor().equals(raw)) {
                throw new IllegalArgumentException();
            }
            skipTo(start.start() + raw.length());
            return parsed;
        } catch (RuntimeException e) {
            throw error(start, "'" + raw + "' is not " + what, "write types as in Java, such as java.lang.String[]");
        }
    }

    private void skipTo(int offset) {
        while (peek().kind() != Kind.END && peek().start() < offset) {
            pos++;
        }
    }

    /** {@code owner.name}, where the owner may be an array type. */
    private Member parseMemberName() {
        Token first = peek();
        if (first.is("[")) {
            // [Ljava/lang/String;.clone
            int dot = source.indexOf('.', first.start());
            int space = first.start();
            while (space < source.length() && !Character.isWhitespace(source.charAt(space))) {
                space++;
            }
            if (dot < 0 || dot > space) {
                throw error(first, "Expected owner.name", "for example int[].clone");
            }
            String owner = source.substring(first.start(), dot);
            skipTo(dot + 1);
            return new Member(owner, expectName("a member name").text());
        }
        List<Token> parts = new ArrayList<>();
        parts.add(expectName("owner.name"));
        String lastSeparator = null;
        while (true) {
            if (peek().is("[") && peek(1).is("]")) {
                int dimensions = 0;
                while (accept("[")) {
                    expect("]", null);
                    dimensions++;
                }
                String element = joinNames(parts, parts.size());
                Type base = parts.size() == 1 && parts.get(0).kind() == Kind.WORD && AsmText.PRIMITIVES.containsKey(element)
                        ? AsmText.PRIMITIVES.get(element) : Type.getObjectType(element);
                expect(".", "a member of an array looks like int[].clone");
                return new Member("[".repeat(dimensions) + base.getDescriptor(), expectName("a member name").text());
            }
            if ((peek().is(".") || peek().is("/")) && peek(1).isName()) {
                lastSeparator = next().text();
                parts.add(next());
            } else {
                break;
            }
        }
        if (!".".equals(lastSeparator)) {
            throw error(first, "Expected owner.name but found only a " + (parts.size() > 1 ? "class" : "name"),
                    "separate the member with a dot, for example java.lang.System.out");
        }
        return new Member(joinNames(parts, parts.size() - 1), parts.get(parts.size() - 1).text());
    }

    private static String joinNames(List<Token> parts, int count) {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < count; i++) {
            name.append(i == 0 ? "" : "/").append(parts.get(i).text());
        }
        return name.toString();
    }

    /** Type of a field reference: {@code : int}, or a descriptor. */
    private String parseFieldDescriptor() {
        if (accept(":")) {
            return parseType().getDescriptor();
        }
        if (peek().kind() == Kind.NEWLINE || peek().kind() == Kind.END) {
            throw error(peek(), "The field's type is missing", "add it after a colon, for example : int");
        }
        return rawDescriptor("a field type").getDescriptor();
    }

    /** Whether the parentheses at the current position hold a JVM descriptor instead of Java types. */
    private boolean isRawMethodDescriptor() {
        int ahead = 0;
        while (!peek(ahead).is(")")) {
            if (peek(ahead).kind() == Kind.NEWLINE && ahead > 0 || peek(ahead).kind() == Kind.END) {
                return false;
            }
            ahead++;
        }
        Token close = peek(ahead);
        Token after = peek(ahead + 1);
        // A return type glued to the parenthesis only exists in descriptors.
        return after.start() == close.end() && (after.isName() || after.is("["));
    }

    private String rawMethodDescriptor() {
        Token open = peek();
        int close = source.indexOf(')', open.start());
        int end = close + 1;
        while (end < source.length() && source.charAt(end) == '[') {
            end++;
        }
        if (end < source.length() && source.charAt(end) == 'L') {
            int semicolon = source.indexOf(';', end);
            end = semicolon < 0 ? source.length() : semicolon + 1;
        } else {
            end = Math.min(source.length(), end + 1);
        }
        String raw = source.substring(open.start(), end);
        if (!AsmText.isMethodDescriptor(raw)) {
            throw error(open, "'" + raw + "' is not a method descriptor", "write (int, java.lang.String) : void, or (ILjava/lang/String;)V");
        }
        skipTo(end);
        return raw;
    }

    /** Parameters and return type of a method reference, in Java notation or as a descriptor. */
    private String parseMethodDescriptor() {
        if (!peek().is("(")) {
            throw error(peek(), "The method's parameters are missing", "for example (int) : void");
        }
        if (isRawMethodDescriptor()) {
            return rawMethodDescriptor();
        }
        next();
        StringBuilder desc = new StringBuilder("(");
        if (!accept(")")) {
            do {
                skipNewlines();
                desc.append(parseParameterType().getDescriptor());
            } while (accept(","));
            skipNewlines();
            expect(")", "separate parameter types with commas");
        }
        if (!accept(":")) {
            throw error(peek(), "The return type is missing", "add it after a colon, for example : void");
        }
        return desc.append(')').append(parseType().getDescriptor()).toString();
    }

    private Type parseParameterType() {
        Token token = peek();
        Type parameter = parseType();
        if (parameter == Type.VOID_TYPE) {
            throw error(token, "A parameter cannot be void", null);
        }
        return parameter;
    }

    // ---- annotations

    private Annotations parseAnnotations() {
        Annotations annotations = new Annotations(new ArrayList<>(), new ArrayList<>());
        while (peek().is("@") && !peek(1).word("interface") || peek().is("@~")) {
            boolean visible = next().is("@");
            (visible ? annotations.visible() : annotations.invisible()).add(parseAnnotation());
            skipNewlines();
        }
        return annotations;
    }

    private AnnotationNode parseAnnotation() {
        AnnotationNode node = new AnnotationNode(parseType().getDescriptor());
        if (accept("(")) {
            skipNewlines();
            node.values = new ArrayList<>();
            while (!accept(")")) {
                String name = "value";
                if (peek().isName() && peek(1).is("=")) {
                    name = next().text();
                    next();
                }
                node.values.add(name);
                node.values.add(parseElementValue());
                skipNewlines();
                if (!accept(",") && !peek().is(")")) {
                    throw error(peek(), "Expected ',' or ')' but found " + peek().describe(), null);
                }
                skipNewlines();
            }
        }
        return node;
    }

    private Object parseElementValue() {
        skipNewlines();
        Token token = peek();
        if (accept("{")) {
            List<Object> values = new ArrayList<>();
            skipNewlines();
            while (!accept("}")) {
                values.add(parseElementValue());
                skipNewlines();
                if (!accept(",") && !peek().is("}")) {
                    throw error(peek(), "Expected ',' or '}' but found " + peek().describe(), null);
                }
                skipNewlines();
            }
            return values;
        }
        if (accept("@")) {
            return parseAnnotation();
        }
        if (accept("(")) {
            Token cast = next();
            expect(")", null);
            int value = expectInt("a number");
            return switch (cast.text()) {
                case "byte" -> (byte) value;
                case "short" -> (short) value;
                case "char" -> (char) value;
                default -> throw error(cast, "Only byte, short and char need a cast here", null);
            };
        }
        if (token.kind() == Kind.CHAR) {
            next();
            return token.text().charAt(0);
        }
        if (token.word("true") || token.word("false")) {
            next();
            return token.text().equals("true");
        }
        if (acceptWord("enum")) {
            Member constant = parseMemberName();
            return new String[] {Type.getObjectType(constant.owner()).getDescriptor(), constant.name()};
        }
        if (acceptWord("type")) {
            return parseType();
        }
        if (token.isName() && (peek(1).is(".") || peek(1).is("/"))) {
            Member constant = parseMemberName();
            Type owner = Type.getObjectType(constant.owner());
            return constant.name().equals("class") ? owner : new String[] {owner.getDescriptor(), constant.name()};
        }
        return parseConstant();
    }

    // ---- constants

    private Object parseConstant() {
        Token token = next();
        switch (token.kind()) {
            case NUMBER -> {
                return token.value();
            }
            case STRING -> {
                return token.text();
            }
            case CHAR -> {
                return (int) token.text().charAt(0);
            }
            case SYMBOL -> {
                if (token.is("-") && peek().word("Infinity")) {
                    next();
                    return Double.NEGATIVE_INFINITY;
                }
                if (token.is("-") && peek().word("Infinityf")) {
                    next();
                    return Float.NEGATIVE_INFINITY;
                }
            }
            case WORD, QUOTED -> {
                Object value = token.kind() == Kind.WORD ? wordConstant(token) : null;
                if (value != null) {
                    return value;
                }
                if (peek().is(".") || peek().is("/")) {
                    pos--;
                    Member member = parseMemberName();
                    if (member.name().equals("class")) {
                        return Type.getObjectType(member.owner());
                    }
                }
            }
            default -> {
            }
        }
        throw error(token, "Expected a constant but found " + token.describe(),
                "constants are numbers, \"text\", type a.B, methodtype (..) : t, handle .. or dynamic ..");
    }

    private Object wordConstant(Token token) {
        return switch (token.text()) {
            case "true" -> 1;
            case "false" -> 0;
            case "NaN" -> Double.NaN;
            case "NaNf" -> Float.NaN;
            case "Infinity" -> Double.POSITIVE_INFINITY;
            case "Infinityf" -> Float.POSITIVE_INFINITY;
            case "type", "class" -> parseType();
            case "methodtype" -> Type.getMethodType(parseMethodDescriptor());
            case "handle" -> parseHandle();
            case "dynamic" -> {
                String name = expectName("the constant's name").text();
                expect(":", "for example dynamic x : java.lang.Object");
                String desc = parseType().getDescriptor();
                List<Object> block = parseBootstrap();
                yield new ConstantDynamic(name, desc, (Handle) block.get(0), block.subList(1, block.size()).toArray());
            }
            default -> null;
        };
    }

    private Handle parseHandle() {
        Token kind = next();
        int tag = kind.kind() == Kind.WORD ? AsmText.handleTag(kind.text()) : -1;
        if (tag < 0) {
            throw error(kind, "Expected a method handle kind but found " + kind.describe(), "for example handle invokestatic a.B.c() : void");
        }
        boolean isInterface = acceptWord("interface") || tag == Opcodes.H_INVOKEINTERFACE;
        Member member = parseMemberName();
        String desc = tag <= Opcodes.H_PUTSTATIC ? parseFieldDescriptor() : parseMethodDescriptor();
        return new Handle(tag, member.owner(), member.name(), desc, isInterface);
    }

    /** The bootstrap method first, then its static arguments. */
    private List<Object> parseBootstrap() {
        expect("{", "list the bootstrap method and its arguments in braces");
        skipNewlines();
        List<Object> block = new ArrayList<>();
        Token keyword = next();
        if (!keyword.word("bootstrap")) {
            throw error(keyword, "Expected 'bootstrap' first but found " + keyword.describe(), null);
        }
        if (peek().kind() == Kind.WORD && AsmText.handleTag(peek().text()) < 0) {
            Token alias = peek();
            Member member = parseMemberName();
            String name = Names.simple(member.owner()) + '.' + member.name();
            Handle known = AsmText.BOOTSTRAPS.get(name);
            if (known == null) {
                throw error(alias, "Unknown bootstrap method " + name, "write it in full, for example bootstrap invokestatic a.B.link(..) : ..");
            }
            block.add(known);
        } else {
            block.add(parseHandle());
        }
        endOfItem();
        while (!accept("}")) {
            block.add(parseConstant());
            endOfItem();
        }
        return block;
    }

    private void endOfItem() {
        if (!accept(",") && !accept(";") && peek().kind() != Kind.NEWLINE && !peek().is("}")) {
            throw error(peek(), "Unexpected " + peek().describe(), "put each item on its own line");
        }
        skipNewlines();
    }

    // ---- members

    private void parseMemberSafely(Annotations annotations, List<Token> modifiers, List<FieldNode> toFields, List<MethodNode> toMethods) {
        try {
            parseMember(annotations, modifiers, toFields, toMethods);
        } catch (SyntaxException e) {
            diagnostics.add(e.diagnostic);
            skipLine();
        }
    }

    private void parseMember(Annotations annotations, List<Token> modifiers, List<FieldNode> toFields, List<MethodNode> toMethods) {
        Token start = peek();
        if (start.is("{") && modifiers.size() == 1 && modifiers.get(0).text().equals("static")) {
            parseMethod(annotations, modifiers, start, "<clinit>", "()V", List.of(), toMethods);
            return;
        }
        if (start.isName() && peek(1).is("(")) {
            Token name = next();
            boolean special = name.text().equals("<init>") || name.text().equals("<clinit>");
            if (isRawMethodDescriptor()) {
                parseMethod(annotations, modifiers, name, name.text(), rawMethodDescriptor(), null, toMethods);
                return;
            }
            if (!special) {
                throw error(name, "The return type of " + name.text() + " is missing", "for example void " + name.text() + "()");
            }
            parseMethodWithParameters(annotations, modifiers, Type.VOID_TYPE, name, toMethods);
            return;
        }
        if (!start.isName() && !start.is("[")) {
            throw error(start, "Expected a field or method but found " + start.describe(), null);
        }
        Type memberType = parseType();
        Token name = expectName("a name");
        if (peek().is("(")) {
            parseMethodWithParameters(annotations, modifiers, memberType, name, toMethods);
        } else {
            parseField(annotations, modifiers, memberType, name, toFields);
        }
    }

    private void parseField(Annotations annotations, List<Token> modifiers, Type fieldType, Token name, List<FieldNode> toFields) {
        if (fieldType == Type.VOID_TYPE) {
            throw error(name, "A field cannot be void", null);
        }
        FieldNode field = new FieldNode(access(modifiers, AsmText.Target.FIELD), name.text(), fieldType.getDescriptor(), null, null);
        field.visibleAnnotations = annotations.visibleOrNull();
        field.invisibleAnnotations = annotations.invisibleOrNull();
        if (accept("=")) {
            Token at = peek();
            field.value = convert(parseConstant(), fieldType, at);
        }
        if (accept("{")) {
            skipNewlines();
            while (!accept("}")) {
                Token directive = next();
                switch (directive.text()) {
                    case ".signature" -> field.signature = expectString("the generic signature");
                    case ".access" -> field.access = expectInt("the access flags") | field.access & Opcodes.ACC_DEPRECATED;
                    default -> throw error(directive, "Unknown field directive " + directive.text(), "fields accept .signature and .access");
                }
                skipNewlines();
            }
        } else {
            expectLineEnd();
        }
        positions.put(field, name);
        toFields.add(field);
    }

    private static Object convert(Object value, Type type, Token at) {
        if (value instanceof Number number) {
            switch (type.getSort()) {
                case Type.LONG:
                    if (value instanceof Integer || value instanceof Long) {
                        return number.longValue();
                    }
                    break;
                case Type.FLOAT:
                    if (!(value instanceof Double)) {
                        return number.floatValue();
                    }
                    break;
                case Type.DOUBLE:
                    return number.doubleValue();
                case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT:
                    if (value instanceof Integer) {
                        return value;
                    }
                    break;
                default:
                    break;
            }
        } else if (value instanceof String && type.getDescriptor().equals("Ljava/lang/String;")) {
            return value;
        }
        throw error(at, "This constant does not fit a field of type " + AsmText.type(type), null);
    }

    private void parseMethodWithParameters(Annotations annotations, List<Token> modifiers, Type returnType, Token name, List<MethodNode> toMethods) {
        expect("(", null);
        skipNewlines();
        StringBuilder desc = new StringBuilder("(");
        List<String> names = new ArrayList<>();
        List<Annotations> parameterAnnotations = new ArrayList<>();
        if (!accept(")")) {
            do {
                skipNewlines();
                parameterAnnotations.add(parseAnnotations());
                acceptWord("final");
                desc.append(parseParameterType().getDescriptor());
                names.add(peek().isName() ? next().text() : "arg" + names.size());
                skipNewlines();
            } while (accept(","));
            expect(")", "separate parameters with commas");
        }
        desc.append(')').append(returnType.getDescriptor());
        MethodNode method = parseMethod(annotations, modifiers, name, name.text(), desc.toString(), names, toMethods);
        // Set by .annotable while the body was read.
        int visible = method.visibleAnnotableParameterCount == 0 ? names.size() : method.visibleAnnotableParameterCount;
        int invisible = method.invisibleAnnotableParameterCount == 0 ? names.size() : method.invisibleAnnotableParameterCount;
        method.visibleParameterAnnotations = parameterLists(parameterAnnotations, true, visible, name);
        method.invisibleParameterAnnotations = parameterLists(parameterAnnotations, false, invisible, name);
        method.visibleAnnotableParameterCount = method.visibleParameterAnnotations == null ? 0 : visible;
        method.invisibleAnnotableParameterCount = method.invisibleParameterAnnotations == null ? 0 : invisible;
    }

    /** @param count how many parameters have a place for annotations; they are the last ones */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<AnnotationNode>[] parameterLists(List<Annotations> parameters, boolean visible, int count, Token at) {
        if (count > parameters.size()) {
            throw error(at, ".annotable says " + count + ", but there are only " + parameters.size() + " parameters", null);
        }
        List<AnnotationNode>[] lists = new List[count]; // generic arrays cannot be created directly
        int skipped = parameters.size() - count;
        boolean any = false;
        for (int i = 0; i < parameters.size(); i++) {
            List<AnnotationNode> list = visible ? parameters.get(i).visibleOrNull() : parameters.get(i).invisibleOrNull();
            if (list != null && i < skipped) {
                throw error(at, "Parameter " + (i + 1) + " has an annotation, but .annotable leaves room only for the last " + count, "remove .annotable or raise its number");
            }
            if (i >= skipped) {
                lists[i - skipped] = list;
            }
            any |= list != null;
        }
        return any ? lists : null;
    }

    /** @param parameterNames null when the parameters were written as a descriptor */
    private MethodNode parseMethod(Annotations annotations, List<Token> modifiers, Token at, String name, String desc,
                                   List<String> parameterNames, List<MethodNode> toMethods) {
        MethodNode method = new MethodNode(Opcodes.ASM9, access(modifiers, AsmText.Target.METHOD), name, desc, null, null);
        method.visibleAnnotations = annotations.visibleOrNull();
        method.invisibleAnnotations = annotations.invisibleOrNull();
        positions.put(method, at);
        toMethods.add(method);
        skipNewlinesBefore("throws", "default", "{");
        if (acceptWord("throws")) {
            method.exceptions = parseClassNames();
        }
        if (acceptWord("default")) {
            method.annotationDefault = parseElementValue();
        }
        skipNewlinesBefore("{");
        if (accept("{")) {
            new BodyParser(method, parameterNames == null ? List.of() : parameterNames).parse();
        } else {
            expectLineEnd();
            if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
                warn(at, "A method without a body must be abstract or native", null);
            }
        }
        return method;
    }

    private void skipNewlinesBefore(String... expected) {
        int ahead = 0;
        while (peek(ahead).kind() == Kind.NEWLINE) {
            ahead++;
        }
        for (String word : expected) {
            if (peek(ahead).word(word) || peek(ahead).is(word)) {
                pos += ahead;
                return;
            }
        }
    }

    // ---- method bodies

    private final class BodyParser {
        private record VarUse(AbstractInsnNode insn, Token token) {
        }

        private record Range(LabelNode start, LabelNode end) {
        }

        private record VarDeclaration(Token name, Type type, Integer slot, Range range, String signature) {
        }

        private final MethodNode method;
        private final Map<String, LabelNode> labels = new LinkedHashMap<>();
        private final Map<String, Token> labelUses = new LinkedHashMap<>();
        private final Set<String> defined = new HashSet<>();
        private final List<VarUse> uses = new ArrayList<>();
        private final List<VarDeclaration> declarations = new ArrayList<>();
        private final LocalNames names = new LocalNames();
        private int nextSlot;
        private boolean noCode;

        BodyParser(MethodNode method, List<String> parameterNames) {
            this.method = method;
            if ((method.access & Opcodes.ACC_STATIC) == 0) {
                names.parameter("this", nextSlot++);
            }
            Type[] types = Type.getArgumentTypes(method.desc);
            for (int i = 0; i < types.length; i++) {
                names.parameter(i < parameterNames.size() ? parameterNames.get(i) : "arg" + i, nextSlot);
                nextSlot += types[i].getSize();
            }
        }

        void parse() {
            Token open = tokens.get(pos - 1);
            skipNewlines();
            while (!peek().is("}")) {
                if (peek().kind() == Kind.END) {
                    throw error(open, "The body of " + method.name + " is never closed", "add }");
                }
                try {
                    parseStatement();
                } catch (SyntaxException e) {
                    diagnostics.add(e.diagnostic);
                    skipLine();
                }
                skipNewlines();
            }
            next();
            finish();
        }

        private void parseStatement() {
            Token token = peek();
            if (token.kind() == Kind.DIRECTIVE) {
                next();
                parseDirective(token);
                expectLineEnd();
                return;
            }
            if (token.isName() && peek(1).is(":")) {
                next();
                next();
                if (!defined.add(token.text())) {
                    throw error(token, "Label " + token.text() + " is already used in this method", null);
                }
                method.instructions.add(label(token.text()));
                return;
            }
            if (token.kind() != Kind.WORD) {
                throw error(token, "Expected an instruction but found " + token.describe(), null);
            }
            next();
            AbstractInsnNode insn = parseInstruction(token);
            if (insn != null) {
                positions.put(insn, token);
                method.instructions.add(insn);
            }
            expectLineEnd();
        }

        private LabelNode label(String name) {
            return labels.computeIfAbsent(name, k -> new LabelNode());
        }

        private LabelNode parseLabel() {
            Token token = expectName("a label");
            labelUses.putIfAbsent(token.text(), token);
            return label(token.text());
        }

        private Range parseRange() {
            LabelNode start = parseLabel();
            expect("..", "a range looks like L0..L1");
            return new Range(start, parseLabel());
        }

        private void parseDirective(Token directive) {
            switch (directive.text()) {
                case ".access" -> method.access = expectInt("the access flags") | method.access & Opcodes.ACC_DEPRECATED;
                case ".signature" -> method.signature = expectString("the generic signature");
                case ".no-code" -> noCode = true;
                case ".annotable" -> {
                    boolean visible = acceptWord("visible");
                    if (!visible && !acceptWord("invisible")) {
                        throw error(peek(), "Expected visible or invisible", "write .annotable visible 1");
                    }
                    int count = expectInt("the number of parameters");
                    if (visible) {
                        method.visibleAnnotableParameterCount = Math.max(0, count);
                    } else {
                        method.invisibleAnnotableParameterCount = Math.max(0, count);
                    }
                }
                case ".parameter" -> {
                    int access = access(parseModifiers(), AsmText.Target.PARAMETER);
                    Token name = expectName("the parameter's name");
                    if (method.parameters == null) {
                        method.parameters = new ArrayList<>();
                    }
                    boolean unnamed = name.kind() == Kind.WORD && name.text().equals("_");
                    method.parameters.add(new ParameterNode(unnamed ? null : name.text(), access));
                }
                case ".line" -> {
                    int number = expectInt("a line number");
                    LabelNode at;
                    if (method.instructions.getLast() instanceof LabelNode last) {
                        at = last;
                    } else {
                        at = new LabelNode();
                        method.instructions.add(at);
                    }
                    method.instructions.add(new LineNumberNode(number, at));
                }
                case ".catch" -> {
                    String exception = peek().word("any") ? null : "";
                    if (exception == null) {
                        next();
                    } else {
                        exception = parseClassName();
                    }
                    Range range = parseRange();
                    expect("->", "for example .catch any L0..L1 -> L2");
                    if (method.tryCatchBlocks == null) {
                        method.tryCatchBlocks = new ArrayList<>();
                    }
                    method.tryCatchBlocks.add(new TryCatchBlockNode(range.start(), range.end(), parseLabel(), exception));
                }
                case ".var" -> {
                    Token name = expectName("the variable's name");
                    expect(":", "for example .var count : int");
                    Type variableType = parseType();
                    Integer slot = accept("@") ? Integer.valueOf(expectInt("a slot number")) : null;
                    Range range = peek().isName() ? parseRange() : null;
                    String signature = peek().kind() == Kind.STRING ? next().text() : null;
                    declarations.add(new VarDeclaration(name, variableType, slot, range, signature));
                }
                // Other assemblers want these; here they are always worked out.
                case ".limit", ".stack", ".locals", ".maxs" -> {
                    while (peek().kind() != Kind.NEWLINE && !peek().is("}")) {
                        next();
                    }
                }
                default -> throw error(directive, "Unknown directive " + directive.text(), suggest(directive.text(), METHOD_DIRECTIVES));
            }
        }

        private AbstractInsnNode parseInstruction(Token token) {
            String name = token.text();
            if (name.equals("push")) {
                return push(parseConstant(), token);
            }
            if (name.equals("wide")) {
                return null;
            }
            Integer known = AsmText.OPCODES.get(name);
            if (known == null) {
                // javap's short forms, such as aload_0
                int underscore = name.lastIndexOf('_');
                Integer base = underscore > 0 ? AsmText.OPCODES.get(name.substring(0, underscore)) : null;
                if (base != null && base >= Opcodes.ILOAD && base <= Opcodes.ASTORE && name.substring(underscore + 1).matches("[0-3]")) {
                    int slot = name.charAt(underscore + 1) - '0';
                    nextSlot = Math.max(nextSlot, slot + size(base));
                    return new VarInsnNode(base, slot);
                }
                List<String> all = new ArrayList<>(AsmText.OPCODES.keySet());
                all.add("push");
                throw error(token, "Unknown instruction '" + name + "'", suggest(name, all));
            }
            int opcode = known;
            return switch (opcode) {
                case Opcodes.BIPUSH -> {
                    Token at = peek();
                    int value = expectInt("a number");
                    if (value < Byte.MIN_VALUE || value > Byte.MAX_VALUE) {
                        throw error(at, value + " does not fit in a byte", "use push, which picks the right instruction");
                    }
                    yield new IntInsnNode(opcode, value);
                }
                case Opcodes.SIPUSH -> {
                    Token at = peek();
                    int value = expectInt("a number");
                    if (value < Short.MIN_VALUE || value > Short.MAX_VALUE) {
                        throw error(at, value + " does not fit in a short", "use push, which picks the right instruction");
                    }
                    yield new IntInsnNode(opcode, value);
                }
                case Opcodes.NEWARRAY -> new IntInsnNode(opcode, parseArrayType());
                case Opcodes.LDC -> parseLdc();
                case Opcodes.ILOAD, Opcodes.LLOAD, Opcodes.FLOAD, Opcodes.DLOAD, Opcodes.ALOAD,
                     Opcodes.ISTORE, Opcodes.LSTORE, Opcodes.FSTORE, Opcodes.DSTORE, Opcodes.ASTORE, Opcodes.RET ->
                        variable(new VarInsnNode(opcode, 0), size(opcode));
                case Opcodes.IINC -> {
                    IincInsnNode insn = new IincInsnNode(0, 0);
                    variable(insn, 1);
                    accept(",");
                    Token at = peek();
                    insn.incr = expectInt("the amount to add");
                    if (insn.incr < Short.MIN_VALUE || insn.incr > Short.MAX_VALUE) {
                        throw error(at, "iinc adds at most 32767", "use iload, push, iadd and istore");
                    }
                    yield insn;
                }
                case Opcodes.IFEQ, Opcodes.IFNE, Opcodes.IFLT, Opcodes.IFGE, Opcodes.IFGT, Opcodes.IFLE,
                     Opcodes.IF_ICMPEQ, Opcodes.IF_ICMPNE, Opcodes.IF_ICMPLT, Opcodes.IF_ICMPGE, Opcodes.IF_ICMPGT, Opcodes.IF_ICMPLE,
                     Opcodes.IF_ACMPEQ, Opcodes.IF_ACMPNE, Opcodes.GOTO, Opcodes.JSR, Opcodes.IFNULL, Opcodes.IFNONNULL ->
                        new JumpInsnNode(opcode, parseLabel());
                case Opcodes.TABLESWITCH, Opcodes.LOOKUPSWITCH -> parseSwitch(opcode, token);
                case Opcodes.GETSTATIC, Opcodes.PUTSTATIC, Opcodes.GETFIELD, Opcodes.PUTFIELD -> {
                    Member member = parseMemberName();
                    yield new FieldInsnNode(opcode, member.owner(), member.name(), parseFieldDescriptor());
                }
                case Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESPECIAL, Opcodes.INVOKESTATIC, Opcodes.INVOKEINTERFACE -> {
                    boolean isInterface = acceptWord("interface") || opcode == Opcodes.INVOKEINTERFACE;
                    Member member = parseMemberName();
                    String desc = parseMethodDescriptor();
                    if (opcode == Opcodes.INVOKEINTERFACE && peek().kind() == Kind.NUMBER) {
                        next();
                    }
                    yield new MethodInsnNode(opcode, member.owner(), member.name(), desc, isInterface);
                }
                case Opcodes.INVOKEDYNAMIC -> {
                    String target = expectName("the call's name").text();
                    String desc = parseMethodDescriptor();
                    List<Object> block = parseBootstrap();
                    yield new InvokeDynamicInsnNode(target, desc, (Handle) block.get(0), block.subList(1, block.size()).toArray());
                }
                case Opcodes.NEW -> new TypeInsnNode(opcode, parseClassName());
                case Opcodes.ANEWARRAY, Opcodes.CHECKCAST, Opcodes.INSTANCEOF -> {
                    Token at = peek();
                    Type operand = parseType();
                    if (operand.getSort() < Type.ARRAY) {
                        throw error(at, "'" + at.text() + "' is a primitive type", opcode == Opcodes.ANEWARRAY ? "use newarray" : null);
                    }
                    yield new TypeInsnNode(opcode, operand.getInternalName());
                }
                case Opcodes.MULTIANEWARRAY -> {
                    Token at = peek();
                    Type array = parseType();
                    int dimensions = expectInt("the number of dimensions");
                    if (array.getSort() != Type.ARRAY || dimensions < 1 || dimensions > array.getDimensions()) {
                        throw error(at, "The type must have at least as many [] as dimensions are created", "for example multianewarray int[][] 2");
                    }
                    yield new MultiANewArrayInsnNode(array.getDescriptor(), dimensions);
                }
                default -> new InsnNode(opcode);
            };
        }

        private static int size(int opcode) {
            return switch (opcode) {
                case Opcodes.LLOAD, Opcodes.DLOAD, Opcodes.LSTORE, Opcodes.DSTORE -> 2;
                default -> 1;
            };
        }

        private AbstractInsnNode variable(AbstractInsnNode insn, int size) {
            Token token = next();
            if (token.kind() == Kind.NUMBER && token.value() instanceof Integer slot && slot >= 0 && slot <= 65535) {
                setSlot(insn, slot);
                nextSlot = Math.max(nextSlot, slot + size);
            } else if (token.isName()) {
                uses.add(new VarUse(insn, token));
            } else {
                throw error(token, "Expected a variable name or slot number but found " + token.describe(), null);
            }
            return insn;
        }

        private static void setSlot(AbstractInsnNode insn, int slot) {
            if (insn instanceof VarInsnNode var) {
                var.var = slot;
            } else {
                ((IincInsnNode) insn).var = slot;
            }
        }

        private int parseArrayType() {
            Token token = next();
            Integer operand = switch (token.text()) {
                case "boolean" -> Opcodes.T_BOOLEAN;
                case "char" -> Opcodes.T_CHAR;
                case "float" -> Opcodes.T_FLOAT;
                case "double" -> Opcodes.T_DOUBLE;
                case "byte" -> Opcodes.T_BYTE;
                case "short" -> Opcodes.T_SHORT;
                case "int" -> Opcodes.T_INT;
                case "long" -> Opcodes.T_LONG;
                default -> null;
            };
            if (operand == null) {
                throw error(token, "newarray makes arrays of primitive types", "use anewarray for " + token.text());
            }
            return operand;
        }

        private LdcInsnNode parseLdc() {
            Token at = peek();
            if (at.word("null")) {
                throw error(at, "ldc cannot load null", "use aconst_null");
            }
            return new LdcInsnNode(parseConstant());
        }

        private AbstractInsnNode push(Object value, Token at) {
            if (value instanceof Integer number) {
                if (number >= -1 && number <= 5) {
                    return new InsnNode(Opcodes.ICONST_0 + number);
                }
                if (number >= Byte.MIN_VALUE && number <= Byte.MAX_VALUE) {
                    return new IntInsnNode(Opcodes.BIPUSH, number);
                }
                if (number >= Short.MIN_VALUE && number <= Short.MAX_VALUE) {
                    return new IntInsnNode(Opcodes.SIPUSH, number);
                }
            } else if (value instanceof Long number && (number == 0 || number == 1)) {
                return new InsnNode(number == 0 ? Opcodes.LCONST_0 : Opcodes.LCONST_1);
            } else if (value instanceof Float number && (number.equals(0f) || number == 1 || number == 2)) {
                return new InsnNode(number == 0 ? Opcodes.FCONST_0 : number == 1 ? Opcodes.FCONST_1 : Opcodes.FCONST_2);
            } else if (value instanceof Double number && (number.equals(0d) || number == 1)) {
                return new InsnNode(number == 0 ? Opcodes.DCONST_0 : Opcodes.DCONST_1);
            }
            return new LdcInsnNode(value);
        }

        private AbstractInsnNode parseSwitch(int opcode, Token at) {
            expect("{", "list the cases in braces");
            skipNewlines();
            TreeMap<Integer, LabelNode> cases = new TreeMap<>();
            LabelNode fallback = null;
            while (!accept("}")) {
                Token item = peek();
                boolean isDefault = acceptWord("default");
                Integer key = null;
                if (!isDefault) {
                    acceptWord("case");
                    key = expectInt("a case value");
                }
                if (!accept("->") && !accept(":")) {
                    throw error(peek(), "Expected '->' but found " + peek().describe(), "for example case 1 -> L1");
                }
                LabelNode target = parseLabel();
                if (isDefault) {
                    fallback = target;
                } else if (cases.put(key, target) != null) {
                    throw error(item, "Case " + key + " appears twice", null);
                }
                endOfItem();
            }
            if (fallback == null) {
                throw error(at, "The switch has no default", "add default -> label");
            }
            if (opcode == Opcodes.LOOKUPSWITCH || cases.isEmpty()) {
                int[] keys = cases.keySet().stream().mapToInt(Integer::intValue).toArray();
                return new LookupSwitchInsnNode(fallback, keys, cases.values().toArray(LabelNode[]::new));
            }
            int low = cases.firstKey();
            int high = cases.lastKey();
            if ((long) high - low >= 16000) {
                throw error(at, "The cases are too far apart for a tableswitch", "use lookupswitch");
            }
            LabelNode[] targets = new LabelNode[high - low + 1];
            for (int i = 0; i < targets.length; i++) {
                targets[i] = cases.getOrDefault(low + i, fallback);
            }
            return new TableSwitchInsnNode(low, high, fallback, targets);
        }

        private void finish() {
            boolean abstractLike = (method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0;
            boolean hasCode = false;
            for (AbstractInsnNode insn : method.instructions) {
                hasCode |= insn.getOpcode() >= 0;
            }
            if (!hasCode) {
                if (!noCode && !abstractLike) {
                    report(positions.get(method), "The body of " + method.name + " has no instructions", "even an empty method needs a return");
                }
                method.instructions.clear();
                return;
            }
            if (noCode || abstractLike) {
                report(positions.get(method), method.name + " is abstract or native and cannot have instructions", null);
            }
            labelUses.forEach((name, use) -> {
                if (!defined.contains(name)) {
                    report(use, "Label " + name + " is not defined", suggest(name, defined));
                }
            });
            declareVariables();
            resolveVariables();
        }

        private void declareVariables() {
            Map<AbstractInsnNode, Integer> index = new IdentityHashMap<>();
            for (VarDeclaration declaration : declarations) {
                if (declaration.slot() != null) {
                    nextSlot = Math.max(nextSlot, declaration.slot() + declaration.type().getSize());
                }
            }
            LabelNode first = null;
            LabelNode last = null;
            for (VarDeclaration declaration : declarations) {
                if (declaration.range() == null && first == null) {
                    first = new LabelNode();
                    last = new LabelNode();
                    method.instructions.insert(first);
                    method.instructions.add(last);
                }
            }
            int position = 0;
            for (AbstractInsnNode insn : method.instructions) {
                index.put(insn, position++);
            }
            for (VarDeclaration declaration : declarations) {
                String name = declaration.name().text();
                Range range = declaration.range() == null ? new Range(first, last) : declaration.range();
                Integer start = index.get(range.start());
                Integer end = index.get(range.end());
                if (start == null || end == null) {
                    continue;
                }
                int slot;
                if (declaration.slot() != null) {
                    slot = declaration.slot();
                } else {
                    int existing = names.resolve(name, start, false);
                    slot = existing >= 0 ? existing : nextSlot;
                    nextSlot = Math.max(nextSlot, slot + declaration.type().getSize());
                }
                names.variable(new LocalNames.Variable(name, slot, start, end));
                if (method.localVariables == null) {
                    method.localVariables = new ArrayList<>();
                }
                method.localVariables.add(new LocalVariableNode(name, declaration.type().getDescriptor(), declaration.signature(),
                        range.start(), range.end(), slot));
            }
        }

        private void resolveVariables() {
            Map<String, Integer> fresh = new LinkedHashMap<>();
            Map<AbstractInsnNode, Integer> index = new IdentityHashMap<>();
            int position = 0;
            for (AbstractInsnNode insn : method.instructions) {
                index.put(insn, position++);
            }
            // Numbered names reserve their slots before new variables are placed.
            for (VarUse use : uses) {
                int slot = names.resolve(use.token().text(), index.getOrDefault(use.insn(), 0), Disassembler.isStore(use.insn().getOpcode()));
                if (slot >= 0) {
                    nextSlot = Math.max(nextSlot, slot + size(use.insn().getOpcode()));
                }
            }
            uses.sort(Comparator.comparingInt(use -> index.getOrDefault(use.insn(), 0)));
            for (VarUse use : uses) {
                String name = use.token().text();
                int opcode = use.insn().getOpcode();
                int slot = names.resolve(name, index.getOrDefault(use.insn(), 0), Disassembler.isStore(opcode));
                if (slot < 0) {
                    Integer known = fresh.get(name);
                    if (known == null) {
                        if (!Disassembler.isStore(opcode) && uses.stream().noneMatch(other -> other.token().text().equals(name)
                                && Disassembler.isStore(other.insn().getOpcode()))) {
                            report(use.token(), "Variable " + name + " is read but never set", "slots can be written as numbers");
                            continue;
                        }
                        known = nextSlot;
                        fresh.put(name, known);
                        nextSlot += size(opcode);
                    }
                    slot = known;
                }
                setSlot(use.insn(), slot);
            }
        }
    }
}
