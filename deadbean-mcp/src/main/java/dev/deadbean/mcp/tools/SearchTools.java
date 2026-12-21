package dev.deadbean.mcp.tools;

import static dev.deadbean.mcp.tools.Common.inWorkspace;
import static dev.deadbean.mcp.tools.Common.scope;
import static dev.deadbean.mcp.tools.Common.withMember;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.deadbean.Reports;
import dev.deadbean.analysis.CallGraph;
import dev.deadbean.plugin.Tool;
import dev.deadbean.query.BeanQuery;
import dev.deadbean.query.QueryException;
import dev.deadbean.search.SearchService;
import dev.deadbean.search.TextMatch;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;

/** Finding things and following how they are connected. */
final class SearchTools {
    private static final String LIMIT = "Most results to show; 100 by default";
    private static final String PACKAGE = "Only look in this package, class, or pattern such as com.example.**";
    private static final Pattern NUMBER_RANGE = Pattern.compile("(-?[\\w.]+)\\s*\\.\\.\\s*(-?[\\w.]+)");

    /** A call graph takes a while to build and is asked for repeatedly. */
    private record CachedGraph(long version, CallGraph graph) {
    }

    private static final Map<Workspace, CachedGraph> GRAPHS = Collections.synchronizedMap(new WeakHashMap<>());

    private SearchTools() {
    }

    static List<Tool> create() {
        return List.of(
                inWorkspace(Tool.named("search", "Searches the whole program for text: in string constants, in the names of classes, methods and fields, in what the code calls and accesses, "
                                + "and in other files. Without 'in' it looks everywhere")
                        .text("text", "What to look for. For numbers: 42, 0xFF or a range such as 1000..2000", true)
                        .choice("in", "strings: text constants. names: declared classes, methods and fields. references: used methods and fields, written owner.name. "
                                + "files: text files. numbers: number constants", false, "strings", "names", "references", "files", "numbers")
                        .choice("match", "contains (the default), exact, regex or glob", false, "contains", "exact", "regex", "glob")
                        .flag("case_sensitive", "Distinguish upper and lower case; off by default")
                        .text("package", PACKAGE, false)
                        .number("limit", LIMIT, false))
                        .readOnly()
                        .run(SearchTools::search),

                inWorkspace(Tool.named("query", "Finds classes, methods or fields by what they are and do, with a small query language. Examples: "
                                + "methods where calls ~ \"Runtime.exec\" and strings has \"cmd\" | classes where extends = \"java.lang.ClassLoader\" | "
                                + "methods where size > 300 and complexity > 20 | fields where type = \"java.lang.String\" and is static. The help topic query-language has all properties")
                        .text("query", "The query", true)
                        .text("package", PACKAGE, false)
                        .number("limit", LIMIT, false))
                        .readOnly()
                        .run(SearchTools::query),

                inWorkspace(withMember("usages", "Finds everything that uses a class, method or field: calls, accesses, subclasses, type mentions. "
                                + "A method name without parameters covers all overloads", false)
                        .text("package", PACKAGE, false)
                        .number("limit", LIMIT, false))
                        .readOnly()
                        .run(SearchTools::usages),

                inWorkspace(withMember("call_graph", "Follows calls over several steps: who calls a method, what it calls, or how one method leads to another. Overridden methods are included", true)
                        .choice("direction", "callers (the default) or callees", false, "callers", "callees")
                        .number("depth", "How many steps to follow; 3 by default", false)
                        .text("to", "Show the shortest chain of calls to this method instead, written com.example.Main.run()", false)
                        .number("limit", "Most methods to show; 200 by default", false))
                        .readOnly()
                        .run(SearchTools::callGraph));
    }

    private static Object search(Tool.Call call) {
        Workspace workspace = call.workspace();
        String text = call.text("text");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("Say what to look for");
        }
        int limit = Math.max(1, call.number("limit", 100));
        SearchService.Scope scope = scope(call);
        TextMatch match = TextMatch.parse(call.text("match", "contains"));
        String in = call.text("in", null);
        if ("numbers".equals(in)) {
            return Reports.hits(SearchService.numbers(workspace, numbers(text), scope, limit, call.work()));
        }
        Predicate<String> filter = match.compile(text, call.flag("case_sensitive", false));
        if (in != null) {
            return Reports.hits(search(workspace, in, filter, scope, limit, call.work()));
        }
        StringBuilder all = new StringBuilder();
        for (String place : List.of("names", "strings", "references", "files")) {
            SearchService.Results results = search(workspace, place, filter, scope, Math.max(1, limit / 3), call.work());
            if (results.total() > 0) {
                all.append("## ").append(Character.toUpperCase(place.charAt(0))).append(place.substring(1)).append('\n').append(Reports.hits(results)).append('\n');
            }
        }
        return all.isEmpty() ? "Nothing found." : all.toString();
    }

    private static SearchService.Results search(Workspace workspace, String in, Predicate<String> filter, SearchService.Scope scope, int limit, Work work) {
        return switch (in) {
            case "strings" -> SearchService.strings(workspace, filter, scope, limit, work);
            case "names" -> SearchService.declarations(workspace, filter, scope, limit, work);
            case "references" -> SearchService.references(workspace, filter, scope, limit, work);
            default -> SearchService.files(workspace, filter, true, limit, work);
        };
    }

    /** {@code 42}, {@code 0xFF}, {@code 3.14} or {@code 1000..2000} */
    static Predicate<Number> numbers(String text) {
        Matcher range = NUMBER_RANGE.matcher(text.strip());
        if (range.matches()) {
            double from = number(range.group(1));
            double to = number(range.group(2));
            return number -> number.doubleValue() >= from && number.doubleValue() <= to;
        }
        double wanted = number(text.strip());
        return number -> number.doubleValue() == wanted
                // 0xFFFFFFFF also means -1.
                || number instanceof Integer value && wanted == (value & 0xFFFFFFFFL);
    }

    private static double number(String text) {
        try {
            String plain = text.replace("_", "").replaceFirst("(?i)(?<!0x[0-9a-f]{0,16})[lfd]$", "");
            return plain.toLowerCase().matches("-?0x[0-9a-f]+") ? Long.decode(plain) : Double.parseDouble(plain);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + text + "' is not a number. Write 42, 0xFF or a range such as 1000..2000");
        }
    }

    private static Object query(Tool.Call call) {
        String text = call.text("query");
        try {
            return Reports.hits(BeanQuery.parse(text).run(call.workspace(), scope(call), Math.max(1, call.number("limit", 100)), call.work()));
        } catch (QueryException e) {
            throw Common.refused(Reports.queryError(text, e));
        }
    }

    private static Object usages(Tool.Call call) {
        Workspace workspace = call.workspace();
        int limit = Math.max(1, call.number("limit", 100));
        String member = call.text("member", null);
        Lookup.Target target = Lookup.find(workspace, call.text("class"), null);
        List<MemberInfo> members = target.member() != null ? List.of(target.member()) : member == null || member.isBlank() ? List.of() : Lookup.members(target.type(), member);
        if (members.isEmpty()) {
            if (member != null && !member.isBlank()) {
                // Explains what is wrong with the name.
                Lookup.member(target.type(), member);
            }
            return Reports.hits(SearchService.usagesOfClass(workspace, target.type().name(), scope(call), limit, call.work()));
        }
        StringBuilder text = new StringBuilder();
        for (MemberInfo info : members) {
            String heading = members.size() > 1 ? "## " + info.id() + "\n" : "";
            text.append(heading).append(Reports.hits(SearchService.usagesOfMember(workspace, target.type().name(), info.name(), info.desc(), scope(call), limit, call.work())));
        }
        return text.toString();
    }

    static CallGraph graph(Workspace workspace, Work work) {
        long version = workspace.version();
        CachedGraph cached = GRAPHS.get(workspace);
        if (cached == null || cached.version() != version) {
            cached = new CachedGraph(version, CallGraph.build(workspace, true, work));
            GRAPHS.put(workspace, cached);
        }
        return cached.graph();
    }

    private static Object callGraph(Tool.Call call) {
        Lookup.Target target = Common.method(call);
        CallGraph graph = graph(call.workspace(), call.work());
        CallGraph.Method start = new CallGraph.Method(target.type().name(), target.member().name(), target.member().desc());
        if (call.has("to")) {
            Lookup.Target end = Lookup.find(call.workspace(), call.text("to"), null);
            MemberInfo method = end.requireMethod();
            List<CallGraph.Method> path = graph.path(start, new CallGraph.Method(end.type().name(), method.name(), method.desc()));
            return path.isEmpty() ? "No chain of calls leads from " + target + " to " + end + ". Calls through reflection are not visible here."
                    : String.join("\n  -> ", path.stream().map(CallGraph.Method::toString).toList());
        }
        boolean incoming = !call.text("direction", "callers").equals("callees");
        int limit = Math.max(1, call.number("limit", 200));
        CallGraph.Tree tree = graph.tree(start, incoming, Math.clamp(call.number("depth", 3), 1, 20), limit);
        if (tree.children().isEmpty()) {
            return incoming ? "Nothing in the program calls " + target + ". It may be called by a framework or through reflection." : target + " calls nothing.";
        }
        return (incoming ? "Called by\n" : "Calls\n") + Reports.calls(tree);
    }
}
