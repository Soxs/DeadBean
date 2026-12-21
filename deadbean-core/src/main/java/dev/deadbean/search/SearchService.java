package dev.deadbean.search;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.deadbean.analysis.ClassFacts;
import dev.deadbean.analysis.ClassFacts.Body;
import dev.deadbean.analysis.ClassFacts.Fact;
import dev.deadbean.analysis.ClassFacts.Kind;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Hierarchy;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;

/** Finds things in a workspace. Every method scans in parallel and returns results in class order. */
public final class SearchService {
    /**
     * Where to look.
     *
     * @param packages     only classes whose name matches this glob or starts with this package; null for all
     * @param withEmbedded also look in archives inside the opened file
     */
    public record Scope(String packages, boolean withEmbedded) {
        public static final Scope ALL = new Scope(null, true);

        public List<ClassEntry> classes(Workspace workspace) {
            List<ClassEntry> classes = workspace.classes(withEmbedded).stream().sorted(Comparator.comparing(ClassEntry::name)).toList();
            if (packages == null || packages.isBlank()) {
                return classes;
            }
            Predicate<String> filter = nameFilter(packages);
            return classes.stream().filter(entry -> filter.test(entry.name())).toList();
        }
    }

    /** At most {@code limit} hits, and how many there were in all. */
    public record Results(List<Hit> hits, int total) {
        public boolean truncated() {
            return total > hits.size();
        }
    }

    private static final Pattern NUMBER_RANGE = Pattern.compile("(-?[\\w.]+?)\\s*\\.\\.\\s*(-?[\\w.]+)");

    private SearchService() {
    }

    /** Matches a package, a class, or a glob over names. Accepts dots and slashes. */
    public static Predicate<String> nameFilter(String text) {
        String pattern = text.strip().replace('.', '/');
        if (pattern.indexOf('*') >= 0 || pattern.indexOf('?') >= 0) {
            return Names.glob(pattern).asMatchPredicate();
        }
        String prefix = pattern.endsWith("/") ? pattern : pattern + "/";
        return name -> name.startsWith(prefix) || name.equals(pattern) || name.startsWith(pattern + "$");
    }

    /**
     * Matches numbers written as {@code 42}, {@code 0xFF}, {@code 3.14} or a range such as {@code 1000..2000}.
     *
     * @throws IllegalArgumentException when the text is none of these
     */
    public static Predicate<Number> numberFilter(String text) {
        Matcher range = NUMBER_RANGE.matcher(text.strip());
        if (range.matches()) {
            double from = number(range.group(1));
            double to = number(range.group(2));
            return number -> number.doubleValue() >= from && number.doubleValue() <= to;
        }
        double wanted = number(text.strip());
        // 0xFFFFFFFF also means -1.
        return number -> number.doubleValue() == wanted || number instanceof Integer value && wanted == (value & 0xFFFFFFFFL);
    }

    private static double number(String text) {
        String plain = text.replace("_", "").toLowerCase(Locale.ROOT);
        try {
            return plain.matches("-?0x[0-9a-f]+l?") ? Long.decode(plain.replaceFirst("l$", "")) : Double.parseDouble(plain.replaceFirst("[lfd]$", ""));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + text + "' is not a number. Write 42, 0xFF or a range such as 1000..2000");
        }
    }

    private static Results facts(Workspace workspace, Scope scope, int limit, Work work, BiFunction<ClassFacts, Body, Predicate<Fact>> filter) {
        AtomicInteger total = new AtomicInteger();
        List<List<Hit>> found = Parallel.map(scope.classes(workspace), work, "Searching", entry -> {
            ClassFacts facts = ClassFacts.of(entry);
            List<Hit> hits = new ArrayList<>();
            for (Body body : facts.bodies()) {
                Predicate<Fact> wanted = filter.apply(facts, body);
                if (wanted == null) {
                    continue;
                }
                for (Fact fact : body.facts()) {
                    if (wanted.test(fact)) {
                        total.incrementAndGet();
                        if (hits.size() < limit) {
                            hits.add(hit(entry.name(), body, fact));
                        }
                    }
                }
            }
            return hits.isEmpty() ? null : hits;
        });
        return new Results(found.stream().flatMap(List::stream).limit(limit).toList(), total.get());
    }

    private static Hit hit(String className, Body body, Fact fact) {
        return new Hit(className, body.member() == null ? null : body.member().id(), fact.instruction(), fact.line(),
                fact.kind().name().toLowerCase().replace('_', ' '), describe(fact));
    }

    /** The fact in the notation the assembler uses. */
    public static String describe(Fact fact) {
        return switch (fact.kind()) {
            case STRING -> '"' + escape((String) fact.value()) + '"';
            case NUMBER -> fact.value() instanceof Long ? fact.value() + "L" : String.valueOf(fact.value());
            case CALL, HANDLE, READ, WRITE -> fact.desc() == null ? Names.dotted(fact.owner()) + "." + fact.name()
                    : fact.desc().startsWith("(") ? Disassembler.method(fact.owner(), fact.name(), fact.desc())
                    : Disassembler.field(fact.owner(), fact.name(), fact.desc());
            default -> Names.dotted(fact.owner());
        };
    }

    private static String escape(String text) {
        String shown = text.length() > 300 ? text.substring(0, 300) + "…" : text;
        StringBuilder escaped = new StringBuilder(shown.length());
        for (char c : shown.toCharArray()) {
            switch (c) {
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                case '"' -> escaped.append("\\\"");
                default -> {
                    if (Character.isISOControl(c) || Character.isSurrogate(c) || !Character.isDefined(c)) {
                        escaped.append(String.format("\\u%04X", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.toString();
    }

    /** String constants, including the fixed parts of concatenations and annotation values. */
    public static Results strings(Workspace workspace, Predicate<String> match, Scope scope, int limit, Work work) {
        return facts(workspace, scope, limit, work, (facts, body) -> fact -> fact.kind() == Kind.STRING && match.test((String) fact.value()));
    }

    /** Numeric constants of any width. */
    public static Results numbers(Workspace workspace, Predicate<Number> match, Scope scope, int limit, Work work) {
        return facts(workspace, scope, limit, work, (facts, body) -> fact -> fact.kind() == Kind.NUMBER && match.test((Number) fact.value()));
    }

    /** Calls and field accesses whose {@code owner.name} matches, with dots in the owner. */
    public static Results references(Workspace workspace, Predicate<String> match, Scope scope, int limit, Work work) {
        return facts(workspace, scope, limit, work, (facts, body) -> fact -> fact.name() != null && fact.owner() != null
                && match.test(Names.dotted(fact.owner()) + "." + fact.name()));
    }

    /** Classes, methods and fields whose name matches. */
    public static Results declarations(Workspace workspace, Predicate<String> match, Scope scope, int limit, Work work) {
        List<Hit> hits = new ArrayList<>();
        int total = 0;
        for (ClassEntry entry : scope.classes(workspace)) {
            work.check();
            List<Hit> here = new ArrayList<>();
            if (match.test(Names.dotted(entry.name())) || match.test(Names.simple(entry.name()))) {
                here.add(new Hit(entry.name(), null, -1, -1, entry.info().kind(), Names.dotted(entry.name())));
            }
            for (MemberInfo field : entry.info().fields()) {
                if (match.test(field.name())) {
                    here.add(new Hit(entry.name(), field.id(), -1, -1, "field", Disassembler.field(entry.name(), field.name(), field.desc())));
                }
            }
            for (MemberInfo method : entry.info().methods()) {
                if (match.test(method.name())) {
                    here.add(new Hit(entry.name(), method.id(), -1, -1, "method", Disassembler.method(entry.name(), method.name(), method.desc())));
                }
            }
            total += here.size();
            for (Hit hit : here) {
                if (hits.size() < limit) {
                    hits.add(hit);
                }
            }
        }
        return new Results(hits, total);
    }

    /** Lines in text files that match. */
    public static Results files(Workspace workspace, Predicate<String> match, boolean withEmbedded, int limit, Work work) {
        List<Hit> hits = new ArrayList<>();
        int total = 0;
        for (Container container : withEmbedded ? workspace.editable() : List.of(workspace.primary())) {
            for (FileEntry file : container.files()) {
                work.check();
                String text = file.text();
                if (text == null) {
                    continue;
                }
                int number = 0;
                for (String line : text.split("\n", -1)) {
                    number++;
                    if (match.test(line)) {
                        total++;
                        if (hits.size() < limit) {
                            String shown = line.strip();
                            hits.add(new Hit(container.role() == Container.Role.EMBEDDED ? container.id() + "!/" + file.path() : file.path(),
                                    null, -1, number, "text", shown.length() > 300 ? shown.substring(0, 300) + "…" : shown));
                        }
                    }
                }
            }
        }
        return new Results(hits, total);
    }

    /** Everything that uses a class: calls into it, mentions of its type, and classes built on it. */
    public static Results usagesOfClass(Workspace workspace, String className, Scope scope, int limit, Work work) {
        return facts(workspace, scope, limit, work, (facts, body) -> facts.entry().name().equals(className) ? null : fact -> className.equals(fact.owner()));
    }

    /**
     * Everything that uses a method or field. References through subclasses count, because that is how
     * compilers write calls to inherited members.
     *
     * @param desc null to include every overload
     */
    public static Results usagesOfMember(Workspace workspace, String owner, String name, String desc, Scope scope, int limit, Work work) {
        Hierarchy hierarchy = workspace.hierarchy();
        Map<String, Boolean> resolved = new ConcurrentHashMap<>();
        Set<String> below = hierarchy.descendants(owner);
        return facts(workspace, scope, limit, work, (facts, body) -> fact -> {
            if (!name.equals(fact.name()) || fact.owner() == null || desc != null && !desc.equals(fact.desc())) {
                return false;
            }
            if (fact.owner().equals(owner)) {
                return true;
            }
            if (!below.contains(fact.owner())) {
                return false;
            }
            return resolved.computeIfAbsent(fact.owner() + ' ' + fact.desc(), key -> {
                Hierarchy.Declaration declaration = fact.desc().startsWith("(") ? hierarchy.findMethod(fact.owner(), name, fact.desc())
                        : hierarchy.findField(fact.owner(), name, fact.desc());
                return declaration != null && declaration.owner().name().equals(owner);
            });
        });
    }
}
