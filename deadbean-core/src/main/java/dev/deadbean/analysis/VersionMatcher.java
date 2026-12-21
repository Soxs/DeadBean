package dev.deadbean.analysis;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import dev.deadbean.mapping.Mappings;
import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Recognizes the same classes in two versions of a program, whatever they are called. Names worked out for one
 * version can then be carried over to the next.
 *
 * <p>Classes are first paired by what obfuscation cannot change: constants, platform calls and the shape of the
 * code. Each certain pair then reveals more, because matching methods refer to matching things in the same order.
 */
public final class VersionMatcher {
    /** @param similarity 0 to 1 */
    public record Match(String newName, String oldName, double similarity) {
    }

    /**
     * @param mappings  from the names in the new version to those in the old one
     * @param classes   all pairs, best first
     * @param unmatched classes of the new version without a counterpart
     */
    public record Result(Mappings mappings, List<Match> classes, List<String> unmatched) {
    }

    /** What is left of a class when all names are ignored. */
    private static final class Print {
        final ClassNode node;
        final Map<String, Integer> features = new HashMap<>();
        /** Methods by the hash of their shape. */
        final Map<MethodNode, Integer> shapes = new HashMap<>();

        Print(ClassNode node) {
            this.node = node;
        }

        void add(String feature) {
            features.merge(feature, 1, Integer::sum);
        }
    }

    private static final double CERTAIN = 0.55;
    /** How much better the best candidate must be than the second. */
    private static final double MARGIN = 0.05;

    private final Map<String, Print> oldPrints;
    private final Map<String, Print> newPrints;
    private final Map<String, Double> rarity = new HashMap<>();
    /** New name to old name. */
    private final Map<String, String> pairs = new TreeMap<>();
    private final Map<String, Double> scores = new HashMap<>();
    private final Set<String> usedOld = new HashSet<>();
    private final Mappings mappings = new Mappings();

    private VersionMatcher(Map<String, Print> oldPrints, Map<String, Print> newPrints) {
        this.oldPrints = oldPrints;
        this.newPrints = newPrints;
    }

    /** @param oldVersion the version whose names are wanted */
    public static Result match(Workspace oldVersion, Workspace newVersion, Work work) {
        VersionMatcher matcher = new VersionMatcher(prints(oldVersion, work), prints(newVersion, work));
        matcher.weigh();
        matcher.pairIdentical();
        boolean again = true;
        while (again) {
            work.check();
            int before = matcher.pairs.size();
            matcher.followReferences();
            if (matcher.pairs.size() == before) {
                matcher.pairSimilar();
            }
            again = matcher.pairs.size() > before;
        }
        matcher.nameMembers();
        List<Match> matches = matcher.pairs.entrySet().stream().map(pair -> new Match(pair.getKey(), pair.getValue(), matcher.scores.getOrDefault(pair.getKey(), 1.0)))
                .sorted(Comparator.comparingDouble(Match::similarity).reversed().thenComparing(Match::newName)).toList();
        List<String> unmatched = matcher.newPrints.keySet().stream().filter(name -> !matcher.pairs.containsKey(name)).sorted().toList();
        return new Result(matcher.mappings, matches, unmatched);
    }

    /** How alike two classes are when names are ignored, from 0 to 1. */
    public static double similarity(Workspace workspaceA, ClassEntry a, Workspace workspaceB, ClassEntry b) {
        VersionMatcher matcher = new VersionMatcher(Map.of("a", print(a, name -> workspaceA.find(name) != null)), Map.of("b", print(b, name -> workspaceB.find(name) != null)));
        matcher.weigh();
        return matcher.compare(matcher.newPrints.get("b"), matcher.oldPrints.get("a"));
    }

    private static Map<String, Print> prints(Workspace workspace, Work work) {
        Map<String, Print> prints = new TreeMap<>();
        Parallel.map(workspace.classes(false), work, "Fingerprinting classes", entry -> entry.isReadable() && !entry.info().kind().equals("module")
                ? Map.entry(entry.name(), print(entry, name -> workspace.find(name) != null)) : null).forEach(e -> prints.put(e.getKey(), e.getValue()));
        return prints;
    }

    // ---- fingerprints

    private static Print print(ClassEntry entry, Function<String, Boolean> isOwn) {
        ClassNode node = entry.node(ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        Print print = new Print(node);
        print.add("kind " + entry.info().kind());
        print.add("super " + external(node.superName, isOwn));
        node.interfaces.forEach(itf -> print.add("implements " + external(itf, isOwn)));
        for (FieldNode field : node.fields) {
            print.add("field " + (field.access & 0x1F) + shape(field.desc, isOwn));
            if (field.value != null) {
                print.add("constant " + field.value);
            }
        }
        for (MethodNode method : node.methods) {
            StringBuilder code = new StringBuilder(shape(method.desc, isOwn));
            print.add("method " + (method.access & 0x1F) + shape(method.desc, isOwn));
            for (AbstractInsnNode insn : method.instructions) {
                if (insn.getOpcode() < 0) {
                    continue;
                }
                code.append(insn.getOpcode()).append(' ');
                switch (insn) {
                    case LdcInsnNode constant when !(constant.cst instanceof Type) -> {
                        print.add("constant " + constant.cst);
                        code.append(constant.cst);
                    }
                    case IntInsnNode number when Math.abs(number.operand) > 16 -> {
                        print.add("constant " + number.operand);
                        code.append(number.operand);
                    }
                    case MethodInsnNode call when !isOwn.apply(call.owner) -> {
                        print.add("call " + call.owner + '.' + call.name + call.desc.replaceAll("\\).*", ""));
                        code.append(call.owner).append(call.name);
                    }
                    case FieldInsnNode field when !isOwn.apply(field.owner) -> print.add("read " + field.owner + '.' + field.name);
                    case TypeInsnNode type when !isOwn.apply(type.desc) -> print.add("type " + type.desc);
                    default -> {
                    }
                }
            }
            int hash = code.toString().hashCode();
            print.shapes.put(method, hash);
            // Tiny methods look alike everywhere and say nothing.
            if (method.instructions.size() > 6) {
                print.add("code " + hash);
            }
        }
        return print;
    }

    private static String external(String name, Function<String, Boolean> isOwn) {
        return name == null ? "none" : isOwn.apply(name) ? "?" : name;
    }

    private static String shape(String desc, Function<String, Boolean> isOwn) {
        StringBuilder shape = new StringBuilder();
        int position = 0;
        while (position < desc.length()) {
            char c = desc.charAt(position);
            if (c == 'L') {
                int end = desc.indexOf(';', position);
                shape.append('L').append(external(desc.substring(position + 1, end), isOwn)).append(';');
                position = end + 1;
            } else {
                shape.append(c);
                position++;
            }
        }
        return shape.toString();
    }

    /** Something found in few classes identifies them better than something found everywhere. */
    private void weigh() {
        Map<String, Integer> seen = new HashMap<>();
        for (Collection<Print> side : List.of(oldPrints.values(), newPrints.values())) {
            side.forEach(print -> print.features.keySet().forEach(feature -> seen.merge(feature, 1, Integer::sum)));
        }
        double total = oldPrints.size() + newPrints.size() + 1;
        seen.forEach((feature, count) -> rarity.put(feature, Math.log(1 + total / count)));
    }

    private double compare(Print a, Print b) {
        double shared = 0;
        double all = 0;
        for (Map.Entry<String, Integer> feature : a.features.entrySet()) {
            int other = b.features.getOrDefault(feature.getKey(), 0);
            double weight = rarity.get(feature.getKey());
            shared += Math.min(feature.getValue(), other) * weight;
            all += Math.max(feature.getValue(), other) * weight;
        }
        for (Map.Entry<String, Integer> feature : b.features.entrySet()) {
            if (!a.features.containsKey(feature.getKey())) {
                all += feature.getValue() * rarity.get(feature.getKey());
            }
        }
        return all == 0 ? 0 : shared / all;
    }

    // ---- pairing

    private void pair(String newName, String oldName, double score) {
        if (!pairs.containsKey(newName) && usedOld.add(oldName)) {
            pairs.put(newName, oldName);
            scores.put(newName, score);
        }
    }

    /** Classes whose fingerprint exists exactly once on both sides. */
    private void pairIdentical() {
        Map<Map<String, Integer>, List<String>> old = new HashMap<>();
        Map<Map<String, Integer>, List<String>> fresh = new HashMap<>();
        oldPrints.forEach((name, print) -> old.computeIfAbsent(print.features, k -> new ArrayList<>()).add(name));
        newPrints.forEach((name, print) -> fresh.computeIfAbsent(print.features, k -> new ArrayList<>()).add(name));
        fresh.forEach((features, names) -> {
            List<String> others = old.getOrDefault(features, List.of());
            if (names.size() == 1 && others.size() == 1) {
                pair(names.get(0), others.get(0), 1);
            }
        });
    }

    private void pairSimilar() {
        Map<String, List<String>> byFeature = new HashMap<>();
        oldPrints.forEach((name, print) -> {
            if (!usedOld.contains(name)) {
                print.features.keySet().forEach(feature -> byFeature.computeIfAbsent(feature, k -> new ArrayList<>()).add(name));
            }
        });
        record Candidate(String newName, String oldName, double score) {
        }
        List<Candidate> best = new ArrayList<>();
        newPrints.forEach((name, print) -> {
            if (pairs.containsKey(name)) {
                return;
            }
            Set<String> candidates = new HashSet<>();
            for (String feature : print.features.keySet()) {
                List<String> holders = byFeature.getOrDefault(feature, List.of());
                if (holders.size() <= 40) {
                    candidates.addAll(holders);
                }
            }
            String winner = null;
            double first = 0;
            double second = 0;
            for (String candidate : candidates) {
                double score = compare(print, oldPrints.get(candidate));
                if (score > first) {
                    second = first;
                    first = score;
                    winner = candidate;
                } else if (score > second) {
                    second = score;
                }
            }
            if (winner != null && first >= CERTAIN && first - second >= MARGIN) {
                best.add(new Candidate(name, winner, first));
            }
        });
        best.sort(Comparator.comparingDouble(Candidate::score).reversed());
        best.forEach(candidate -> pair(candidate.newName(), candidate.oldName(), candidate.score()));
    }

    /** Methods of two paired classes that are the same method, new first. */
    private List<MethodNode[]> methodPairs(Print fresh, Print old) {
        List<MethodNode[]> found = new ArrayList<>();
        Map<Integer, List<MethodNode>> oldByShape = new HashMap<>();
        old.shapes.forEach((method, shape) -> oldByShape.computeIfAbsent(shape, k -> new ArrayList<>()).add(method));
        Map<Integer, List<MethodNode>> newByShape = new HashMap<>();
        fresh.shapes.forEach((method, shape) -> newByShape.computeIfAbsent(shape, k -> new ArrayList<>()).add(method));
        for (MethodNode method : fresh.node.methods) {
            int shape = fresh.shapes.get(method);
            List<MethodNode> here = newByShape.get(shape);
            List<MethodNode> there = oldByShape.getOrDefault(shape, List.of());
            if (here.size() == there.size() && !there.isEmpty()) {
                // Several equal methods keep their order in most tools' output.
                List<MethodNode> oldOrder = old.node.methods.stream().filter(there::contains).toList();
                List<MethodNode> newOrder = fresh.node.methods.stream().filter(here::contains).toList();
                found.add(new MethodNode[] {method, oldOrder.get(newOrder.indexOf(method))});
            }
        }
        return found;
    }

    /** Reads paired methods side by side; whatever class stands at the same place on both sides is a pair too. */
    private void followReferences() {
        Map<String, Map<String, Integer>> votes = new HashMap<>();
        for (Map.Entry<String, String> pair : Map.copyOf(pairs).entrySet()) {
            Print fresh = newPrints.get(pair.getKey());
            Print old = oldPrints.get(pair.getValue());
            vote(votes, fresh.node.superName, old.node.superName, 3);
            if (fresh.node.interfaces.size() == old.node.interfaces.size()) {
                for (int i = 0; i < fresh.node.interfaces.size(); i++) {
                    vote(votes, fresh.node.interfaces.get(i), old.node.interfaces.get(i), 2);
                }
            }
            for (MethodNode[] methods : methodPairs(fresh, old)) {
                sideBySide(methods[0], methods[1], (a, b) -> {
                    switch (a) {
                        case MethodInsnNode x when b instanceof MethodInsnNode y -> vote(votes, x.owner, y.owner, 1);
                        case FieldInsnNode x when b instanceof FieldInsnNode y -> {
                            vote(votes, x.owner, y.owner, 1);
                            voteTypes(votes, x.desc, y.desc);
                        }
                        case TypeInsnNode x when b instanceof TypeInsnNode y -> vote(votes, x.desc, y.desc, 1);
                        default -> {
                        }
                    }
                });
                voteTypes(votes, methods[0].desc, methods[1].desc);
            }
        }
        votes.forEach((newName, candidates) -> {
            Map.Entry<String, Integer> first = candidates.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow();
            int all = candidates.values().stream().mapToInt(Integer::intValue).sum();
            if (first.getValue() * 3 >= all * 2) {
                pair(newName, first.getKey(), Math.max(0.5, compare(newPrints.get(newName), oldPrints.get(first.getKey()))));
            }
        });
    }

    private void vote(Map<String, Map<String, Integer>> votes, String newName, String oldName, int weight) {
        if (newName != null && oldName != null && newPrints.containsKey(newName) && oldPrints.containsKey(oldName)
                && !pairs.containsKey(newName) && !usedOld.contains(oldName)) {
            votes.computeIfAbsent(newName, k -> new HashMap<>()).merge(oldName, weight, Integer::sum);
        }
    }

    private void voteTypes(Map<String, Map<String, Integer>> votes, String newDesc, String oldDesc) {
        List<String> fresh = types(newDesc);
        List<String> old = types(oldDesc);
        if (fresh.size() == old.size()) {
            for (int i = 0; i < fresh.size(); i++) {
                vote(votes, fresh.get(i), old.get(i), 1);
            }
        }
    }

    private static List<String> types(String desc) {
        List<String> names = new ArrayList<>();
        for (int i = desc.indexOf('L'); i >= 0; ) {
            int end = desc.indexOf(';', i);
            names.add(desc.substring(i + 1, end));
            i = desc.indexOf('L', end);
        }
        return names;
    }

    private interface Pairwise {
        void accept(AbstractInsnNode fresh, AbstractInsnNode old);
    }

    private static void sideBySide(MethodNode fresh, MethodNode old, Pairwise action) {
        AbstractInsnNode a = fresh.instructions.getFirst();
        AbstractInsnNode b = old.instructions.getFirst();
        while (a != null && b != null) {
            while (a != null && a.getOpcode() < 0) {
                a = a.getNext();
            }
            while (b != null && b.getOpcode() < 0) {
                b = b.getNext();
            }
            if (a == null || b == null || a.getOpcode() != b.getOpcode()) {
                return;
            }
            action.accept(a, b);
            a = a.getNext();
            b = b.getNext();
        }
    }

    // ---- results

    private void nameMembers() {
        pairs.forEach((newName, oldName) -> {
            if (!newName.equals(oldName)) {
                mappings.mapClass(newName, oldName);
            }
        });
        Map<Mappings.Member, Map<String, Integer>> fieldVotes = new HashMap<>();
        pairs.forEach((newName, oldName) -> {
            for (MethodNode[] methods : methodPairs(newPrints.get(newName), oldPrints.get(oldName))) {
                if (!methods[0].name.startsWith("<") && !methods[1].name.startsWith("<")) {
                    mappings.mapMethod(newName, methods[0].name, methods[0].desc, methods[1].name);
                }
                sideBySide(methods[0], methods[1], (a, b) -> {
                    if (a instanceof FieldInsnNode x && b instanceof FieldInsnNode y && y.owner.equals(pairs.get(x.owner))) {
                        fieldVotes.computeIfAbsent(new Mappings.Member(x.owner, x.name, x.desc), k -> new HashMap<>()).merge(y.name, 1, Integer::sum);
                    }
                });
            }
        });
        Set<String> taken = new HashSet<>();
        fieldVotes.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            String name = entry.getValue().entrySet().stream().max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey())).orElseThrow().getKey();
            Mappings.Member field = entry.getKey();
            if (taken.add(field.owner() + '.' + name)) {
                mappings.mapField(field.owner(), field.name(), field.desc(), name);
            }
        });
    }

    @Override
    public String toString() {
        return pairs.size() + " pairs, for example " + Names.preview(pairs.entrySet().stream().map(e -> e.getKey() + " = " + e.getValue()).toList(), 3);
    }
}
