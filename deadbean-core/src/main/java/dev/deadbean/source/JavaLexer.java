package dev.deadbean.source;

import java.util.ArrayList;
import java.util.List;

/** A forgiving Java tokenizer. Good enough to find names and braces in decompiler output, broken or not. */
public final class JavaLexer {
    public enum Kind { WORD, NUMBER, TEXT, COMMENT, SYMBOL }

    public record Token(Kind kind, int start, int end, String text) {
        public boolean is(String expected) {
            return text.equals(expected) && kind != Kind.COMMENT && kind != Kind.TEXT;
        }
    }

    private JavaLexer() {
    }

    /** All tokens in order, without whitespace. Never fails; unknown characters become symbols. */
    public static List<Token> tokenize(String source) {
        List<Token> tokens = new ArrayList<>(source.length() / 5);
        int length = source.length();
        int pos = 0;
        while (pos < length) {
            char c = source.charAt(pos);
            int start = pos;
            Kind kind;
            if (Character.isWhitespace(c)) {
                pos++;
                continue;
            }
            if (c == '/' && pos + 1 < length && source.charAt(pos + 1) == '/') {
                int end = source.indexOf('\n', pos);
                pos = end < 0 ? length : end;
                kind = Kind.COMMENT;
            } else if (c == '/' && pos + 1 < length && source.charAt(pos + 1) == '*') {
                int end = source.indexOf("*/", pos + 2);
                pos = end < 0 ? length : end + 2;
                kind = Kind.COMMENT;
            } else if (source.startsWith("\"\"\"", pos)) {
                int end = pos + 3;
                while (end < length && !source.startsWith("\"\"\"", end)) {
                    end += source.charAt(end) == '\\' ? 2 : 1;
                }
                pos = Math.min(length, end + 3);
                kind = Kind.TEXT;
            } else if (c == '"' || c == '\'') {
                pos++;
                while (pos < length && source.charAt(pos) != c && source.charAt(pos) != '\n') {
                    pos += source.charAt(pos) == '\\' ? 2 : 1;
                }
                pos = Math.min(length, pos + 1);
                kind = Kind.TEXT;
            } else if (Character.isJavaIdentifierStart(source.codePointAt(pos))) {
                while (pos < length && Character.isJavaIdentifierPart(source.codePointAt(pos))) {
                    pos += Character.charCount(source.codePointAt(pos));
                }
                kind = Kind.WORD;
            } else if (c >= '0' && c <= '9') {
                while (pos < length && (Character.isJavaIdentifierPart(source.charAt(pos)) || source.charAt(pos) == '.')) {
                    pos++;
                }
                kind = Kind.NUMBER;
            } else {
                pos += source.startsWith("->", pos) || source.startsWith("::", pos) ? 2 : 1;
                kind = Kind.SYMBOL;
            }
            tokens.add(new Token(kind, start, pos, source.substring(start, pos)));
        }
        return tokens;
    }
}
