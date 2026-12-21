package dev.deadbean.compile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.deadbean.asm.Diagnostic;
import dev.deadbean.source.JavaLexer;
import dev.deadbean.source.JavaOutline;
import dev.deadbean.source.JavaOutline.Kind;
import dev.deadbean.source.JavaOutline.Node;

/**
 * Compares a source file before and after editing, and prepares a version in which only the edited parts have
 * real code. Compiling that version cannot fail because of mistakes a decompiler made somewhere else.
 */
final class SourceEdit {
    /** A member together with the classes around it. */
    record Member(String path, Node node) {
    }

    /** Null when the shape of a class changed, so everything has to be compiled. */
    final List<Member> toCompile;
    /** Members of the old source that are gone. */
    final List<Member> removed = new ArrayList<>();
    /** Fields whose declaration is new or different. */
    final List<Member> changedFields = new ArrayList<>();
    /** Classes, by path, whose static initializer must be replaced. */
    final Set<String> staticInitializers = new HashSet<>();
    final boolean unchanged;

    private final String before;
    private final String after;
    private final Set<Node> keep = new HashSet<>();
    private final List<Member> afterMembers = new ArrayList<>();
    /** Paths of interfaces, whose fields are static without saying so. */
    private final Set<String> interfaces = new HashSet<>();

    SourceEdit(String before, String after) {
        this.before = before;
        this.after = after;
        List<Member> beforeMembers = new ArrayList<>();
        JavaOutline.parse(before).forEach(node -> collect(node, "", beforeMembers));
        JavaOutline.parse(after).forEach(node -> collect(node, "", afterMembers));
        for (Member member : afterMembers) {
            if (member.node().kind() == Kind.CLASS && (" " + member.node().header()).contains(" interface ")) {
                interfaces.add(member.path() + "/" + member.node().name());
            }
        }
        unchanged = code(before).equals(code(after));
        toCompile = sameShape(beforeMembers, before) ? compare(beforeMembers, before) : null;
    }

    private static void collect(Node node, String path, List<Member> into) {
        into.add(new Member(path, node));
        if (node.kind() == Kind.CLASS) {
            node.members().forEach(member -> collect(member, path + "/" + node.name(), into));
        }
    }

    /** Text without comments and whitespace, so that reformatting does not count as a change. */
    private static String code(String text) {
        return JavaLexer.tokenize(text).stream().filter(token -> token.kind() != JavaLexer.Kind.COMMENT)
                .map(JavaLexer.Token::text).collect(Collectors.joining(" "));
    }

    private static String code(String source, Node node) {
        return code(source.substring(node.start(), node.end()));
    }

    /** Class declarations and enum constants must match for methods to be exchanged one by one. */
    private boolean sameShape(List<Member> beforeMembers, String before) {
        return shape(beforeMembers, before).equals(shape(afterMembers, after));
    }

    private static List<String> shape(List<Member> members, String source) {
        List<String> shape = new ArrayList<>();
        for (Member member : members) {
            if (member.node().kind() == Kind.CLASS) {
                shape.add(member.path() + ' ' + member.node().header());
            } else if (member.node().kind() == Kind.ENUM_CONSTANTS) {
                shape.add(member.path() + ' ' + code(source, member.node()));
            }
        }
        return shape;
    }

    private List<Member> compare(List<Member> beforeMembers, String before) {
        List<Member> compile = new ArrayList<>();
        Map<String, Member> old = index(beforeMembers);
        Map<String, Member> current = index(afterMembers);
        Set<String> constructors = new HashSet<>();
        old.forEach((key, member) -> {
            if (!current.containsKey(key)) {
                noteInitializer(member, constructors);
                if (member.node().kind() == Kind.METHOD || member.node().kind() == Kind.FIELD) {
                    removed.add(member);
                }
            }
        });
        current.forEach((key, member) -> {
            Member previous = old.get(key);
            if (previous != null) {
                if (code(before, previous.node()).equals(code(after, member.node()))) {
                    return;
                }
                noteInitializer(previous, constructors);
            }
            switch (member.node().kind()) {
                case METHOD -> compile.add(member);
                case FIELD -> {
                    changedFields.add(member);
                    noteInitializer(member, constructors);
                }
                default -> noteInitializer(member, constructors);
            }
        });
        // Field initializers and initializer blocks are compiled into constructors, so these belong together.
        implicitConstructors.addAll(constructors);
        for (Member member : afterMembers) {
            if (isConstructor(member) && constructors.contains(member.path()) && !compile.contains(member)) {
                compile.add(member);
            }
        }
        compile.stream().filter(SourceEdit::isConstructor).forEach(member -> constructors.add(member.path()));
        for (Member member : afterMembers) {
            if (member.node().kind() == Kind.INITIALIZER) {
                boolean isStatic = member.node().name().equals("static");
                if (isStatic ? staticInitializers.contains(member.path()) : constructors.contains(member.path())) {
                    keep.add(member.node());
                }
            }
        }
        compile.forEach(member -> keep.add(member.node()));
        return compile;
    }

    private static boolean isConstructor(Member member) {
        return member.node().kind() == Kind.METHOD && member.path().endsWith("/" + member.node().name());
    }

    /** Classes, by path, whose constructors must be replaced, including ones the source does not show. */
    final Set<String> implicitConstructors = new HashSet<>();

    private void noteInitializer(Member member, Set<String> constructors) {
        Node node = member.node();
        boolean isStatic = isStatic(member);
        if (node.kind() == Kind.INITIALIZER || node.kind() == Kind.FIELD && node.header().contains("=")) {
            if (isStatic) {
                staticInitializers.add(member.path());
            } else {
                constructors.add(member.path());
            }
        }
    }

    private boolean isStatic(Member member) {
        Node node = member.node();
        return (" " + node.header() + " ").contains(" static ") || node.name().equals("static") && node.kind() == Kind.INITIALIZER
                || node.kind() == Kind.FIELD && interfaces.contains(member.path());
    }

    /** Members by path and header. Initializer blocks have no name, so they are numbered. */
    private static Map<String, Member> index(List<Member> members) {
        Map<String, Member> index = new LinkedHashMap<>();
        Map<String, Integer> blocks = new LinkedHashMap<>();
        for (Member member : members) {
            Node node = member.node();
            if (node.kind() == Kind.CLASS || node.kind() == Kind.ENUM_CONSTANTS) {
                continue;
            }
            String identity = node.header();
            if (node.kind() == Kind.FIELD) {
                identity = "field " + node.name();
            } else if (node.kind() == Kind.INITIALIZER) {
                identity = node.name() + " block " + blocks.merge(member.path() + node.name(), 1, Integer::sum);
            }
            index.put(member.path() + ' ' + identity, member);
        }
        return index;
    }

    private record Cut(int start, int end, String text) {
    }

    /**
     * The edited source with everything emptied that was not edited. Line numbers stay the same.
     *
     * @param withoutImports lines with imports to leave out
     */
    String stubbed(Set<Integer> withoutImports) {
        List<Cut> cuts = new ArrayList<>();
        for (Member member : afterMembers) {
            Node node = member.node();
            boolean hasCode = node.kind() == Kind.METHOD || node.kind() == Kind.INITIALIZER;
            if (hasCode && node.hasBody() && !keep.contains(node)) {
                cuts.add(new Cut(node.bodyStart(), node.end(), stub(node, after.substring(node.bodyStart(), node.end()))));
            } else if (node.kind() == Kind.FIELD && !(isStatic(member) ? staticInitializers : implicitConstructors).contains(member.path())) {
                Cut cut = withoutValue(node);
                if (cut != null) {
                    cuts.add(cut);
                }
            }
        }
        int line = 1;
        for (int start = 0; start < after.length(); line++) {
            int end = after.indexOf('\n', start) < 0 ? after.length() : after.indexOf('\n', start);
            if (withoutImports.contains(line)) {
                cuts.add(new Cut(start, end, ""));
            }
            start = end + 1;
        }
        cuts.sort(Comparator.comparingInt(Cut::start).reversed());
        StringBuilder text = new StringBuilder(after);
        // From the end, so that earlier positions stay valid.
        cuts.forEach(cut -> text.replace(cut.start(), cut.end(), cut.text()));
        return text.toString();
    }

    /** Replaces what a field starts with, unless it is a simple constant that other code may need. */
    private Cut withoutValue(Node field) {
        List<JavaLexer.Token> tokens = JavaLexer.tokenize(after.substring(field.start(), field.end())).stream()
                .filter(token -> token.kind() != JavaLexer.Kind.COMMENT).toList();
        int depth = 0;
        int equals = -1;
        for (int i = 0; i < tokens.size() && equals < 0; i++) {
            depth += tokens.get(i).is("(") ? 1 : tokens.get(i).is(")") ? -1 : 0;
            equals = depth == 0 && tokens.get(i).is("=") ? i : -1;
        }
        if (equals < 2) {
            return null;
        }
        List<JavaLexer.Token> value = tokens.subList(equals + 1, tokens.size() - 1);
        if (value.isEmpty() || isSimple(value)) {
            return null;
        }
        int start = field.start() + value.get(0).start();
        int end = field.start() + value.get(value.size() - 1).end();
        String nothing = switch (tokens.get(equals - 2).text()) {
            // Not a plain 0 or false: the compiler would copy such a constant to wherever the field is used.
            case "boolean" -> "(Boolean) null";
            case "char" -> "(Character) null";
            case "int" -> "(Integer) null";
            case "byte", "short", "long", "float", "double" -> {
                String type = tokens.get(equals - 2).text();
                yield "(" + Character.toUpperCase(type.charAt(0)) + type.substring(1) + ") null";
            }
            default -> "null";
        };
        return new Cut(start, end, nothing + "\n".repeat((int) lines(after.substring(start, end))));
    }

    /** Literals, names and operators. Anything that calls or creates something is not simple. */
    private static boolean isSimple(List<JavaLexer.Token> value) {
        for (int i = 0; i < value.size(); i++) {
            JavaLexer.Token token = value.get(i);
            boolean call = token.is("(") && i > 0 && value.get(i - 1).kind() == JavaLexer.Kind.WORD;
            if (call || token.is("new") || token.is("{") || token.is("[") || token.is("->") || token.is("::") || token.is(",") || token.is("class")
                    || token.is("switch") || token.is("instanceof")) {
                return false;
            }
        }
        return true;
    }

    /** Lines with imports that do not compile. Decompilers sometimes add ones that are not needed, or not allowed. */
    Set<Integer> faultyImports(List<Diagnostic> problems) {
        return problems.stream().filter(Diagnostic::isError).map(Diagnostic::line).filter(line -> isImport(line, false)).collect(Collectors.toSet());
    }

    /** Whether a line belongs to something that was edited or has to be compiled together with it. */
    boolean isEdited(int line) {
        return isImport(line, true) || afterMembers.stream().filter(member -> keep.contains(member.node()) || changedFields.contains(member))
                .map(member -> lines(member.node())).anyMatch(range -> line >= range[0] && line <= range[1]);
    }

    /** @param added whether to look for imports that were not there before, or for those that were */
    private boolean isImport(int line, boolean added) {
        String text = after.lines().skip(line - 1L).findFirst().orElse("").strip();
        return text.startsWith("import ") && before.lines().map(String::strip).noneMatch(text::equals) == added;
    }

    private static String stub(Node node, String body) {
        StringBuilder stub = new StringBuilder("{ ");
        boolean compact = node.kind() == Kind.METHOD && !node.header().contains("(");
        if (node.kind() == Kind.INITIALIZER) {
            // An initializer has to be able to finish, as far as the compiler can tell.
            stub.append("if (true) throw null; ");
        } else if (!compact) {
            stub.append(constructorCall(body)).append("throw null; ");
        }
        String soFar = stub.toString();
        long missing = lines(body) - lines(soFar);
        return stub.append("\n".repeat((int) Math.max(0, missing))).append('}').toString();
    }

    private static long lines(String text) {
        return text.chars().filter(c -> c == '\n').count();
    }

    /** A leading {@code this(..)} or {@code super(..)} must stay, because the compiler insists on it. */
    private static String constructorCall(String body) {
        int depth = 0;
        boolean call = false;
        for (JavaLexer.Token token : JavaLexer.tokenize(body.substring(1))) {
            if (token.kind() == JavaLexer.Kind.COMMENT) {
                continue;
            }
            if (token.is("(")) {
                depth++;
            } else if (token.is(")")) {
                depth--;
            } else if (depth == 0 && (token.is("this") || token.is("super"))) {
                call = true;
            } else if (depth == 0 && (token.is("=") || token.is("{") || token.is("return") || token.is("if"))) {
                return "";
            } else if (depth == 0 && token.is(";")) {
                String statement = body.substring(1, 1 + token.end()).strip();
                return call && statement.matches("(?s).*\\b(this|super)\\s*\\(.*") && !statement.matches("(?s).*\\b(this|super)\\s*\\..*\\(.*") ? statement + " " : "";
            }
        }
        return "";
    }

    /** 1-based first and last line of a node in the edited source. */
    int[] lines(Node node) {
        int first = 1;
        for (int i = 0; i < node.start(); i++) {
            first += after.charAt(i) == '\n' ? 1 : 0;
        }
        int last = first;
        for (int i = node.start(); i < Math.min(node.end(), after.length()); i++) {
            last += after.charAt(i) == '\n' ? 1 : 0;
        }
        return new int[] {first, last};
    }
}
