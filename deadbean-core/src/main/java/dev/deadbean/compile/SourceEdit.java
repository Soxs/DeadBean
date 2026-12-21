package dev.deadbean.compile;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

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

    private final String after;
    private final Set<Node> keep = new HashSet<>();
    private final List<Member> afterMembers = new ArrayList<>();

    SourceEdit(String before, String after) {
        this.after = after;
        List<Member> beforeMembers = new ArrayList<>();
        JavaOutline.parse(before).forEach(node -> collect(node, "", beforeMembers));
        JavaOutline.parse(after).forEach(node -> collect(node, "", afterMembers));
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
        boolean isStatic = (" " + node.header() + " ").contains(" static ") || node.name().equals("static") && node.kind() == Kind.INITIALIZER;
        if (node.kind() == Kind.INITIALIZER || node.kind() == Kind.FIELD && node.header().contains("=")) {
            if (isStatic) {
                staticInitializers.add(member.path());
            } else {
                constructors.add(member.path());
            }
        }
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

    /** The edited source with every unedited body emptied. Line numbers stay the same. */
    String stubbed() {
        StringBuilder text = new StringBuilder(after);
        List<Member> withBodies = afterMembers.stream()
                .filter(member -> member.node().hasBody() && !keep.contains(member.node()))
                .filter(member -> member.node().kind() == Kind.METHOD || member.node().kind() == Kind.INITIALIZER)
                .toList();
        // From the end, so that earlier positions stay valid.
        for (int i = withBodies.size() - 1; i >= 0; i--) {
            Node node = withBodies.get(i).node();
            String body = after.substring(node.bodyStart(), node.end());
            text.replace(node.bodyStart(), node.end(), stub(node, body));
        }
        return text.toString();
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
