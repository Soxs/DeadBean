package dev.deadbean.source;

import java.util.ArrayList;
import java.util.List;

import dev.deadbean.source.JavaLexer.Token;

/**
 * The structure of a Java file: which text belongs to which class, method, field or initializer.
 * Method bodies are not parsed, so mistakes inside them do no harm.
 */
public final class JavaOutline {
    public enum Kind { CLASS, METHOD, FIELD, INITIALIZER, ENUM_CONSTANTS }

    /**
     * One member of a class, or a top-level class.
     *
     * @param header    text before the body, with whitespace collapsed; identifies the member
     * @param start     offset of the first token, annotations included
     * @param bodyStart offset of the opening brace, or -1 when there is no body
     * @param end       offset just past the closing brace or semicolon
     * @param members   what a class contains
     */
    public record Node(Kind kind, String name, String header, int start, int bodyStart, int end, List<Node> members) {
        public boolean hasBody() {
            return bodyStart >= 0;
        }

        /** Every node below this one, and this one. */
        public List<Node> flatten() {
            List<Node> all = new ArrayList<>();
            all.add(this);
            members.forEach(member -> all.addAll(member.flatten()));
            return all;
        }
    }

    private final String source;
    private final List<Token> tokens;
    private int pos;

    private JavaOutline(String source) {
        this.source = source;
        this.tokens = JavaLexer.tokenize(source).stream().filter(token -> token.kind() != JavaLexer.Kind.COMMENT).toList();
    }

    /** Top-level classes in order. Unbalanced braces end the outline early instead of failing. */
    public static List<Node> parse(String source) {
        JavaOutline outline = new JavaOutline(source);
        List<Node> types = new ArrayList<>();
        while (outline.pos < outline.tokens.size()) {
            Token token = outline.tokens.get(outline.pos);
            if (token.is("package") || token.is("import")) {
                outline.skipPast(";");
            } else if (token.is(";") || token.is("}")) {
                outline.pos++;
            } else {
                Node node = outline.member(null);
                if (node == null) {
                    break;
                }
                types.add(node);
            }
        }
        return types;
    }

    private Token at(int index) {
        return index >= 0 && index < tokens.size() ? tokens.get(index) : new Token(JavaLexer.Kind.SYMBOL, source.length(), source.length(), "");
    }

    private void skipPast(String symbol) {
        while (pos < tokens.size() && !tokens.get(pos).is(symbol)) {
            pos++;
        }
        pos++;
    }

    /** Moves from an opening bracket to just past the matching closing one. */
    private void skipBlock() {
        int depth = 0;
        while (pos < tokens.size()) {
            Token token = tokens.get(pos++);
            if (token.is("{") || token.is("(")) {
                depth++;
            } else if (token.is("}") || token.is(")")) {
                if (--depth == 0) {
                    return;
                }
            }
        }
    }

    /** @param enclosing simple name of the class around this member, or null at the top level */
    private Node member(String enclosing) {
        int first = pos;
        String typeName = null;
        String typeKind = null;
        String methodName = null;
        boolean assigned = false;
        int angles = 0;
        while (pos < tokens.size()) {
            Token token = tokens.get(pos);
            if (token.is("@") && at(pos + 1).kind() == JavaLexer.Kind.WORD && !at(pos + 1).is("interface")) {
                pos += 2;
                while (at(pos).is(".")) {
                    pos += 2;
                }
                if (at(pos).is("(")) {
                    skipBlock();
                }
                continue;
            }
            if (token.is("<")) {
                angles++;
            } else if (token.is(">")) {
                angles--;
            } else if (token.is("=")) {
                assigned = true;
            } else if (typeKind == null && methodName == null && !assigned && angles == 0 && isTypeKeyword()) {
                typeKind = token.text();
                typeName = at(pos + 1).text();
                pos++;
            } else if (token.is("(")) {
                if (!assigned && methodName == null && typeKind == null) {
                    methodName = at(pos - 1).text();
                }
                skipBlock();
                continue;
            } else if (token.is(";")) {
                pos++;
                Kind kind = methodName != null ? Kind.METHOD : typeKind != null ? Kind.CLASS : Kind.FIELD;
                String name = methodName != null ? methodName : typeKind != null ? typeName : fieldName(first);
                return node(kind, name, first, pos - 1, -1, token.end(), List.of());
            } else if (token.is("{")) {
                int open = pos;
                if (assigned) {
                    skipBlock();
                    continue;
                }
                if (typeKind != null) {
                    pos++;
                    List<Node> members = body(typeName, typeKind.equals("enum"));
                    return node(Kind.CLASS, typeName, first, open, token.start(), endOf(pos - 1), members);
                }
                skipBlock();
                // A record's compact constructor has a name but no parameters.
                boolean compact = methodName == null && enclosing != null && at(open - 1).is(enclosing);
                Kind kind = methodName != null || compact ? Kind.METHOD : Kind.INITIALIZER;
                String name = methodName != null ? methodName : compact ? enclosing : at(first).is("static") ? "static" : "";
                return node(kind, name, first, open, token.start(), endOf(pos - 1), List.of());
            } else if (token.is("}")) {
                return null;
            }
            pos++;
        }
        return null;
    }

    private boolean isTypeKeyword() {
        Token token = at(pos);
        if (at(pos + 1).kind() != JavaLexer.Kind.WORD) {
            return false;
        }
        return token.is("class") || token.is("interface") || token.is("enum")
                || token.is("record") && (at(pos + 2).is("(") || at(pos + 2).is("<"));
    }

    private List<Node> body(String typeName, boolean isEnum) {
        List<Node> members = new ArrayList<>();
        if (isEnum) {
            int first = pos;
            while (pos < tokens.size() && !at(pos).is(";") && !at(pos).is("}")) {
                if (at(pos).is("(") || at(pos).is("{")) {
                    skipBlock();
                } else {
                    pos++;
                }
            }
            if (pos > first) {
                members.add(node(Kind.ENUM_CONSTANTS, "", first, pos, -1, at(pos - 1).end(), List.of()));
            }
        }
        while (pos < tokens.size()) {
            if (at(pos).is("}")) {
                pos++;
                break;
            }
            if (at(pos).is(";")) {
                pos++;
                continue;
            }
            Node member = member(typeName);
            if (member == null) {
                break;
            }
            members.add(member);
        }
        return members;
    }

    private String fieldName(int first) {
        for (int i = first; i < pos; i++) {
            Token after = at(i + 1);
            if (at(i).kind() == JavaLexer.Kind.WORD && (after.is("=") || after.is(";") || after.is(",") || after.is("["))
                    && i > first && (at(i - 1).kind() == JavaLexer.Kind.WORD || at(i - 1).is(">") || at(i - 1).is("]"))) {
                return at(i).text();
            }
        }
        return "";
    }

    private int endOf(int index) {
        return at(Math.min(index, tokens.size() - 1)).end();
    }

    private Node node(Kind kind, String name, int first, int headerEnd, int bodyStart, int end, List<Node> members) {
        StringBuilder header = new StringBuilder();
        for (int i = first; i < Math.min(headerEnd, tokens.size()); i++) {
            header.append(i == first ? "" : " ").append(tokens.get(i).text());
        }
        return new Node(kind, name, header.toString(), at(first).start(), bodyStart, end, members);
    }
}
