package dev.deadbean.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import dev.deadbean.asm.Disassembler;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

/** Differences between texts, classes and whole programs. */
public final class Compare {
    public enum Status { ADDED, REMOVED, CHANGED }

    /** @param members changed members with their status; empty for added and removed classes */
    public record ClassDifference(String name, Status status, Map<String, Status> members) {
    }

    /** @param files differences in other files, by path */
    public record Difference(List<ClassDifference> classes, Map<String, Status> files) {
        public boolean isEmpty() {
            return classes.isEmpty() && files.isEmpty();
        }
    }

    /** One line of a comparison. {@code kind} is a space, a plus or a minus. */
    public record Line(char kind, int before, int after, String text) {
    }

    private Compare() {
    }

    // ---- programs

    /** Compares two containers by class name and path. */
    public static Difference containers(Container before, Container after) {
        List<ClassDifference> classes = new ArrayList<>();
        TreeSet<String> names = new TreeSet<>(before.classes().keySet());
        names.addAll(after.classes().keySet());
        for (String name : names) {
            ClassEntry old = before.findClass(name);
            ClassEntry fresh = after.findClass(name);
            if (old == null || fresh == null) {
                classes.add(new ClassDifference(name, old == null ? Status.ADDED : Status.REMOVED, Map.of()));
            } else if (old != fresh && !Arrays.equals(old.bytes(), fresh.bytes())) {
                Map<String, Status> members = members(old, fresh);
                if (!members.isEmpty()) {
                    classes.add(new ClassDifference(name, Status.CHANGED, members));
                }
            }
        }
        Map<String, Status> files = new TreeMap<>();
        TreeSet<String> paths = new TreeSet<>(before.entries().keySet());
        paths.addAll(after.entries().keySet());
        for (String path : paths) {
            Entry old = before.entry(path);
            Entry fresh = after.entry(path);
            if (old instanceof ClassEntry || fresh instanceof ClassEntry) {
                continue;
            }
            if (old == null || fresh == null) {
                files.put(path, old == null ? Status.ADDED : Status.REMOVED);
            } else if (old != fresh && !Arrays.equals(old.bytes(), fresh.bytes())) {
                files.put(path, Status.CHANGED);
            }
        }
        return new Difference(classes, files);
    }

    /** Members that differ, ignoring line numbers and debug names. The header is listed as {@code (class)}. */
    public static Map<String, Status> members(ClassEntry before, ClassEntry after) {
        Map<String, String> old = texts(before);
        Map<String, String> fresh = texts(after);
        Map<String, Status> members = new TreeMap<>();
        fresh.forEach((name, text) -> {
            if (!old.containsKey(name)) {
                members.put(name, Status.ADDED);
            } else if (!old.get(name).equals(text)) {
                members.put(name, Status.CHANGED);
            }
        });
        old.keySet().stream().filter(name -> !fresh.containsKey(name)).forEach(name -> members.put(name, Status.REMOVED));
        return members;
    }

    private static Map<String, String> texts(ClassEntry entry) {
        Map<String, String> texts = new TreeMap<>();
        if (!entry.isReadable()) {
            texts.put("(class)", Arrays.toString(entry.bytes()));
            return texts;
        }
        ClassNode node = entry.node();
        for (FieldNode field : node.fields) {
            texts.put(field.name, Disassembler.disassemble(node, field).text());
        }
        for (MethodNode method : node.methods) {
            // Without parameter names, which come from debug information.
            method.localVariables = null;
            method.parameters = null;
            texts.put(method.name + method.desc, Disassembler.disassemble(node, method, Disassembler.Options.COMPACT, null).text());
        }
        node.methods.clear();
        node.fields.clear();
        node.sourceFile = null;
        texts.put("(class)", Disassembler.disassemble(node, Disassembler.Options.COMPACT, null).text());
        return texts;
    }

    // ---- texts

    /** Line by line comparison, with the fewest possible changes. */
    public static List<Line> lines(String before, String after) {
        String[] a = before.split("\n", -1);
        String[] b = after.split("\n", -1);
        int start = 0;
        while (start < a.length && start < b.length && a[start].equals(b[start])) {
            start++;
        }
        int endA = a.length;
        int endB = b.length;
        while (endA > start && endB > start && a[endA - 1].equals(b[endB - 1])) {
            endA--;
            endB--;
        }
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < start; i++) {
            lines.add(new Line(' ', i + 1, i + 1, a[i]));
        }
        middle(a, b, start, endA, endB, lines);
        for (int i = endA, j = endB; i < a.length; i++, j++) {
            lines.add(new Line(' ', i + 1, j + 1, a[i]));
        }
        return lines;
    }

    /** Myers' algorithm on the part that differs. Very different texts are shown as one replacement. */
    private static void middle(String[] a, String[] b, int start, int endA, int endB, List<Line> lines) {
        int n = endA - start;
        int m = endB - start;
        int limit = Math.min(n + m, 4000);
        int offset = limit + 1;
        int[] furthest = new int[2 * offset + 1];
        List<int[]> history = new ArrayList<>();
        int steps = -1;
        search:
        for (int d = 0; d <= limit; d++) {
            history.add(furthest.clone());
            for (int k = -d; k <= d; k += 2) {
                int x = k == -d || k != d && furthest[offset + k - 1] < furthest[offset + k + 1] ? furthest[offset + k + 1] : furthest[offset + k - 1] + 1;
                int y = x - k;
                while (x < n && y < m && a[start + x].equals(b[start + y])) {
                    x++;
                    y++;
                }
                furthest[offset + k] = x;
                if (x >= n && y >= m) {
                    steps = d;
                    break search;
                }
            }
        }
        if (steps < 0) {
            for (int i = start; i < endA; i++) {
                lines.add(new Line('-', i + 1, 0, a[i]));
            }
            for (int j = start; j < endB; j++) {
                lines.add(new Line('+', 0, j + 1, b[j]));
            }
            return;
        }
        List<Line> reversed = new ArrayList<>();
        int x = n;
        int y = m;
        for (int d = steps; d >= 0; d--) {
            int[] previous = history.get(d);
            int k = x - y;
            boolean down = k == -d || k != d && previous[offset + k - 1] < previous[offset + k + 1];
            int fromK = down ? k + 1 : k - 1;
            int fromX = d == 0 ? 0 : previous[offset + fromK];
            int fromY = d == 0 ? 0 : fromX - fromK;
            while (x > fromX && y > fromY && x > 0 && y > 0 && a[start + x - 1].equals(b[start + y - 1])) {
                reversed.add(new Line(' ', start + x, start + y, a[start + x - 1]));
                x--;
                y--;
            }
            if (d > 0) {
                if (down) {
                    reversed.add(new Line('+', 0, start + y, b[start + y - 1]));
                    y--;
                } else {
                    reversed.add(new Line('-', start + x, 0, a[start + x - 1]));
                    x--;
                }
            }
        }
        for (int i = reversed.size() - 1; i >= 0; i--) {
            lines.add(reversed.get(i));
        }
    }

    /** A comparison in the usual unified form, or an empty string when nothing differs. */
    public static String unified(String before, String after, String nameBefore, String nameAfter, int context) {
        List<Line> lines = lines(before, after);
        StringBuilder text = new StringBuilder();
        int i = 0;
        while (i < lines.size()) {
            if (lines.get(i).kind() == ' ') {
                i++;
                continue;
            }
            int from = Math.max(0, i - context);
            int to = i;
            int quiet = 0;
            while (to < lines.size() && quiet <= context * 2) {
                quiet = lines.get(to).kind() == ' ' ? quiet + 1 : 0;
                to++;
            }
            to = Math.min(lines.size(), to - Math.max(0, quiet - context));
            List<Line> hunk = lines.subList(from, to);
            long removed = hunk.stream().filter(line -> line.kind() != '+').count();
            long added = hunk.stream().filter(line -> line.kind() != '-').count();
            int firstBefore = hunk.stream().filter(line -> line.before() > 0).mapToInt(Line::before).findFirst().orElse(0);
            int firstAfter = hunk.stream().filter(line -> line.after() > 0).mapToInt(Line::after).findFirst().orElse(0);
            text.append("@@ -").append(firstBefore).append(',').append(removed).append(" +").append(firstAfter).append(',').append(added).append(" @@\n");
            hunk.forEach(line -> text.append(line.kind()).append(line.text()).append('\n'));
            i = to;
        }
        return text.isEmpty() ? "" : "--- " + nameBefore + "\n+++ " + nameAfter + "\n" + text;
    }
}
