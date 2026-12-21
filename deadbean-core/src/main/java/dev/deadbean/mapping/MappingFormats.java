package dev.deadbean.mapping;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.deadbean.mapping.Mappings.Member;
import dev.deadbean.util.Names;
import org.objectweb.asm.Type;

/** The mapping formats DeadBean knows. */
public final class MappingFormats {
    private final List<MappingFormat> formats = new CopyOnWriteArrayList<>(List.of(
            new Simple(), new Tiny2(), new Tiny1(), new Enigma(), new ProGuard(), new Srg(), new Tsrg()));

    public List<MappingFormat> all() {
        return formats;
    }

    public void register(MappingFormat format) {
        if (formats.stream().anyMatch(known -> known.id().equals(format.id()))) {
            throw new IllegalArgumentException("There is already a mapping format called " + format.id());
        }
        formats.add(format);
    }

    public void unregister(MappingFormat format) {
        formats.remove(format);
    }

    public MappingFormat byId(String id) {
        return formats.stream().filter(format -> format.id().equalsIgnoreCase(id)).findFirst().orElseThrow(() ->
                new IllegalArgumentException("Unknown mapping format '" + id + "'. Available: "
                        + formats.stream().map(MappingFormat::id).collect(Collectors.joining(", "))));
    }

    /** Works out the format from the content. */
    public MappingFormat detect(String text) {
        return formats.stream().filter(format -> format.recognizes(text)).findFirst().orElseThrow(() ->
                new IllegalArgumentException("This does not look like any mapping format DeadBean knows"));
    }

    private static IllegalArgumentException malformed(int line, String text) {
        return new IllegalArgumentException("Line " + (line + 1) + " makes no sense: " + (text.length() > 80 ? text.substring(0, 80) + "…" : text));
    }

    private static List<String> lines(String text) {
        return text.lines().map(String::stripTrailing).toList();
    }

    private static boolean firstLine(String text, Pattern pattern) {
        for (String line : lines(text)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                return pattern.matcher(line).lookingAt();
            }
        }
        return false;
    }

    /** Classes with everything renamed in them, for formats that group by class. */
    private static Map<String, List<Member>> byOwner(Mappings mappings) {
        Map<String, List<Member>> owners = new TreeMap<>();
        mappings.classes().keySet().forEach(name -> owners.put(name, new ArrayList<>()));
        mappings.fields().keySet().forEach(member -> owners.computeIfAbsent(member.owner(), k -> new ArrayList<>()).add(member));
        mappings.methods().keySet().forEach(member -> owners.computeIfAbsent(member.owner(), k -> new ArrayList<>()).add(member));
        return owners;
    }

    private static String newName(Mappings mappings, Member member) {
        return member.isMethod() ? mappings.methods().get(member) : mappings.fields().get(member);
    }

    /** One line per rename, easy to write by hand: {@code method a/b.c (I)V run}. */
    private static final class Simple implements MappingFormat {
        private static final Pattern START = Pattern.compile("(class|field|method) \\S+ ");

        @Override
        public String id() {
            return "simple";
        }

        @Override
        public String displayName() {
            return "Simple (one rename per line)";
        }

        @Override
        public boolean recognizes(String text) {
            return firstLine(text, START);
        }

        @Override
        public Mappings read(String text) {
            Mappings mappings = new Mappings();
            List<String> lines = lines(text);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i).strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] part = line.split("\\s+");
                int dot = part.length > 1 ? part[1].lastIndexOf('.') : -1;
                if (part[0].equals("class") && part.length == 3) {
                    mappings.renameClass(part[1], part[2]);
                } else if (dot > 0 && part[0].equals("method") && part.length == 4) {
                    mappings.mapMethod(Names.internal(part[1].substring(0, dot)), part[1].substring(dot + 1), part[2], part[3]);
                } else if (dot > 0 && part[0].equals("field") && (part.length == 3 || part.length == 4)) {
                    mappings.mapField(Names.internal(part[1].substring(0, dot)), part[1].substring(dot + 1),
                            part.length == 4 ? part[2] : null, part[part.length - 1]);
                } else {
                    throw malformed(i, line);
                }
            }
            return mappings;
        }

        @Override
        public String write(Mappings mappings) {
            StringBuilder text = new StringBuilder();
            mappings.classes().forEach((from, to) -> text.append("class ").append(from).append(' ').append(to).append('\n'));
            mappings.fields().forEach((member, to) -> text.append("field ").append(member.owner()).append('.').append(member.name())
                    .append(member.desc() == null ? "" : " " + member.desc()).append(' ').append(to).append('\n'));
            mappings.methods().forEach((member, to) -> text.append("method ").append(member.owner()).append('.').append(member.name())
                    .append(' ').append(member.desc()).append(' ').append(to).append('\n'));
            return text.toString();
        }
    }

    private static final class Tiny1 implements MappingFormat {
        @Override
        public String id() {
            return "tiny1";
        }

        @Override
        public String displayName() {
            return "Tiny v1";
        }

        @Override
        public boolean recognizes(String text) {
            return text.startsWith("v1\t");
        }

        @Override
        public Mappings read(String text) {
            Mappings mappings = new Mappings();
            List<String> lines = lines(text);
            for (int i = 1; i < lines.size(); i++) {
                String[] part = lines.get(i).split("\t", -1);
                if (lines.get(i).isBlank() || part[0].startsWith("#")) {
                    continue;
                }
                String to = part[part.length - 1];
                switch (part[0]) {
                    case "CLASS" -> mappings.mapClass(part[1], to);
                    case "FIELD" -> mappings.mapField(part[1], part[3], part[2], to);
                    case "METHOD" -> mappings.mapMethod(part[1], part[3], part[2], to);
                    default -> throw malformed(i, lines.get(i));
                }
            }
            return mappings;
        }

        @Override
        public String write(Mappings mappings) {
            StringBuilder text = new StringBuilder("v1\tofficial\tnamed\n");
            mappings.classes().forEach((from, to) -> text.append("CLASS\t").append(from).append('\t').append(to).append('\n'));
            mappings.fields().forEach((m, to) -> text.append("FIELD\t").append(m.owner()).append('\t').append(m.desc()).append('\t').append(m.name()).append('\t').append(to).append('\n'));
            mappings.methods().forEach((m, to) -> text.append("METHOD\t").append(m.owner()).append('\t').append(m.desc()).append('\t').append(m.name()).append('\t').append(to).append('\n'));
            return text.toString();
        }
    }

    private static final class Tiny2 implements MappingFormat {
        @Override
        public String id() {
            return "tiny2";
        }

        @Override
        public String displayName() {
            return "Tiny v2";
        }

        @Override
        public boolean recognizes(String text) {
            return text.startsWith("tiny\t2\t");
        }

        @Override
        public Mappings read(String text) {
            Mappings mappings = new Mappings();
            List<String> lines = lines(text);
            String owner = null;
            for (int i = 1; i < lines.size(); i++) {
                String line = lines.get(i);
                String[] part = line.split("\t", -1);
                if (line.isBlank()) {
                    continue;
                }
                if (part[0].equals("c") && part.length >= 3) {
                    owner = part[1];
                    if (!part[part.length - 1].isEmpty()) {
                        mappings.mapClass(owner, part[part.length - 1]);
                    }
                } else if (part[0].isEmpty() && part.length >= 5 && owner != null && (part[1].equals("f") || part[1].equals("m"))) {
                    String to = part[part.length - 1];
                    if (to.isEmpty()) {
                        continue;
                    }
                    if (part[1].equals("f")) {
                        mappings.mapField(owner, part[3], part[2], to);
                    } else {
                        mappings.mapMethod(owner, part[3], part[2], to);
                    }
                } else if (!line.startsWith("\t")) {
                    throw malformed(i, line);
                }
                // Comments, parameters and local variables are indented further and have no meaning here.
            }
            return mappings;
        }

        @Override
        public String write(Mappings mappings) {
            StringBuilder text = new StringBuilder("tiny\t2\t0\tofficial\tnamed\n");
            byOwner(mappings).forEach((owner, members) -> {
                text.append("c\t").append(owner).append('\t').append(mappings.mapClass(owner)).append('\n');
                for (Member member : members) {
                    text.append('\t').append(member.isMethod() ? 'm' : 'f').append('\t').append(member.desc()).append('\t')
                            .append(member.name()).append('\t').append(newName(mappings, member)).append('\n');
                }
            });
            return text.toString();
        }
    }

    private static final class Enigma implements MappingFormat {
        private static final Pattern START = Pattern.compile("CLASS \\S+");

        @Override
        public String id() {
            return "enigma";
        }

        @Override
        public String displayName() {
            return "Enigma";
        }

        @Override
        public boolean recognizes(String text) {
            return firstLine(text, START);
        }

        @Override
        public Mappings read(String text) {
            Mappings mappings = new Mappings();
            Deque<String[]> owners = new ArrayDeque<>();
            List<String> lines = lines(text);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                int comment = line.indexOf('#');
                String content = (comment >= 0 ? line.substring(0, comment) : line).stripTrailing();
                if (content.isBlank()) {
                    continue;
                }
                int depth = 0;
                while (content.charAt(depth) == '\t') {
                    depth++;
                }
                String[] part = content.substring(depth).split(" ");
                while (owners.size() > depth) {
                    owners.pop();
                }
                switch (part[0]) {
                    case "CLASS" -> {
                        String[] outer = owners.peek();
                        // Nested classes may be written with or without their outer class.
                        String from = outer == null || part[1].contains("/") ? part[1] : outer[0] + "$" + part[1];
                        String simple = part.length > 2 ? part[2] : outer == null ? part[1] : part[1];
                        String to = outer == null || simple.contains("/") ? simple : outer[1] + "$" + simple;
                        mappings.mapClass(from, to);
                        owners.push(new String[] {from, to});
                    }
                    case "FIELD", "METHOD" -> {
                        if (owners.isEmpty() || part.length < 3) {
                            throw malformed(i, line);
                        }
                        if (part.length == 4) {
                            if (part[0].equals("FIELD")) {
                                mappings.mapField(owners.peek()[0], part[1], part[3], part[2]);
                            } else {
                                mappings.mapMethod(owners.peek()[0], part[1], part[3], part[2]);
                            }
                        }
                    }
                    case "ARG", "COMMENT" -> {
                    }
                    default -> throw malformed(i, line);
                }
            }
            return mappings;
        }

        @Override
        public String write(Mappings mappings) {
            Map<String, List<Member>> owners = byOwner(mappings);
            // An outer class has to appear for its nested ones to have a place.
            for (String name : new TreeSet<>(owners.keySet())) {
                int dollar = name.lastIndexOf('$');
                while (dollar > name.lastIndexOf('/') + 1) {
                    owners.putIfAbsent(name.substring(0, dollar), new ArrayList<>());
                    dollar = name.lastIndexOf('$', dollar - 1);
                }
            }
            StringBuilder text = new StringBuilder();
            owners.keySet().stream().filter(name -> outerOf(name, owners) == null).forEach(name -> write(text, name, 0, owners, mappings));
            return text.toString();
        }

        private static String outerOf(String name, Map<String, List<Member>> owners) {
            int dollar = name.lastIndexOf('$');
            return dollar > name.lastIndexOf('/') + 1 && owners.containsKey(name.substring(0, dollar)) ? name.substring(0, dollar) : null;
        }

        private static void write(StringBuilder text, String name, int depth, Map<String, List<Member>> owners, Mappings mappings) {
            String to = mappings.mapClass(name);
            boolean nested = depth > 0;
            String from = nested ? name.substring(name.lastIndexOf('$') + 1) : name;
            String target = nested && to.indexOf('$') > 0 ? to.substring(to.lastIndexOf('$') + 1) : to;
            text.append("\t".repeat(depth)).append("CLASS ").append(from);
            if (!to.equals(name)) {
                text.append(' ').append(target);
            }
            text.append('\n');
            for (Member member : owners.get(name)) {
                text.append("\t".repeat(depth + 1)).append(member.isMethod() ? "METHOD " : "FIELD ").append(member.name()).append(' ')
                        .append(newName(mappings, member)).append(' ').append(member.desc()).append('\n');
            }
            owners.keySet().stream().filter(other -> name.equals(outerOf(other, owners))).forEach(other -> write(text, other, depth + 1, owners, mappings));
        }
    }

    /** ProGuard and R8 write "readable -> obfuscated"; reading one turns obfuscated names back into readable ones. */
    private static final class ProGuard implements MappingFormat {
        private static final Pattern CLASS = Pattern.compile("(\\S+) -> (\\S+):");
        private static final Pattern MEMBER = Pattern.compile("\\s+(?:\\d+:\\d+:)?(\\S+) ([^\\s(]+)(\\((.*?)\\))?(?::\\d+)*(?::\\d+:\\d+)? -> (\\S+)");

        @Override
        public String id() {
            return "proguard";
        }

        @Override
        public String displayName() {
            return "ProGuard / R8";
        }

        @Override
        public boolean recognizes(String text) {
            return firstLine(text, CLASS);
        }

        @Override
        public Mappings read(String text) {
            List<String> lines = lines(text);
            // Types in member lines use the readable names, so those must all be known first.
            Mappings toObfuscated = new Mappings();
            for (String line : lines) {
                Matcher matcher = CLASS.matcher(line);
                if (matcher.matches()) {
                    toObfuscated.mapClass(matcher.group(1).replace('.', '/'), matcher.group(2).replace('.', '/'));
                }
            }
            Mappings mappings = new Mappings();
            String owner = null;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.isBlank() || line.stripLeading().startsWith("#")) {
                    continue;
                }
                Matcher type = CLASS.matcher(line);
                if (type.matches()) {
                    owner = type.group(2).replace('.', '/');
                    mappings.mapClass(owner, type.group(1).replace('.', '/'));
                    continue;
                }
                Matcher member = MEMBER.matcher(line);
                if (!member.matches() || owner == null) {
                    throw malformed(i, line);
                }
                String name = member.group(2);
                if (name.indexOf('.') >= 0) {
                    // Inlined from another class; the obfuscated class has no such member.
                    continue;
                }
                if (member.group(3) == null) {
                    mappings.mapField(owner, member.group(5), toObfuscated.mapDescriptor(descriptor(member.group(1))), name);
                } else if (!name.startsWith("<")) {
                    StringBuilder desc = new StringBuilder("(");
                    for (String argument : member.group(4).isBlank() ? new String[0] : member.group(4).split(",")) {
                        desc.append(toObfuscated.mapDescriptor(descriptor(argument.strip())));
                    }
                    desc.append(')').append(toObfuscated.mapDescriptor(descriptor(member.group(1))));
                    mappings.mapMethod(owner, member.group(5), desc.toString(), name);
                }
            }
            return mappings;
        }

        private static String descriptor(String type) {
            int dimensions = 0;
            while (type.endsWith("[]")) {
                type = type.substring(0, type.length() - 2);
                dimensions++;
            }
            String element = switch (type) {
                case "void" -> "V";
                case "boolean" -> "Z";
                case "byte" -> "B";
                case "char" -> "C";
                case "short" -> "S";
                case "int" -> "I";
                case "long" -> "J";
                case "float" -> "F";
                case "double" -> "D";
                default -> "L" + type.replace('.', '/') + ";";
            };
            return "[".repeat(dimensions) + element;
        }

        @Override
        public String write(Mappings mappings) {
            StringBuilder text = new StringBuilder();
            byOwner(mappings).forEach((owner, members) -> {
                text.append(Names.dotted(mappings.mapClass(owner))).append(" -> ").append(Names.dotted(owner)).append(":\n");
                for (Member member : members) {
                    String desc = mappings.mapDescriptor(member.desc());
                    if (member.isMethod()) {
                        List<String> arguments = new ArrayList<>();
                        for (Type argument : Type.getArgumentTypes(desc)) {
                            arguments.add(argument.getClassName());
                        }
                        text.append("    ").append(Type.getReturnType(desc).getClassName()).append(' ').append(newName(mappings, member))
                                .append('(').append(String.join(",", arguments)).append(") -> ").append(member.name()).append('\n');
                    } else {
                        text.append("    ").append(desc == null ? "java.lang.Object" : Type.getType(desc).getClassName()).append(' ')
                                .append(newName(mappings, member)).append(" -> ").append(member.name()).append('\n');
                    }
                }
            });
            return text.toString();
        }
    }

    private static final class Srg implements MappingFormat {
        private static final Pattern START = Pattern.compile("(PK|CL|FD|MD): ");

        @Override
        public String id() {
            return "srg";
        }

        @Override
        public String displayName() {
            return "SRG";
        }

        @Override
        public boolean recognizes(String text) {
            return firstLine(text, START);
        }

        @Override
        public Mappings read(String text) {
            Mappings mappings = new Mappings();
            List<String> lines = lines(text);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.isBlank() || line.startsWith("#") || line.startsWith("PK:")) {
                    continue;
                }
                String[] part = line.split(" ");
                int slash = part.length > 1 ? part[1].lastIndexOf('/') : -1;
                String to = part.length > 2 ? part[part.length == 5 && part[0].equals("MD:") ? 3 : part.length == 5 ? 3 : 2] : "";
                String simple = to.substring(to.lastIndexOf('/') + 1);
                if (part[0].equals("CL:") && part.length == 3) {
                    mappings.mapClass(part[1], part[2]);
                } else if (part[0].equals("FD:") && part.length == 3 && slash > 0) {
                    mappings.mapField(part[1].substring(0, slash), part[1].substring(slash + 1), null, simple);
                } else if (part[0].equals("FD:") && part.length == 5 && slash > 0) {
                    mappings.mapField(part[1].substring(0, slash), part[1].substring(slash + 1), part[2], simple);
                } else if (part[0].equals("MD:") && part.length == 5 && slash > 0) {
                    mappings.mapMethod(part[1].substring(0, slash), part[1].substring(slash + 1), part[2], simple);
                } else {
                    throw malformed(i, line);
                }
            }
            return mappings;
        }

        @Override
        public String write(Mappings mappings) {
            StringBuilder text = new StringBuilder();
            mappings.classes().forEach((from, to) -> text.append("CL: ").append(from).append(' ').append(to).append('\n'));
            mappings.fields().forEach((m, to) -> text.append("FD: ").append(m.owner()).append('/').append(m.name()).append(' ')
                    .append(mappings.mapClass(m.owner())).append('/').append(to).append('\n'));
            mappings.methods().forEach((m, to) -> text.append("MD: ").append(m.owner()).append('/').append(m.name()).append(' ').append(m.desc()).append(' ')
                    .append(mappings.mapClass(m.owner())).append('/').append(to).append(' ').append(mappings.mapDescriptor(m.desc())).append('\n'));
            return text.toString();
        }
    }

    private static final class Tsrg implements MappingFormat {
        private static final Pattern START = Pattern.compile("tsrg2 |[^\\s:]+ [^\\s:]+/[^\\s:]+$");

        @Override
        public String id() {
            return "tsrg";
        }

        @Override
        public String displayName() {
            return "TSRG and TSRG2";
        }

        @Override
        public boolean recognizes(String text) {
            return firstLine(text, START);
        }

        @Override
        public Mappings read(String text) {
            Mappings mappings = new Mappings();
            List<String> lines = lines(text);
            String owner = null;
            boolean second = text.startsWith("tsrg2 ");
            for (int i = second ? 1 : 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.isBlank() || line.startsWith("#") || line.startsWith("\t\t")) {
                    continue;
                }
                String[] part = line.strip().split(" ");
                String to = part[part.length - 1];
                if (!line.startsWith("\t")) {
                    // Only the second version has files with more than two names per class.
                    if (part.length < 2 || !second && part.length > 2) {
                        throw malformed(i, line);
                    }
                    owner = part[0];
                    if (!owner.endsWith("/")) {
                        mappings.mapClass(owner, to);
                    }
                } else if (owner != null && part.length >= 3 && part[1].startsWith("(")) {
                    mappings.mapMethod(owner, part[0], part[1], to);
                } else if (owner != null && part.length >= 2) {
                    boolean typed = second && part.length >= 3 && (part[1].endsWith(";") || part[1].matches("\\[*[ZBCSIJFD]"));
                    mappings.mapField(owner, part[0], typed ? part[1] : null, to);
                } else {
                    throw malformed(i, line);
                }
            }
            return mappings;
        }

        @Override
        public String write(Mappings mappings) {
            StringBuilder text = new StringBuilder();
            byOwner(mappings).forEach((owner, members) -> {
                text.append(owner).append(' ').append(mappings.mapClass(owner)).append('\n');
                for (Member member : members) {
                    text.append('\t').append(member.name()).append(member.isMethod() ? " " + member.desc() : "").append(' ')
                            .append(newName(mappings, member)).append('\n');
                }
            });
            return text.toString();
        }
    }
}
