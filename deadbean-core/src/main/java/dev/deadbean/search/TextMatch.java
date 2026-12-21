package dev.deadbean.search;

import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import dev.deadbean.util.Names;

/** How to compare text. */
public enum TextMatch {
    CONTAINS, EXACT, REGEX, GLOB;

    /**
     * @throws IllegalArgumentException with a readable explanation when a regular expression is malformed
     */
    public Predicate<String> compile(String pattern, boolean caseSensitive) {
        switch (this) {
            case EXACT:
                return caseSensitive ? pattern::equals : pattern::equalsIgnoreCase;
            case REGEX:
                try {
                    return Pattern.compile(pattern, caseSensitive ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).asPredicate();
                } catch (PatternSyntaxException e) {
                    throw new IllegalArgumentException("Bad regular expression: " + e.getDescription() + " near position " + Math.max(0, e.getIndex()), e);
                }
            case GLOB:
                return Names.glob(pattern).asMatchPredicate();
            default:
                if (caseSensitive) {
                    return text -> text.contains(pattern);
                }
                String lower = pattern.toLowerCase(Locale.ROOT);
                return text -> text.toLowerCase(Locale.ROOT).contains(lower);
        }
    }

    public static TextMatch parse(String name) {
        for (TextMatch match : values()) {
            if (match.name().equalsIgnoreCase(name)) {
                return match;
            }
        }
        throw new IllegalArgumentException("Unknown match mode '" + name + "'; use contains, exact, regex or glob");
    }
}
