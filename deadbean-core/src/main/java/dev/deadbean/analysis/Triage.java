package dev.deadbean.analysis;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.deadbean.archive.ZipImage;
import dev.deadbean.classfile.RawClass;
import dev.deadbean.mapping.NameGenerator;
import dev.deadbean.search.Hit;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Names;
import dev.deadbean.util.Parallel;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;
import org.objectweb.asm.Opcodes;

/** A first look at an unknown program: what it is, where it starts, what it can do and how it is protected. */
public final class Triage {
    /** @param evidence places in the code, at most a handful */
    public record Finding(String title, String explanation, int count, List<Hit> evidence) {
    }

    /**
     * @param facts        name, size, hashes and similar, in display order
     * @param entryPoints  classes or methods where execution can start
     * @param capabilities what the code is able to do
     * @param indicators   addresses, paths and commands found in strings, by kind
     * @param protection   signs of obfuscation and tricks against tools
     */
    public record Report(Map<String, String> facts, List<String> entryPoints, List<Finding> capabilities,
                         Map<String, List<String>> indicators, List<Finding> protection) {
        /** The report as Markdown. */
        public String toMarkdown() {
            StringBuilder text = new StringBuilder("# ").append(facts.getOrDefault("Name", "Overview")).append("\n\n");
            // The name is the heading already.
            facts.entrySet().stream().filter(fact -> !fact.getKey().equals("Name")).forEach(fact -> text.append("- **").append(fact.getKey()).append(":** ").append(fact.getValue()).append('\n'));
            section(text, "Where it starts", entryPoints);
            findings(text, "What it can do", capabilities);
            if (!indicators.isEmpty()) {
                text.append("\n## Notable strings\n");
                indicators.forEach((kind, values) -> {
                    text.append("\n**").append(kind).append("**\n");
                    values.stream().limit(15).forEach(value -> text.append("- `").append(value.replace("`", "'")).append("`\n"));
                    if (values.size() > 15) {
                        text.append("- and ").append(values.size() - 15).append(" more\n");
                    }
                });
            }
            findings(text, "Protection", protection);
            return text.toString();
        }

        private static void section(StringBuilder text, String title, List<String> items) {
            if (!items.isEmpty()) {
                text.append("\n## ").append(title).append('\n');
                items.stream().limit(25).forEach(item -> text.append("- ").append(item).append('\n'));
                if (items.size() > 25) {
                    text.append("- and ").append(items.size() - 25).append(" more\n");
                }
            }
        }

        private static void findings(StringBuilder text, String title, List<Finding> findings) {
            if (!findings.isEmpty()) {
                text.append("\n## ").append(title).append('\n');
                for (Finding finding : findings) {
                    text.append("- **").append(finding.title()).append("**");
                    if (finding.count() > 0) {
                        text.append(" (").append(finding.count()).append(')');
                    }
                    text.append(": ").append(finding.explanation());
                    if (!finding.evidence().isEmpty()) {
                        text.append("\n  - ").append(String.join("\n  - ", finding.evidence().stream().limit(3).map(hit -> "`" + hit.location() + "`"
                                + (hit.text().isEmpty() ? "" : " uses `" + hit.text().replace("`", "'") + "`")).toList()));
                    }
                    text.append('\n');
                }
            }
        }
    }

    private record Capability(String title, String explanation, Pattern reference) {
    }

    private static final List<Capability> CAPABILITIES = List.of(
            capability("Starts other programs", "runs commands on the machine", "java\\.lang\\.(Runtime\\.exec|ProcessBuilder\\.start)"),
            capability("Loads code at run time", "turns bytes or downloads into running classes", "java\\.lang\\.ClassLoader\\.defineClass|java\\.lang\\.invoke\\.MethodHandles\\$Lookup\\.define|java\\.net\\.URLClassLoader\\.<init>"),
            capability("Uses native code", "calls into libraries outside the JVM", "java\\.lang\\.(System|Runtime)\\.load(Library)?$|com\\.sun\\.jna\\."),
            capability("Uses the network", "opens connections or listens for them", "java\\.net\\.(Socket|ServerSocket|DatagramSocket|URL\\.open|HttpURLConnection|http\\.HttpClient)|java\\.nio\\.channels\\.(Server)?SocketChannel|okhttp3\\.OkHttpClient|org\\.apache\\.http"),
            capability("Changes files", "writes, moves or deletes files", "java\\.io\\.(FileOutputStream|FileWriter|RandomAccessFile)\\.<init>|java\\.io\\.File\\.(delete|renameTo|mkdir)|java\\.nio\\.file\\.Files\\.(write|delete|move|copy|new(Buffered|Output))"),
            capability("Reads files", "opens files for reading", "java\\.io\\.(FileInputStream|FileReader)\\.<init>|java\\.nio\\.file\\.Files\\.(read|lines|walk|list|newInput|newBufferedReader)"),
            capability("Uses reflection", "finds and calls code by name, which hides what is used", "java\\.lang\\.reflect\\.(Method\\.invoke|Field\\.set|Constructor\\.newInstance)|java\\.lang\\.Class\\.(forName|getDeclared)"),
            capability("Encrypts or decrypts", "uses the platform's cryptography", "javax\\.crypto\\.(Cipher|Mac|SecretKeyFactory)\\."),
            capability("Unpacks serialized objects", "a common way in for attackers when the data is not trusted", "java\\.io\\.ObjectInputStream\\.readObject"),
            capability("Looks up names remotely", "JNDI lookups can load code from elsewhere", "javax\\.naming\\.(Initial)?Context\\.lookup"),
            capability("Runs scripts", "evaluates code in a scripting language", "javax\\.script\\.ScriptEngine\\.eval"),
            capability("Watches or controls the desktop", "takes screenshots, moves the mouse or reads the clipboard", "java\\.awt\\.Robot\\.|java\\.awt\\.datatransfer\\.Clipboard\\.|com\\.github\\.kwhat\\.jnativehook"),
            capability("Changes running programs", "attaches to JVMs or rewrites loaded classes", "com\\.sun\\.tools\\.attach\\.VirtualMachine\\.|java\\.lang\\.instrument\\.Instrumentation\\."),
            capability("Bypasses the JVM's safety", "reads and writes memory directly", "(sun\\.misc|jdk\\.internal\\.misc)\\.Unsafe\\."),
            capability("Collects system details", "asks for user name, host name or hardware", "java\\.net\\.(InetAddress\\.getLocalHost|NetworkInterface\\.)|java\\.lang\\.System\\.getenv"),
            capability("Uses a database", "talks to a database", "java\\.sql\\.DriverManager\\.getConnection|java\\.sql\\.Connection\\."));

    private static final Map<String, Pattern> INDICATORS = new LinkedHashMap<>();

    static {
        INDICATORS.put("Webhooks and bot tokens", Pattern.compile("https?://(?:\\w+\\.)?(?:discord(?:app)?\\.com/api/webhooks|hooks\\.slack\\.com)/\\S+|\\b\\d{8,10}:[A-Za-z0-9_-]{35}\\b"));
        INDICATORS.put("Web addresses", Pattern.compile("\\b(?:https?|wss?|ftp)://[^\\s\"'<>{}|\\\\^`]{4,200}"));
        INDICATORS.put("IP addresses", Pattern.compile("(?<![\\d.])(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?::\\d{2,5})?(?![\\d.])"));
        INDICATORS.put("Registry and autostart", Pattern.compile("(?i)(?:HKEY_|HKLM|HKCU)[\\w\\\\ ]+|\\\\CurrentVersion\\\\Run\\S*|Start Menu\\\\Programs\\\\Startup|/etc/(?:cron|init)\\S*|LaunchAgents"));
        INDICATORS.put("Commands", Pattern.compile("(?i)\\b(?:cmd(?:\\.exe)?\\s*/c|powershell|/bin/(?:ba)?sh|schtasks|taskkill|reg add|netsh|curl |wget |chmod )[^\\n]{0,120}"));
        INDICATORS.put("Sensitive places", Pattern.compile("(?i)(?:Login Data|Local Storage.{0,3}leveldb|\\.ssh/|wallet\\.dat|\\.minecraft|launcher_accounts|Cookies$|\\.aws/credentials)"));
    }

    private record Fingerprint(String name, Pattern pattern) {
    }

    /** Traces that protection tools leave in names, strings and files. */
    private static final List<Fingerprint> PROTECTORS = List.of(
            new Fingerprint("Allatori", Pattern.compile("(?i)allatori")),
            new Fingerprint("Zelix KlassMaster", Pattern.compile("(?i)zelix|\\bZKM\\d")),
            new Fingerprint("ProGuard", Pattern.compile("(?i)META-INF/proguard|Created-By: .*ProGuard|\\bproguard\\.")),
            new Fingerprint("R8", Pattern.compile("~~R8\\{")),
            new Fingerprint("yGuard", Pattern.compile("(?i)yguard")),
            new Fingerprint("DashO", Pattern.compile("(?i)dasho|preemptive")),
            new Fingerprint("Stringer", Pattern.compile("(?i)licel/stringer|com\\.licel")),
            new Fingerprint("Skidfuscator", Pattern.compile("(?i)skidfuscator")),
            new Fingerprint("Radon", Pattern.compile("(?i)\\bradon obfuscator|ItzSomebody")),
            new Fingerprint("Obfuscator by superblaubeere27", Pattern.compile("(?i)superblaubeere27|sb27")),
            new Fingerprint("Bozar", Pattern.compile("(?i)bozar")),
            new Fingerprint("Paramorphism", Pattern.compile("(?i)paramorphism")));

    private Triage() {
    }

    private static Capability capability(String title, String explanation, String pattern) {
        return new Capability(title, explanation, Pattern.compile("^(?:" + pattern + ")"));
    }

    public static Report of(Workspace workspace, Work work) {
        List<ClassFacts> facts = Parallel.map(workspace.classes(false), work, "Looking at classes", ClassFacts::of);
        return new Report(facts(workspace), entryPoints(workspace), capabilities(facts), indicators(workspace, facts), protection(workspace, facts));
    }

    // ---- identity

    private static Map<String, String> facts(Workspace workspace) {
        Map<String, String> facts = new LinkedHashMap<>();
        Container primary = workspace.primary();
        facts.put("Name", primary.name());
        if (primary.origin() != null && Files.isRegularFile(primary.origin())) {
            try {
                byte[] bytes = Files.readAllBytes(primary.origin());
                facts.put("Size", String.format(Locale.ROOT, "%,d bytes", bytes.length));
                facts.put("SHA-256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
            } catch (IOException | NoSuchAlgorithmException e) {
                // The file may have been moved since it was opened.
            }
        }
        int classes = primary.classes().size();
        facts.put("Content", classes + (classes == 1 ? " class, " : " classes, ") + primary.files().size() + " other files"
                + (workspace.embedded().isEmpty() ? "" : ", " + workspace.embedded().size() + " archives inside"));
        TreeMap<Integer, Integer> versions = new TreeMap<>();
        primary.classes().values().forEach(entry -> versions.merge(entry.info().major(), 1, Integer::sum));
        if (!versions.isEmpty()) {
            String oldest = RawClass.javaVersion(versions.firstKey());
            String newest = RawClass.javaVersion(versions.lastKey());
            facts.put("Java version", oldest.equals(newest) ? newest : newest + " (some classes are for " + oldest + ")");
        }
        Manifest manifest = manifest(primary);
        if (manifest != null) {
            for (String name : List.of("Implementation-Title", "Implementation-Version", "Implementation-Vendor", "Created-By", "Build-Jdk-Spec", "Built-By")) {
                String value = manifest.getMainAttributes().getValue(name);
                if (value != null && !value.isBlank()) {
                    facts.put(name.replace('-', ' '), value.strip());
                }
            }
        }
        long signatures = primary.entries().keySet().stream().filter(path -> path.toUpperCase(Locale.ROOT).matches("META-INF/[^/]+\\.(RSA|DSA|EC)")).count();
        if (signatures > 0) {
            facts.put("Signed", "yes; saving changes removes the signature");
        }
        return facts;
    }

    private static Manifest manifest(Container container) {
        Entry entry = container.entry("META-INF/MANIFEST.MF");
        if (entry == null) {
            return null;
        }
        try {
            return new Manifest(new ByteArrayInputStream(entry.bytes()));
        } catch (IOException e) {
            return null;
        }
    }

    private static List<String> entryPoints(Workspace workspace) {
        List<String> found = new ArrayList<>();
        Manifest manifest = manifest(workspace.primary());
        if (manifest != null) {
            Attributes attributes = manifest.getMainAttributes();
            for (String name : List.of("Main-Class", "Start-Class", "Launch-Entry-Point", "Premain-Class", "Agent-Class")) {
                String value = attributes.getValue(name);
                if (value != null) {
                    found.add("`" + value.strip() + "` (" + name + " in the manifest)");
                }
            }
        }
        for (FileEntry file : workspace.primary().files()) {
            String path = file.path();
            if (path.matches("(plugin|bungee|paper-plugin|velocity-plugin)\\.(yml|json)|fabric\\.mod\\.json|quilt\\.mod\\.json")) {
                String text = file.text();
                Matcher matcher = Pattern.compile("(?m)^main:\\s*['\"]?([\\w.$]+)|\"main\"\\s*:\\s*\\[?\\s*\"([\\w.$:]+)\"").matcher(text == null ? "" : text);
                while (matcher.find()) {
                    found.add("`" + (matcher.group(1) != null ? matcher.group(1) : matcher.group(2)) + "` (" + path + ")");
                }
            }
        }
        for (ClassEntry entry : workspace.classes(false)) {
            if (entry.info().method("main", "([Ljava/lang/String;)V") != null
                    && (entry.info().method("main", "([Ljava/lang/String;)V").access() & Opcodes.ACC_STATIC) != 0) {
                String name = "`" + Names.dotted(entry.name()) + "`";
                if (found.stream().noneMatch(known -> known.startsWith(name))) {
                    found.add(name + " (has a main method)");
                }
            }
        }
        return found;
    }

    // ---- abilities

    private static List<Finding> capabilities(List<ClassFacts> classes) {
        List<Finding> findings = new ArrayList<>();
        for (Capability capability : CAPABILITIES) {
            List<Hit> evidence = new ArrayList<>();
            int count = 0;
            for (ClassFacts facts : classes) {
                for (ClassFacts.Body body : facts.bodies()) {
                    for (ClassFacts.Fact fact : body.facts()) {
                        boolean isCall = fact.kind() == ClassFacts.Kind.CALL || fact.kind() == ClassFacts.Kind.HANDLE;
                        if (isCall && fact.owner().indexOf('/') > 0 && capability.reference().matcher(Names.dotted(fact.owner()) + "." + fact.name()).find()) {
                            count++;
                            if (evidence.size() < 10) {
                                evidence.add(new Hit(facts.entry().name(), body.member().id(), fact.instruction(), fact.line(), "call",
                                        Names.dotted(fact.owner()) + "." + fact.name()));
                            }
                        }
                    }
                }
            }
            if (count > 0) {
                findings.add(new Finding(capability.title(), capability.explanation(), count, evidence));
            }
        }
        return findings;
    }

    private static Map<String, List<String>> indicators(Workspace workspace, List<ClassFacts> classes) {
        Map<String, TreeSet<String>> found = new LinkedHashMap<>();
        INDICATORS.keySet().forEach(kind -> found.put(kind, new TreeSet<>()));
        for (ClassFacts facts : classes) {
            for (ClassFacts.Body body : facts.bodies()) {
                for (ClassFacts.Fact fact : body.facts()) {
                    if (fact.kind() == ClassFacts.Kind.STRING) {
                        collect((String) fact.value(), found);
                    }
                }
            }
        }
        for (FileEntry file : workspace.primary().files()) {
            if (file.path().matches("(?i).*\\.(properties|ya?ml|json|xml|txt|conf|cfg|ini|toml)") && !file.path().startsWith("META-INF/maven/")) {
                String text = file.bytes().length > 1 << 20 ? null : file.text();
                if (text != null) {
                    collect(text, found);
                }
            }
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        found.forEach((kind, values) -> {
            if (!values.isEmpty()) {
                result.put(kind, List.copyOf(values));
            }
        });
        return result;
    }

    private static void collect(String text, Map<String, TreeSet<String>> found) {
        INDICATORS.forEach((kind, pattern) -> {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                String value = matcher.group().strip();
                boolean boring = kind.equals("Web addresses") && value.matches("https?://(www\\.)?(w3\\.org|apache\\.org|xml\\.org|java\\.sun\\.com|xmlpull\\.org|xmlns\\.).*")
                        || kind.equals("IP addresses") && value.matches("(\\d\\.){3}\\d|127\\..*|0\\..*|255\\..*");
                if (!boring) {
                    found.get(kind).add(value);
                }
            }
        });
    }

    // ---- protection

    private static List<Finding> protection(Workspace workspace, List<ClassFacts> classes) {
        List<Finding> findings = new ArrayList<>();
        int obfuscated = 0;
        int withLines = 0;
        int withCode = 0;
        List<Hit> customCalls = new ArrayList<>();
        int customCallCount = 0;
        List<Hit> damaged = new ArrayList<>();
        for (ClassFacts facts : classes) {
            String simple = Names.simple(facts.info().name());
            String own = simple.substring(simple.lastIndexOf('$') + 1);
            if (!own.isEmpty() && !own.chars().allMatch(Character::isDigit) && NameGenerator.isObfuscated(own)) {
                obfuscated++;
            }
            boolean code = false;
            boolean lines = false;
            for (ClassFacts.Body body : facts.bodies()) {
                code |= body.instructions() > 3;
                for (ClassFacts.Fact fact : body.facts()) {
                    lines |= fact.line() > 0;
                    boolean isHandle = fact.kind() == ClassFacts.Kind.HANDLE && fact.desc() != null && fact.desc().startsWith("(Ljava/lang/invoke/MethodHandles$Lookup;");
                    if (isHandle) {
                        customCallCount++;
                        if (customCalls.size() < 5) {
                            customCalls.add(new Hit(facts.entry().name(), body.member().id(), fact.instruction(), fact.line(), "invokedynamic", Names.dotted(fact.owner()) + "." + fact.name()));
                        }
                    }
                }
            }
            withCode += code ? 1 : 0;
            withLines += lines ? 1 : 0;
            if (!facts.entry().repairs().isEmpty() || !facts.entry().isReadable()) {
                damaged.add(new Hit(facts.entry().name(), null, -1, -1, "class", Names.preview(facts.entry().repairs(), 3)));
            }
        }
        for (Fingerprint protector : PROTECTORS) {
            String trace = findTrace(workspace, classes, protector.pattern());
            if (trace != null) {
                findings.add(new Finding(protector.name(), "left its name behind in " + trace, 0, List.of()));
            }
        }
        int percent = classes.isEmpty() ? 0 : obfuscated * 100 / classes.size();
        if (percent >= 10) {
            findings.add(new Finding("Renamed classes", percent + "% of the class names look made up by an obfuscator; auto-rename can help", obfuscated, List.of()));
        }
        if (withCode > 5 && withLines * 10 < withCode) {
            findings.add(new Finding("No line numbers", "debug information was removed, so stack traces and variable names are missing", 0, List.of()));
        }
        if (customCallCount > 0) {
            findings.add(new Finding("Hidden calls", "calls go through the program's own bootstrap methods; the resolve-calls pass can replace them", customCallCount, customCalls));
        }
        if (!damaged.isEmpty()) {
            findings.add(new Finding("Classes built to break tools", "contain malformed data that the JVM ignores; DeadBean reads them without it", damaged.size(), damaged));
        }
        List<Hit> disguised = new ArrayList<>();
        for (FileEntry file : workspace.primary().files()) {
            byte[] bytes = file.path().endsWith(".class") ? new byte[0] : file.bytes();
            boolean nestedArchive = ZipImage.looksLikeZip(bytes) && !file.path().toLowerCase(Locale.ROOT).matches(".*\\.(jar|zip|war|aar|docx|xlsx|pptx|odt)");
            if (RawClass.looksLikeClass(bytes) || nestedArchive) {
                disguised.add(new Hit(file.path(), null, -1, -1, "file", nestedArchive ? "an archive" : "a class file"));
            }
        }
        if (!disguised.isEmpty()) {
            findings.add(new Finding("Disguised files", "code is stored under names that do not say so", disguised.size(), disguised));
        }
        for (String note : workspace.primary().notes()) {
            findings.add(new Finding("Unusual archive", note, 0, List.of()));
        }
        return findings;
    }

    private static String findTrace(Workspace workspace, List<ClassFacts> classes, Pattern pattern) {
        for (String path : workspace.primary().entries().keySet()) {
            if (pattern.matcher(path).find()) {
                return path;
            }
        }
        Entry manifest = workspace.primary().entry("META-INF/MANIFEST.MF");
        if (manifest instanceof FileEntry file && file.text() != null && pattern.matcher(file.text()).find()) {
            return "the manifest";
        }
        for (ClassFacts facts : classes) {
            String source = facts.info().sourceFile();
            if (source != null && pattern.matcher(source).find()) {
                return "the source name of " + Names.dotted(facts.info().name());
            }
            for (ClassFacts.Body body : facts.bodies()) {
                if (body.member() != null && pattern.matcher(body.member().name()).find()) {
                    return "a member of " + Names.dotted(facts.info().name());
                }
            }
        }
        return null;
    }
}
