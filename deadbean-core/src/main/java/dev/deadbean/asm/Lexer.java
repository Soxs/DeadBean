package dev.deadbean.asm;

import java.util.ArrayList;
import java.util.List;

/** Splits assembly text into tokens. Newlines matter, because they end instructions. */
final class Lexer {
    enum Kind {
        /** A bare word: mnemonic, keyword, label or name. */
        WORD,
        /** A name in backticks. Never treated as a keyword or primitive type. */
        QUOTED,
        /** A word starting with a dot, such as {@code .line}. */
        DIRECTIVE,
        STRING, CHAR, NUMBER, SYMBOL, NEWLINE, END
    }

    /**
     * @param text  source text; for quoted names, strings and characters, the unescaped value
     * @param value the parsed number for {@link Kind#NUMBER}
     */
    record Token(Kind kind, String text, Object value, int start, int end, int line, int column) {
        boolean is(String symbol) {
            return kind == Kind.SYMBOL && text.equals(symbol);
        }

        boolean word(String word) {
            return kind == Kind.WORD && text.equals(word);
        }

        /** Whether the token can be used as a name. */
        boolean isName() {
            return kind == Kind.WORD || kind == Kind.QUOTED;
        }

        String describe() {
            return switch (kind) {
                case NEWLINE -> "the end of the line";
                case END -> "the end of the text";
                case STRING -> "a string";
                default -> "'" + text + "'";
            };
        }
    }

    static final class LexerException extends RuntimeException {
        final transient Diagnostic diagnostic;

        LexerException(Diagnostic diagnostic) {
            super(diagnostic.toString());
            this.diagnostic = diagnostic;
        }
    }

    private final String text;
    private final List<Token> tokens = new ArrayList<>();
    private int pos;
    private int line = 1;
    private int lineStart;

    private Lexer(String text) {
        this.text = text;
    }

    static List<Token> tokenize(String text) {
        Lexer lexer = new Lexer(text);
        lexer.run();
        return lexer.tokens;
    }

    private char peek(int ahead) {
        return pos + ahead < text.length() ? text.charAt(pos + ahead) : '\0';
    }

    private void add(Kind kind, String value, Object number, int start) {
        tokens.add(new Token(kind, value, number, start, pos, line, start - lineStart + 1));
    }

    private LexerException error(int start, String message, String hint) {
        return new LexerException(new Diagnostic(Diagnostic.Severity.ERROR, line, start - lineStart + 1, Math.max(1, pos - start), message, hint));
    }

    private void run() {
        while (pos < text.length()) {
            char c = text.charAt(pos);
            int start = pos;
            if (c == '\n') {
                pos++;
                add(Kind.NEWLINE, "\n", null, start);
                line++;
                lineStart = pos;
            } else if (Character.isWhitespace(c) || c == '\uFEFF') {
                pos++;
            } else if (c == '/' && peek(1) == '/') {
                while (pos < text.length() && text.charAt(pos) != '\n') {
                    pos++;
                }
            } else if (c == '/' && peek(1) == '*') {
                skipBlockComment(start);
            } else if (c == '"') {
                pos++;
                add(Kind.STRING, quoted('"', start), null, start);
            } else if (c == '`') {
                pos++;
                add(Kind.QUOTED, quoted('`', start), null, start);
            } else if (c == '\'') {
                pos++;
                String value = quoted('\'', start);
                if (value.length() != 1) {
                    throw error(start, "A character constant holds exactly one character", "use double quotes for text");
                }
                add(Kind.CHAR, value, null, start);
            } else if (isDigit(c) || c == '-' && isDigit(peek(1))) {
                number(start);
            } else if (c == '.' && Character.isLetter(peek(1)) && (start == 0 || !isNameEnd(text.charAt(start - 1)))) {
                pos++;
                while (Character.isLetter(peek(0)) || peek(0) == '-') {
                    pos++;
                }
                add(Kind.DIRECTIVE, text.substring(start, pos), null, start);
            } else if (text.startsWith("<init>", pos) || text.startsWith("<clinit>", pos)) {
                pos = text.indexOf('>', pos) + 1;
                add(Kind.WORD, text.substring(start, pos), null, start);
            } else if (Character.isJavaIdentifierStart(text.codePointAt(pos))) {
                word(start);
            } else {
                symbol(start, c);
            }
        }
        add(Kind.NEWLINE, "\n", null, pos);
        add(Kind.END, "", null, pos);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** Whether a dot after this character separates a member name instead of starting a directive. */
    private static boolean isNameEnd(char c) {
        return Character.isJavaIdentifierPart(c) || c == '`' || c == ']' || c == ';' || c == '>' || c == '.';
    }

    private void word(int start) {
        while (pos < text.length()) {
            int c = text.codePointAt(pos);
            boolean hyphen = c == '-' && Character.isJavaIdentifierStart(peek(1));
            if (!hyphen && !Character.isJavaIdentifierPart(c)) {
                break;
            }
            pos += Character.charCount(c);
        }
        add(Kind.WORD, text.substring(start, pos), null, start);
    }

    private void symbol(int start, char c) {
        String two = pos + 2 <= text.length() ? text.substring(pos, pos + 2) : "";
        if (two.equals("->") || two.equals("@~")) {
            pos += 2;
        } else if (text.startsWith("...", pos)) {
            pos += 3;
        } else if (two.equals("..")) {
            pos += 2;
        } else if ("{}()[],;:=./@-<>+".indexOf(c) >= 0) {
            pos++;
        } else {
            pos++;
            throw error(start, "Unexpected character '" + c + "'", "put unusual names in `backticks`");
        }
        add(Kind.SYMBOL, text.substring(start, pos), null, start);
    }

    private void skipBlockComment(int start) {
        int end = text.indexOf("*/", pos + 2);
        if (end < 0) {
            pos = text.length();
            throw error(start, "This comment is never closed", "add */");
        }
        for (; pos < end + 2; pos++) {
            if (text.charAt(pos) == '\n') {
                line++;
                lineStart = pos + 1;
            }
        }
    }

    private String quoted(char quote, int start) {
        StringBuilder value = new StringBuilder();
        while (true) {
            char c = peek(0);
            if (pos >= text.length() || c == '\n') {
                throw error(start, "This " + (quote == '`' ? "name" : "text") + " is never closed", "add " + quote);
            }
            pos++;
            if (c == quote) {
                return value.toString();
            }
            if (c != '\\') {
                value.append(c);
                continue;
            }
            char escape = peek(0);
            pos++;
            switch (escape) {
                case 'n' -> value.append('\n');
                case 'r' -> value.append('\r');
                case 't' -> value.append('\t');
                case 'b' -> value.append('\b');
                case 'f' -> value.append('\f');
                case 's' -> value.append(' ');
                case '0', '1', '2', '3', '4', '5', '6', '7' -> {
                    int code = escape - '0';
                    for (int i = 0; i < 2 && peek(0) >= '0' && peek(0) <= '7' && code * 8 + peek(0) - '0' < 256; i++) {
                        code = code * 8 + peek(0) - '0';
                        pos++;
                    }
                    value.append((char) code);
                }
                case 'u' -> {
                    while (peek(0) == 'u') {
                        pos++;
                    }
                    if (pos + 4 > text.length() || !text.substring(pos, pos + 4).matches("[0-9a-fA-F]{4}")) {
                        throw error(start, "\\u needs four hexadecimal digits", null);
                    }
                    value.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                    pos += 4;
                }
                case '\\', '"', '\'', '`' -> value.append(escape);
                default -> throw error(start, "Unknown escape \\" + escape, "write \\\\ for a backslash");
            }
        }
    }

    private void number(int start) {
        if (peek(0) == '-') {
            pos++;
        }
        boolean hex = peek(0) == '0' && (peek(1) == 'x' || peek(1) == 'X');
        if (hex) {
            pos += 2;
            while (Character.digit(peek(0), 16) >= 0 || peek(0) == '_') {
                pos++;
            }
        } else {
            digits();
            if (peek(0) == '.' && isDigit(peek(1))) {
                pos++;
                digits();
            }
            if (peek(0) == 'e' || peek(0) == 'E') {
                pos++;
                if (peek(0) == '+' || peek(0) == '-') {
                    pos++;
                }
                digits();
            }
        }
        String digits = text.substring(start, pos).replace("_", "");
        char suffix = Character.toLowerCase(peek(0));
        try {
            Object value;
            if (suffix == 'l') {
                pos++;
                value = hex ? hexLong(digits) : Long.valueOf(digits);
            } else if (!hex && suffix == 'f') {
                pos++;
                value = Float.valueOf(digits);
            } else if (!hex && (suffix == 'd' || digits.indexOf('.') >= 0 || digits.indexOf('e') >= 0 || digits.indexOf('E') >= 0)) {
                if (suffix == 'd') {
                    pos++;
                }
                value = Double.valueOf(digits);
            } else {
                value = hex ? Integer.valueOf(hexInt(digits)) : Integer.valueOf(digits);
            }
            if (Character.isJavaIdentifierPart(peek(0))) {
                word(pos);
                throw error(start, "'" + text.substring(start, pos) + "' is not a number", "names that start with a digit go in `backticks`");
            }
            add(Kind.NUMBER, text.substring(start, pos), value, start);
        } catch (NumberFormatException e) {
            throw error(start, digits + " does not fit in an int", "add L for a long");
        }
    }

    private void digits() {
        while (isDigit(peek(0)) || peek(0) == '_') {
            pos++;
        }
    }

    private static int hexInt(String digits) {
        boolean negative = digits.startsWith("-");
        int value = Integer.parseUnsignedInt(digits.substring(negative ? 3 : 2), 16);
        return negative ? -value : value;
    }

    private static Long hexLong(String digits) {
        boolean negative = digits.startsWith("-");
        long value = Long.parseUnsignedLong(digits.substring(negative ? 3 : 2), 16);
        return negative ? -value : value;
    }
}
