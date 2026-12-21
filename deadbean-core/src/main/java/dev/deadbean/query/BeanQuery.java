package dev.deadbean.query;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoublePredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

import dev.deadbean.analysis.ClassFacts;
import dev.deadbean.analysis.ClassFacts.Body;
import dev.deadbean.analysis.ClassFacts.Fact;
import dev.deadbean.analysis.ClassFacts.Kind;
import dev.deadbean.asm.Disassembler;
import dev.deadbean.bytecode.ClassNodes;
import dev.deadbean.search.Hit;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassInfo;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.util.Printer;

/**
 * BeanQL, a small language for questions about code.
 *
 * <pre>{@code
 * methods where calls ~ "Runtime\.exec" and strings has "cmd"
 * classes where extends = "java.lang.ClassLoader" and not is abstract
 * methods where size > 300 and sequence("ldc *", "..", "invokestatic *.decrypt*") limit 20
 * }</pre>
 *
 * The full reference is in docs/query-language.md.
 */
public final class BeanQuery {
    private enum Target { CLASSES, METHODS, FIELDS }

    /** What a condition is tested on: a class, or one of its members. */
    private record Subject(Workspace workspace, ClassFacts facts, Body body, NodeCache nodes) {
        MemberInfo member() {
            return body == null ? null : body.member();
        }

        Stream<Fact> all() {
            return body != null ? body.facts().stream() : facts.bodies().stream().flatMap(b -> b.facts().stream());
        }
    }

    /** Parses a class into a tree at most once, and only for conditions that need one. */
    private static final class NodeCache {
        private final ClassFacts facts;
        private ClassNode node;

        NodeCache(ClassFacts facts) {
            this.facts = facts;
        }

        ClassNode get() {
            if (node == null) {
                node = facts.entry().node();
            }
            return node;
        }
    }

    /** Tests a subject, and may add the facts that made it match. */
    private interface Condition {
        boolean test(Subject subject, List<Fact> evidence);
    }

    private static final Map<String, Integer> FLAGS = Map.ofEntries(
            Map.entry("public", Opcodes.ACC_PUBLIC), Map.entry("private", Opcodes.ACC_PRIVATE), Map.entry("protected", Opcodes.ACC_PROTECTED),
            Map.entry("static", Opcodes.ACC_STATIC), Map.entry("final", Opcodes.ACC_FINAL), Map.entry("abstract", Opcodes.ACC_ABSTRACT),
            Map.entry("synthetic", Opcodes.ACC_SYNTHETIC), Map.entry("native", Opcodes.ACC_NATIVE), Map.entry("synchronized", Opcodes.ACC_SYNCHRONIZED),
            Map.entry("bridge", Opcodes.ACC_BRIDGE), Map.entry("varargs", Opcodes.ACC_VARARGS), Map.entry("volatile", Opcodes.ACC_VOLATILE),
            Map.entry("transient", Opcodes.ACC_TRANSIENT), Map.entry("interface", Opcodes.ACC_INTERFACE), Map.entry("enum", Opcodes.ACC_ENUM),
            Map.entry("annotation", Opcodes.ACC_ANNOTATION), Map.entry("record", 0), Map.entry("nested", 0));

    /** Facts by the property that asks for them. */
    private static final Map<String, List<Kind>> FACTS = Map.ofEntries(
            Map.entry("calls", List.of(Kind.CALL, Kind.HANDLE)), Map.entry("reads", List.of(Kind.READ)), Map.entry("writes", List.of(Kind.WRITE)),
            Map.entry("news", List.of(Kind.NEW)), Map.entry("casts", List.of(Kind.CAST)), Map.entry("instanceof", List.of(Kind.INSTANCEOF)),
            Map.entry("catches", List.of(Kind.CATCH)), Map.entry("throws", List.of(Kind.THROWS)), Map.entry("annotations", List.of(Kind.ANNOTATION)),
            Map.entry("strings", List.of(Kind.STRING)),
            Map.entry("uses", List.of(Kind.CALL, Kind.HANDLE, Kind.READ, Kind.WRITE, Kind.NEW, Kind.CAST, Kind.INSTANCEOF, Kind.CATCH,
                    Kind.CLASS_CONSTANT, Kind.EXTENDS, Kind.IMPLEMENTS, Kind.SIGNATURE, Kind.THROWS, Kind.ANNOTATION)));

    private static final Map<String, Function<Subject, Stream<String>>> TEXT = Map.ofEntries(
            Map.entry("name", s -> s.member() != null ? Stream.of(s.member().name()) : Stream.of(Names.dotted(s.facts().info().name()))),
            Map.entry("class", s -> Stream.of(Names.dotted(s.facts().info().name()))),
            Map.entry("package", s -> Stream.of(Names.dotted(Names.packageOf(s.facts().info().name())))),
            Map.entry("super", s -> Stream.ofNullable(s.facts().info().superName()).map(Names::dotted)),
            Map.entry("interfaces", s -> s.facts().info().interfaces().stream().map(Names::dotted)),
            Map.entry("extends", s -> s.workspace().hierarchy().ancestors(s.facts().info().name()).stream().map(Names::dotted)),
            Map.entry("source", s -> Stream.ofNullable(s.facts().info().sourceFile())),
            Map.entry("signature", s -> Stream.ofNullable(s.member() != null ? s.member().signature() : s.facts().info().signature())),
            Map.entry("desc", s -> Stream.ofNullable(s.member()).map(MemberInfo::desc)),
            Map.entry("type", s -> Stream.ofNullable(s.member()).filter(m -> !m.method()).map(m -> Type.getType(m.desc()).getClassName())),
            Map.entry("returns", s -> Stream.ofNullable(s.member()).filter(MemberInfo::method).map(m -> Type.getReturnType(m.desc()).getClassName())),
            Map.entry("params", s -> Stream.ofNullable(s.member()).filter(MemberInfo::method).flatMap(m -> Stream.of(Type.getArgumentTypes(m.desc())).map(Type::getClassName))),
            Map.entry("opcodes", s -> s.body() == null ? Stream.empty() : Arrays.stream(s.body().opcodes()).distinct().mapToObj(o -> Printer.OPCODES[o].toLowerCase())));

    private static final Map<String, ToDoubleFunction<Subject>> COUNTS = Map.of(
            "size", s -> s.body() != null ? s.body().instructions() : s.facts().entry().bytes().length,
            "complexity", s -> s.body() != null ? s.body().complexity() : s.facts().bodies().stream().mapToInt(Body::complexity).sum(),
            "version", s -> s.facts().info().major(),
            "methods", s -> s.facts().info().methods().size(),
            "fields", s -> s.facts().info().fields().size(),
            "arity", s -> s.member() == null || !s.member().method() ? -1 : Type.getArgumentTypes(s.member().desc()).length);

    private static final Pattern TOKEN = Pattern.compile("\\s*(?:(\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*')|(-?(?:0x[0-9a-fA-F]+|\\d+(?:\\.\\d+)?))|([A-Za-z_][A-Za-z_0-9.$/*-]*)|(!=|>=|<=|[=~<>(),!]))");

    private record Token(char type, String text, int position) {
    }

    private final Target target;
    private final Condition condition;
    private final int limit;

    private BeanQuery(Target target, Condition condition, int limit) {
        this.target = target;
        this.condition = condition;
        this.limit = limit;
    }

    // ---- running

    /** @param maximum most hits to return; a smaller {@code limit} in the query wins */
    public SearchService.Results run(Workspace workspace, SearchService.Scope scope, int maximum, Work work) {
        int most = limit > 0 ? Math.min(limit, maximum) : maximum;
        AtomicInteger total = new AtomicInteger();
        List<List<Hit>> found = Parallel.map(scope.classes(workspace), work, "Running query", entry -> {
            ClassFacts facts = ClassFacts.of(entry);
            NodeCache nodes = new NodeCache(facts);
            List<Hit> hits = new ArrayList<>();
            if (target == Target.CLASSES) {
                test(new Subject(workspace, facts, null, nodes), hits, total);
            } else {
                for (Body body : facts.bodies()) {
                    if (body.member() != null && body.member().method() == (target == Target.METHODS)) {
                        test(new Subject(workspace, facts, body, nodes), hits, total);
                    }
                }
            }
            return hits.isEmpty() ? null : hits;
        });
        return new SearchService.Results(found.stream().flatMap(List::stream).limit(most).toList(), total.get());
    }

    private void test(Subject subject, List<Hit> hits, AtomicInteger total) {
        List<Fact> evidence = new ArrayList<>();
        if (!condition.test(subject, evidence)) {
            return;
        }
        total.incrementAndGet();
        ClassInfo info = subject.facts().info();
        MemberInfo member = subject.member();
        String text = member == null ? info.kind() + " " + Names.dotted(info.name())
                : member.method() ? Disassembler.method(info.name(), member.name(), member.desc()) : Disassembler.field(info.name(), member.name(), member.desc());
        Fact first = evidence.isEmpty() ? null : evidence.get(0);
        if (first != null) {
            List<String> shown = evidence.stream().map(SearchService::describe).distinct().toList();
            text += "   ← " + Names.preview(shown, 3);
        }
        hits.add(new Hit(info.name(), member == null ? null : member.id(), first == null ? -1 : first.instruction(),
                first == null ? -1 : first.line(), member == null ? "class" : member.method() ? "method" : "field", text));
    }

    // ---- parsing

    public static BeanQuery parse(String text) {
        return new Parser(text).query();
    }

    private static final class Parser {
        private final String source;
        private final List<Token> tokens = new ArrayList<>();
        private int pos;

        Parser(String source) {
            this.source = source;
            var matcher = TOKEN.matcher(source);
            int at = 0;
            while (at < source.length() && !source.substring(at).isBlank()) {
                if (!matcher.find(at) || matcher.start() != at) {
                    throw new QueryException("Unexpected character '" + source.substring(at).strip().charAt(0) + "'", at);
                }
                for (int group = 1; group <= 4; group++) {
                    if (matcher.group(group) != null) {
                        tokens.add(new Token("snwo".charAt(group - 1), matcher.group(group), matcher.start(group)));
                    }
                }
                at = matcher.end();
            }
            tokens.add(new Token('e', "", source.length()));
        }

        private Token peek() {
            return tokens.get(pos);
        }

        private boolean accept(String text) {
            if ((peek().type() == 'w' || peek().type() == 'o') && peek().text().equalsIgnoreCase(text)) {
                pos++;
                return true;
            }
            return false;
        }

        private void expect(String text) {
            if (!accept(text)) {
                throw error("Expected '" + text + "'" + found());
            }
        }

        private String found() {
            return peek().type() == 'e' ? " at the end" : " but found '" + peek().text() + "'";
        }

        private QueryException error(String message) {
            return new QueryException(message, peek().position());
        }

        BeanQuery query() {
            Token first = peek();
            pos++;
            Target target = switch (first.text().toLowerCase()) {
                case "classes", "class" -> Target.CLASSES;
                case "methods", "method" -> Target.METHODS;
                case "fields", "field" -> Target.FIELDS;
                default -> throw new QueryException("A query starts with classes, methods or fields", first.position());
            };
            Condition condition = accept("where") ? or() : (subject, evidence) -> true;
            int limit = 0;
            if (accept("limit")) {
                limit = (int) number();
            }
            if (peek().type() != 'e') {
                throw error("Unexpected '" + peek().text() + "'; join conditions with and / or");
            }
            return new BeanQuery(target, condition, limit);
        }

        private Condition or() {
            Condition left = and();
            while (accept("or")) {
                Condition first = left;
                Condition second = and();
                left = (subject, evidence) -> first.test(subject, evidence) || second.test(subject, evidence);
            }
            return left;
        }

        private Condition and() {
            Condition left = not();
            while (accept("and")) {
                Condition first = left;
                Condition second = not();
                left = (subject, evidence) -> first.test(subject, evidence) && second.test(subject, evidence);
            }
            return left;
        }

        private Condition not() {
            if (accept("not") || accept("!")) {
                Condition inner = not();
                return (subject, evidence) -> !inner.test(subject, new ArrayList<>());
            }
            if (accept("(")) {
                Condition inner = or();
                expect(")");
                return inner;
            }
            return condition();
        }

        private Condition condition() {
            Token property = peek();
            if (property.type() != 'w') {
                throw error("Expected a condition" + found());
            }
            pos++;
            String name = property.text().toLowerCase();
            if (name.equals("is")) {
                return flag();
            }
            if (name.equals("sequence")) {
                return sequence();
            }
            if (peek().text().equals("(") && (name.equals("method") || name.equals("field") || name.equals("class"))) {
                return nested(name);
            }
            if (COUNTS.containsKey(name)) {
                DoublePredicate compare = comparison();
                ToDoubleFunction<Subject> count = COUNTS.get(name);
                return (subject, evidence) -> compare.test(count.applyAsDouble(subject));
            }
            if (name.equals("numbers")) {
                DoublePredicate compare = comparison();
                return facts(List.of(Kind.NUMBER), fact -> compare.test(((Number) fact.value()).doubleValue()));
            }
            if (FACTS.containsKey(name)) {
                boolean negated = peek().text().equals("!=");
                Predicate<String> compare = textComparison();
                boolean strings = name.equals("strings");
                Condition any = facts(FACTS.get(name), fact -> strings ? compare.test((String) fact.value())
                        : compare.test(reference(fact, false)) || fact.name() != null && compare.test(reference(fact, true)));
                return negated ? (subject, evidence) -> !any.test(subject, new ArrayList<>()) : any;
            }
            Function<Subject, Stream<String>> values = TEXT.get(name);
            if (values == null) {
                List<String> known = new ArrayList<>(TEXT.keySet());
                known.addAll(FACTS.keySet());
                known.addAll(COUNTS.keySet());
                known.addAll(List.of("numbers", "sequence", "is"));
                String closest = Names.closest(name, known);
                throw new QueryException("Unknown property '" + property.text() + "'" + (closest == null ? "" : "; did you mean " + closest + "?"), property.position());
            }
            boolean negated = peek().text().equals("!=");
            Predicate<String> compare = textComparison();
            return (subject, evidence) -> values.apply(subject).anyMatch(compare) != negated;
        }

        private static String reference(Fact fact, boolean withDescriptor) {
            String owner = Names.dotted(fact.owner());
            return fact.name() == null ? owner : owner + "." + fact.name() + (withDescriptor && fact.desc() != null ? fact.desc() : "");
        }

        private static Condition facts(List<Kind> kinds, Predicate<Fact> match) {
            return (subject, evidence) -> {
                List<Fact> matching = subject.all().filter(fact -> kinds.contains(fact.kind()) && match.test(fact)).limit(50).toList();
                evidence.addAll(matching);
                return !matching.isEmpty();
            };
        }

        private Condition flag() {
            Token word = peek();
            pos++;
            String name = word.text().toLowerCase();
            Integer bit = FLAGS.get(name);
            if (bit == null) {
                String closest = Names.closest(name, FLAGS.keySet());
                throw new QueryException("Unknown modifier '" + word.text() + "'" + (closest == null ? "" : "; did you mean " + closest + "?"), word.position());
            }
            if (name.equals("record")) {
                return (subject, evidence) -> subject.facts().info().isRecord();
            }
            if (name.equals("nested")) {
                return (subject, evidence) -> subject.facts().info().outer() != null;
            }
            return (subject, evidence) -> ((subject.member() != null ? subject.member().access() : subject.facts().info().access()) & bit) != 0;
        }

        private Condition nested(String kind) {
            expect("(");
            Condition inner = or();
            expect(")");
            if (kind.equals("class")) {
                return (subject, evidence) -> inner.test(new Subject(subject.workspace(), subject.facts(), null, subject.nodes()), evidence);
            }
            boolean methods = kind.equals("method");
            return (subject, evidence) -> {
                for (Body body : subject.facts().bodies()) {
                    if (body.member() != null && body.member().method() == methods
                            && inner.test(new Subject(subject.workspace(), subject.facts(), body, subject.nodes()), evidence)) {
                        return true;
                    }
                }
                return false;
            };
        }

        /** Consecutive instructions, each a glob over its text; {@code ".."} skips up to forty. */
        private Condition sequence() {
            expect("(");
            List<Predicate<String>> patterns = new ArrayList<>();
            List<String> mnemonics = new ArrayList<>();
            do {
                String pattern = string().strip();
                if (pattern.equals("..")) {
                    patterns.add(null);
                    mnemonics.add(null);
                } else {
                    patterns.add(instructionGlob(pattern));
                    String word = pattern.split("\\s+")[0];
                    mnemonics.add(word.matches("[a-z0-9_]+") ? word : null);
                }
            } while (accept(","));
            expect(")");
            return (subject, evidence) -> {
                if (subject.body() == null || subject.body().instructions() == 0) {
                    return false;
                }
                ClassNode node = subject.nodes().get();
                MethodNode method = ClassNodes.method(node, subject.member().name(), subject.member().desc());
                List<AbstractInsnNode> code = new ArrayList<>();
                method.instructions.forEach(insn -> {
                    if (insn.getOpcode() >= 0) {
                        code.add(insn);
                    }
                });
                for (int start = 0; start < code.size(); start++) {
                    if (matches(node, method, code, start, patterns, mnemonics, 0)) {
                        evidence.add(new Fact(Kind.STRING, null, null, null, Disassembler.instruction(node, method, code.get(start)), start, -1));
                        return true;
                    }
                }
                return false;
            };
        }

        private static boolean matches(ClassNode node, MethodNode method, List<AbstractInsnNode> code, int at, List<Predicate<String>> patterns, List<String> mnemonics, int index) {
            if (index == patterns.size()) {
                return true;
            }
            if (patterns.get(index) == null) {
                for (int skip = 0; skip <= 40 && at + skip <= code.size(); skip++) {
                    if (matches(node, method, code, at + skip, patterns, mnemonics, index + 1)) {
                        return true;
                    }
                }
                return false;
            }
            if (at >= code.size()) {
                return false;
            }
            String mnemonic = mnemonics.get(index);
            if (mnemonic != null && !Printer.OPCODES[code.get(at).getOpcode()].equalsIgnoreCase(mnemonic)) {
                return false;
            }
            return patterns.get(index).test(Disassembler.instruction(node, method, code.get(at)))
                    && matches(node, method, code, at + 1, patterns, mnemonics, index + 1);
        }

        private static Predicate<String> instructionGlob(String pattern) {
            StringBuilder regex = new StringBuilder();
            for (char c : pattern.toCharArray()) {
                regex.append(c == '*' ? ".*" : c == '?' ? "." : Character.isWhitespace(c) ? "\\s+" : Pattern.quote(String.valueOf(c)));
            }
            // A bare mnemonic matches whatever its operands are.
            return Pattern.compile(regex + (pattern.matches("\\S+") ? "(\\s.*)?" : ""), Pattern.DOTALL).asMatchPredicate();
        }

        private Predicate<String> textComparison() {
            Token operator = peek();
            pos++;
            String value = string();
            switch (operator.text().toLowerCase()) {
                case "=", "!=" -> {
                    String wanted = value.replace('/', '.');
                    return text -> text.equals(value) || text.equals(wanted);
                }
                case "has" -> {
                    String lower = value.toLowerCase();
                    return text -> text.toLowerCase().contains(lower);
                }
                case "like" -> {
                    return Names.glob(value).asMatchPredicate();
                }
                case "~" -> {
                    try {
                        return Pattern.compile(value).asPredicate();
                    } catch (PatternSyntaxException e) {
                        throw new QueryException("Bad regular expression: " + e.getDescription(), operator.position());
                    }
                }
                default -> throw new QueryException("Expected =, !=, ~, has or like but found '" + operator.text() + "'", operator.position());
            }
        }

        private DoublePredicate comparison() {
            Token operator = peek();
            pos++;
            double value = number();
            return switch (operator.text()) {
                case "=" -> actual -> actual == value;
                case "!=" -> actual -> actual != value;
                case ">" -> actual -> actual > value;
                case ">=" -> actual -> actual >= value;
                case "<" -> actual -> actual < value;
                case "<=" -> actual -> actual <= value;
                default -> throw new QueryException("Expected =, !=, <, <=, > or >= but found '" + operator.text() + "'", operator.position());
            };
        }

        private String string() {
            Token token = peek();
            pos++;
            if (token.type() == 's') {
                return token.text().substring(1, token.text().length() - 1).replace("\\\"", "\"").replace("\\'", "'");
            }
            // Quotes are optional around a single word.
            if (token.type() == 'w' || token.type() == 'n') {
                return token.text();
            }
            pos--;
            throw error("Expected text in quotes" + found());
        }

        private double number() {
            Token token = peek();
            if (token.type() != 'n') {
                throw error("Expected a number" + found());
            }
            pos++;
            return token.text().contains("0x") ? Long.decode(token.text()) : Double.parseDouble(token.text());
        }

        @Override
        public String toString() {
            return source;
        }
    }
}
