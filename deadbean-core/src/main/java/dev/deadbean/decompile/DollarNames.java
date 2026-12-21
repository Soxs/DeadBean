package dev.deadbean.decompile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;

/**
 * Vineflower takes every {@code $} in a class name for the border of a nested class, and so prints a class that is
 * really called {@code $Gson$Types} as {@code Types}, imported from {@code .Gson}. This puts the real names back.
 */
final class DollarNames {
    private record Change(int start, int end, String text) {
    }

    private final Decompiler.ClassSource classes;
    private final Map<String, String> misprinted = new HashMap<>();

    private DollarNames(Decompiler.ClassSource classes) {
        this.classes = classes;
    }

    /** @param symbols must match the text; without symbols nothing can be corrected */
    static Decompiler.Output correct(String text, List<Symbol> symbols, Decompiler.ClassSource classes) {
        DollarNames names = new DollarNames(classes);
        List<Change> changes = new ArrayList<>();
        for (Symbol symbol : symbols) {
            String type = symbol.kind() == Symbol.Kind.CLASS ? names.misprinted.computeIfAbsent(symbol.owner(), names::outermostIfMisprinted) : "";
            if (!type.isEmpty()) {
                String printed = Names.simple(type).substring(Names.simple(type).lastIndexOf('$') + 1);
                boolean fits = text.startsWith(printed, symbol.start()) && (symbol.end() == symbol.start() + printed.length()
                        || text.startsWith(".", symbol.start() + printed.length()));
                if (fits) {
                    changes.add(new Change(symbol.start(), symbol.start() + printed.length(), Names.simple(type)));
                }
            }
        }
        names.misprinted.values().stream().filter(type -> !type.isEmpty()).distinct().forEach(type -> {
            String wrong = Names.dotted(type).replace('$', '.');
            for (int at = text.indexOf(wrong); at >= 0; at = text.indexOf(wrong, at + 1)) {
                int end = at + wrong.length();
                boolean alone = (end == text.length() || !Character.isJavaIdentifierPart(text.charAt(end)))
                        && (at == 0 || !Character.isJavaIdentifierPart(text.charAt(at - 1)) && text.charAt(at - 1) != '.');
                if (alone) {
                    int from = at;
                    changes.removeIf(change -> change.start() >= from && change.end() <= end);
                    changes.add(new Change(at, end, Names.dotted(type)));
                }
            }
        });
        return changes.isEmpty() ? new Decompiler.Output(text, symbols) : apply(text, symbols, changes);
    }

    /** The class around everything, if its own name contains a dollar sign; otherwise an empty text. */
    private String outermostIfMisprinted(String type) {
        String current = type;
        for (int depth = 0; depth < 50; depth++) {
            ClassEntry entry = classes.entry(current);
            String outer = entry == null ? null : entry.info().outer();
            if (outer == null) {
                String simple = Names.simple(current);
                // For a class that is not there, only names that cannot come from nesting are certain.
                boolean wrong = simple.indexOf('$') >= 0 && (entry != null || simple.startsWith("$") || simple.endsWith("$") || simple.contains("$$"));
                return wrong && !simple.endsWith("$") ? current : "";
            }
            current = outer;
        }
        return "";
    }

    private static Decompiler.Output apply(String text, List<Symbol> symbols, List<Change> changes) {
        changes.sort(Comparator.comparingInt(Change::start));
        StringBuilder result = new StringBuilder();
        int from = 0;
        for (Change change : changes) {
            result.append(text, from, change.start()).append(change.text());
            from = change.end();
        }
        result.append(text, from, text.length());
        List<Symbol> moved = symbols.stream().map(symbol -> new Symbol(move(symbol.start(), changes, false), move(symbol.end(), changes, true),
                symbol.kind(), symbol.declaration(), symbol.owner(), symbol.name(), symbol.desc())).toList();
        return new Decompiler.Output(result.toString(), moved);
    }

    /** Where a position ends up. Inside a changed part, that is its beginning or its end. */
    private static int move(int position, List<Change> changes, boolean isEnd) {
        int shift = 0;
        for (Change change : changes) {
            if (change.start() >= position) {
                break;
            }
            int grown = change.text().length() - (change.end() - change.start());
            if (change.end() > position) {
                return change.start() + shift + (isEnd ? change.text().length() : 0);
            }
            shift += grown;
        }
        return position + shift;
    }
}
