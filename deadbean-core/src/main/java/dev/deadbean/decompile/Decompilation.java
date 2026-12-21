package dev.deadbean.decompile;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import dev.deadbean.source.JavaLexer;

/**
 * Decompiled source with its links.
 *
 * @param engine   identifier of the engine that produced it
 * @param symbols  sorted by position
 * @param warnings what went less than perfectly, for people
 * @param failures number of methods that could not be decompiled
 */
public record Decompilation(String engine, String className, String text, List<Symbol> symbols, List<String> warnings, int failures) {
    /** The symbol at an offset, or null. */
    public Symbol symbolAt(int offset) {
        int low = 0;
        int high = symbols.size() - 1;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            Symbol symbol = symbols.get(middle);
            if (offset < symbol.start()) {
                high = middle - 1;
            } else if (offset > symbol.end()) {
                low = middle + 1;
            } else {
                return symbol;
            }
        }
        return null;
    }

    /**
     * Where a class or member is declared, or null.
     *
     * @param name member name, or null for the class itself
     * @param desc null to accept any overload
     */
    public Symbol declaration(String owner, String name, String desc) {
        for (Symbol symbol : symbols) {
            if (symbol.declaration() && symbol.kind() != Symbol.Kind.VARIABLE && symbol.owner().equals(owner)
                    && Objects.equals(symbol.name(), name) && (desc == null || desc.equals(symbol.desc()))) {
                return symbol;
            }
        }
        return null;
    }

    /** 1-based line of an offset. */
    public int lineOf(int offset) {
        int line = 1;
        for (int i = 0; i < Math.min(offset, text.length()); i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /** The source of one member with its annotations and comments, or null when it does not appear in the text. */
    public String member(String owner, String name, String desc) {
        Symbol declaration = declaration(owner, name, desc);
        if (declaration == null) {
            return null;
        }
        List<JavaLexer.Token> tokens = JavaLexer.tokenize(text);
        int at = 0;
        while (at < tokens.size() && tokens.get(at).start() < declaration.start()) {
            at++;
        }
        int first = startOfMember(tokens, at);
        int last = endOfMember(tokens, at, declaration.kind() == Symbol.Kind.METHOD);
        int from = text.lastIndexOf('\n', tokens.get(first).start()) + 1;
        int to = last < tokens.size() ? tokens.get(last).end() : text.length();
        return text.substring(from, to).stripIndent();
    }

    /** Walks back to just after the previous member, stepping over annotation arguments. */
    private static int startOfMember(List<JavaLexer.Token> tokens, int at) {
        int first = at;
        int brackets = 0;
        while (first > 0) {
            JavaLexer.Token token = tokens.get(first - 1);
            if (token.is(")")) {
                brackets++;
            } else if (token.is("(")) {
                brackets--;
            } else if (brackets == 0 && (token.is(";") || token.is("{") || token.is("}"))) {
                break;
            }
            first--;
        }
        return first;
    }

    private static int endOfMember(List<JavaLexer.Token> tokens, int at, boolean isMethod) {
        int depth = 0;
        int last = at;
        for (; last < tokens.size(); last++) {
            JavaLexer.Token token = tokens.get(last);
            if (token.is("{") || token.is("(")) {
                depth++;
            } else if (token.is("}") || token.is(")")) {
                depth--;
                if (depth == 0 && token.is("}") && isMethod) {
                    break;
                }
            } else if (depth == 0 && token.is(";")) {
                break;
            }
        }
        return last;
    }

    static List<Symbol> sorted(List<Symbol> symbols) {
        return symbols.stream().sorted(Comparator.comparingInt(Symbol::start).thenComparingInt(Symbol::end)).toList();
    }
}
