package dev.deadbean.ui;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.swing.text.Segment;

import org.fife.ui.rsyntaxtextarea.AbstractTokenMaker;
import org.fife.ui.rsyntaxtextarea.AbstractTokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.TokenMap;
import org.objectweb.asm.util.Printer;

/** Colours for DeadBean's assembly language. */
public final class AssemblyTokens extends AbstractTokenMaker {
    static final String STYLE = "text/deadbean-assembly";

    static final Set<String> INSTRUCTIONS = Stream.concat(Stream.of(Printer.OPCODES).filter(name -> !name.isEmpty()).map(name -> name.toLowerCase(Locale.ROOT)),
            Stream.of("push", "goto_w", "jsr_w", "ldc_w", "ldc2_w")).collect(Collectors.toUnmodifiableSet());
    private static final Set<String> KEYWORDS = Set.of("public", "private", "protected", "static", "final", "abstract", "synchronized", "volatile", "transient", "native", "strictfp",
            "synthetic", "bridge", "varargs", "mandated", "deprecated", "enum", "interface", "record", "class", "module", "open", "extends", "implements", "permits", "throws", "default", "case",
            "any", "none", "in", "as", "bootstrap", "handle", "type", "methodtype", "dynamic", "true", "false", "null", "this");
    private static final Set<String> PRIMITIVES = Set.of("int", "long", "float", "double", "boolean", "byte", "char", "short", "void");

    /** Makes the style known to the editor component. */
    static void register() {
        ((AbstractTokenMakerFactory) TokenMakerFactory.getDefaultInstance()).putMapping(STYLE, AssemblyTokens.class.getName(), AssemblyTokens.class.getClassLoader());
    }

    @Override
    public TokenMap getWordsToHighlight() {
        // Words are looked up directly.
        return new TokenMap();
    }

    @Override
    public String[] getLineCommentStartAndEnd(int languageIndex) {
        return new String[] {"//", null};
    }

    private static boolean isWord(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '<' || c == '>' || c > 0x7F;
    }

    @Override
    public Token getTokenList(Segment text, int initialTokenType, int startOffset) {
        resetTokenList();
        char[] array = text.array;
        int from = text.offset;
        int end = from + text.count;
        int shift = startOffset - from;
        int at = from;
        boolean first = true;
        while (at < end) {
            char c = array[at];
            int start = at;
            int kind;
            if (Character.isWhitespace(c)) {
                while (at < end && Character.isWhitespace(array[at])) {
                    at++;
                }
                addToken(text, start, at - 1, Token.WHITESPACE, start + shift);
                continue;
            }
            if (c == '/' && at + 1 < end && array[at + 1] == '/') {
                at = end;
                kind = Token.COMMENT_EOL;
            } else if (c == '"' || c == '\'' || c == '`') {
                at++;
                while (at < end && array[at] != c) {
                    at += array[at] == '\\' ? 2 : 1;
                }
                at = Math.min(end, at + 1);
                kind = c == '`' ? Token.IDENTIFIER : Token.LITERAL_STRING_DOUBLE_QUOTE;
            } else if (c == '@') {
                at++;
                while (at < end && (isWord(array[at]) || array[at] == '.' || array[at] == '/' || array[at] == '~') && !isComment(array, at, end)) {
                    at++;
                }
                kind = Token.ANNOTATION;
            } else if (Character.isDigit(c) || c == '-' && at + 1 < end && Character.isDigit(array[at + 1])) {
                at++;
                while (at < end && (Character.isLetterOrDigit(array[at]) || array[at] == '_' || array[at] == '.' && at + 1 < end && Character.isDigit(array[at + 1])
                        || (array[at] == '-' || array[at] == '+') && (array[at - 1] == 'e' || array[at - 1] == 'E'))) {
                    at++;
                }
                kind = Token.LITERAL_NUMBER_DECIMAL_INT;
            } else if (c == '.' && first && at + 1 < end && Character.isLetter(array[at + 1])) {
                at++;
                while (at < end && (Character.isLetter(array[at]) || array[at] == '-')) {
                    at++;
                }
                kind = Token.PREPROCESSOR;
            } else if (isWord(c) && !(c == '>' || c == '<' && (at + 1 >= end || !Character.isLetter(array[at + 1])))) {
                while (at < end && isWord(array[at])) {
                    at++;
                }
                kind = word(array, from, start, at, end, first);
            } else {
                at++;
                kind = Token.SEPARATOR;
            }
            addToken(text, start, at - 1, kind, start + shift);
            first = false;
        }
        addNullToken();
        return firstToken;
    }

    private static boolean isComment(char[] array, int at, int end) {
        return array[at] == '/' && at + 1 < end && array[at + 1] == '/';
    }

    private static int word(char[] array, int lineStart, int start, int at, int end, boolean first) {
        String word = new String(array, start, at - start);
        char before = start > lineStart ? array[start - 1] : ' ';
        char after = at < end ? array[at] : ' ';
        if (first && after == ':') {
            return Token.PREPROCESSOR;
        }
        if (before == '.' || before == '/') {
            return after == '(' ? Token.FUNCTION : after == '.' || after == '/' ? Token.DATA_TYPE : isUpper(word) && after != ' ' ? Token.DATA_TYPE : member(array, at, end) ? Token.VARIABLE : Token.DATA_TYPE;
        }
        if (after == '.' || after == '/' && !isComment(array, at, end)) {
            return Token.DATA_TYPE;
        }
        if (first && INSTRUCTIONS.contains(word) || INSTRUCTIONS.contains(word) && previousWord(array, lineStart, start).equals("handle")) {
            return Token.RESERVED_WORD;
        }
        if (PRIMITIVES.contains(word)) {
            return Token.DATA_TYPE;
        }
        if (after == '(') {
            return Token.FUNCTION;
        }
        return KEYWORDS.contains(word) ? Token.LITERAL_BOOLEAN : Token.IDENTIFIER;
    }

    private static boolean isUpper(String word) {
        return Character.isUpperCase(word.charAt(0));
    }

    /** Whether the name is followed by a colon and a type, as fields are. */
    private static boolean member(char[] array, int at, int end) {
        int next = at;
        while (next < end && array[next] == ' ') {
            next++;
        }
        return next < end && array[next] == ':';
    }

    private static String previousWord(char[] array, int lineStart, int start) {
        int end = start;
        while (end > lineStart && array[end - 1] == ' ') {
            end--;
        }
        int from = end;
        while (from > lineStart && Character.isLetter(array[from - 1])) {
            from--;
        }
        return new String(array, from, end - from);
    }
}
