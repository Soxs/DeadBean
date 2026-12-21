package dev.deadbean.util;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Helpers for class names, patterns and suggestions. */
public final class Names {
    private static final Set<String> KEYWORDS = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
            "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null", "_");

    private Names() {
    }

    /** {@code java/lang/String} to {@code java.lang.String}. */
    public static String dotted(String internalName) {
        return internalName.replace('/', '.');
    }

    /** Accepts {@code a.b.C}, {@code a/b/C}, {@code La/b/C;} and {@code a/b/C.class}; returns {@code a/b/C}. */
    public static String internal(String name) {
        String value = name.strip();
        if (value.endsWith(".class")) {
            value = value.substring(0, value.length() - 6);
        }
        if (value.length() > 2 && value.charAt(0) == 'L' && value.endsWith(";")) {
            value = value.substring(1, value.length() - 1);
        }
        return value.replace('.', '/');
    }

    /** The part after the last package separator. */
    public static String simple(String internalName) {
        return internalName.substring(internalName.lastIndexOf('/') + 1);
    }

    /** The package in internal form, or an empty string. */
    public static String packageOf(String internalName) {
        int slash = internalName.lastIndexOf('/');
        return slash < 0 ? "" : internalName.substring(0, slash);
    }

    public static boolean isKeyword(String word) {
        return KEYWORDS.contains(word);
    }

    /** Whether the word can be written as an identifier in Java source. */
    public static boolean isJavaIdentifier(String word) {
        if (word.isEmpty() || isKeyword(word) || !Character.isJavaIdentifierStart(word.codePointAt(0))) {
            return false;
        }
        return word.codePoints().allMatch(c -> Character.isJavaIdentifierPart(c) && !Character.isIdentifierIgnorable(c));
    }

    /** Whether every package and class segment is a usable Java identifier. */
    public static boolean isJavaClassName(String internalName) {
        for (String part : internalName.split("/", -1)) {
            if (!isJavaIdentifier(part)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Turns a glob into a pattern: {@code *} matches within a package segment, {@code **} across segments and
     * {@code ?} one character. Dots and slashes are interchangeable.
     */
    public static Pattern glob(String glob) {
        StringBuilder regex = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                    regex.append(".*");
                    i++;
                } else {
                    regex.append("[^/.]*");
                }
            } else if (c == '?') {
                regex.append("[^/.]");
            } else if (c == '/' || c == '.') {
                regex.append("[/.]");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE);
    }

    /** The candidate most like {@code word}, or null when nothing is close enough to suggest. */
    public static String closest(String word, Collection<String> candidates) {
        String best = null;
        int bestDistance = Math.max(2, word.length() / 3) + 1;
        String lower = word.toLowerCase();
        for (String candidate : candidates) {
            if (Math.abs(candidate.length() - word.length()) >= bestDistance) {
                continue;
            }
            int distance = distance(lower, candidate.toLowerCase(), bestDistance);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return best;
    }

    private static int distance(String a, String b, int limit) {
        int[] previous = new int[b.length() + 1];
        int[] current = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i;
            int rowMin = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
                rowMin = Math.min(rowMin, current[j]);
            }
            if (rowMin >= limit) {
                return limit;
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length()];
    }

    /** Joins at most {@code limit} items and says how many were left out. */
    public static String preview(List<String> items, int limit) {
        if (items.size() <= limit) {
            return String.join(", ", items);
        }
        return String.join(", ", items.subList(0, limit)) + " and " + (items.size() - limit) + " more";
    }
}
