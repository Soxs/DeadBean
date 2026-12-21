package dev.deadbean.mcp.tools;

import static dev.deadbean.mcp.tools.Common.inWorkspace;
import static dev.deadbean.mcp.tools.Common.withMember;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.deadbean.Reports;
import dev.deadbean.emulate.Emulator;
import dev.deadbean.emulate.Values;
import dev.deadbean.plugin.Tool;
import dev.deadbean.transform.TransformService;
import dev.deadbean.transform.Transformer;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassInfo;
import dev.deadbean.workspace.Lookup;
import dev.deadbean.workspace.MemberInfo;
import org.objectweb.asm.Type;

/** Cleaning up code, and running it safely. */
final class CodeTools {
    private static final int LONGEST_VALUE = 8_000;
    private static final JsonObject ARGUMENT_SETS = JsonParser.parseString("""
            {"type": "array", "description": "Call the method several times: a list with the arguments of each call. Useful for decrypting many strings at once",
            "items": {"type": "array", "items": {"type": "string"}}}""").getAsJsonObject();

    private CodeTools() {
    }

    static List<Tool> create() {
        return List.of(
                inWorkspace(Tool.named("deobfuscate", "Makes obfuscated code readable: decrypts strings, removes fake branches and exception handlers, undoes flattened control flow, "
                                + "computes constants, resolves hidden calls. Code that is fine already stays as it is. The help topic deobfuscation describes each pass")
                        .texts("passes", "Only these passes, such as decrypt-strings or unflatten. All recommended ones by default", false)
                        .text("package", "Only this package, class or pattern", false)
                        .flag("preview", "Only report what would change"))
                        .run(CodeTools::deobfuscate),

                inWorkspace(withMember("run_method", "Calls a method of the program in a safe emulator and returns the result, for example to decrypt a string or to see what a check returns. "
                                + "The code cannot reach files, the network or other programs", true)
                        .texts("arguments", "One text per parameter, as in Java: 42, true, 'x', \"text\", {1, 2}, null. Byte arrays also as hex:cafe or base64:yv4=", false)
                        .property("argument_sets", ARGUMENT_SETS, false)
                        .texts("constructor_arguments", "For instance methods: arguments for creating the object. Without them the simplest constructor is used", false)
                        .number("trace", "Also list up to this many executed instructions", false))
                        .readOnly()
                        .run(CodeTools::runMethod));
    }

    private static Object deobfuscate(Tool.Call call) {
        TransformService service = call.app().transformers();
        List<Transformer> passes = service.select(call.texts("passes"));
        TransformService.Result result = service.run(call.workspace(), passes, Common.scope(call), call.work());
        StringBuilder text = new StringBuilder(Reports.transforms(result, passes));
        if (result.changes().isEmpty()) {
            return text.toString();
        }
        text.append("\nMost changed:\n");
        result.changes().stream().sorted((a, b) -> Integer.compare(total(b), total(a))).limit(15)
                .forEach(change -> text.append("  ").append(Names.dotted(change.className())).append("  ").append(Reports.count(total(change), "change", "changes")).append('\n'));
        if (call.flag("preview", false)) {
            return text.append("\nNothing was changed yet.").toString();
        }
        result.apply(call.workspace());
        return text.toString();
    }

    private static int total(TransformService.ClassChange change) {
        return change.counts().values().stream().mapToInt(Integer::intValue).sum();
    }

    private static Object runMethod(Tool.Call call) {
        Lookup.Target target = Common.method(call);
        MemberInfo method = target.member();
        if (method.codeLength() == 0) {
            throw new IllegalArgumentException(target + " has no code that could be run");
        }
        Emulator emulator = new Emulator(call.workspace(), Emulator.Limits.DEFAULT);
        StringBuilder text = new StringBuilder();
        Object receiver = method.isStatic() || method.name().equals("<init>") ? null : receiver(call, emulator, target, text);
        emulator.setTraceLimit(Math.clamp(call.number("trace", 0), 0, 5_000));
        List<List<String>> sets = new ArrayList<>();
        if (call.arguments().get("argument_sets") instanceof JsonArray several) {
            for (JsonElement set : several) {
                sets.add(set instanceof JsonArray one ? one.asList().stream().map(item -> item.isJsonPrimitive() ? item.getAsString() : item.toString()).toList()
                        : List.of(set.getAsString()));
            }
        } else {
            sets.add(call.texts("arguments"));
        }
        for (List<String> set : sets) {
            call.work().check();
            Emulator.Outcome outcome = emulator.call(target.type().name(), method.name(), method.desc(), receiver, arguments(method.desc(), set, target.toString()));
            if (sets.size() == 1) {
                text.append(Reports.outcome(outcome, method.desc(), LONGEST_VALUE));
            } else {
                String result = Reports.outcome(outcome, method.desc(), LONGEST_VALUE).lines().findFirst().orElse("").replaceFirst("^It returned ", "");
                text.append(String.join(", ", set)).append("  ->  ").append(result).append('\n');
            }
        }
        return text.toString();
    }

    private static List<Object> arguments(String desc, List<String> texts, String what) {
        Type[] types = Type.getArgumentTypes(desc);
        if (types.length != texts.size()) {
            throw new IllegalArgumentException(what + " takes " + Reports.count(types.length, "argument", "arguments")
                    + (types.length == 0 ? "" : " (" + String.join(", ", List.of(types).stream().map(Type::getClassName).toList()) + ")") + ", but got " + texts.size());
        }
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < types.length; i++) {
            values.add(Values.parse(texts.get(i), types[i]));
        }
        return values;
    }

    /** Creates the object an instance method is called on. */
    private static Object receiver(Tool.Call call, Emulator emulator, Lookup.Target target, StringBuilder notes) {
        ClassInfo info = target.type().info();
        List<String> texts = call.texts("constructor_arguments");
        List<MemberInfo> constructors = info.methods().stream().filter(method -> method.name().equals("<init>") && Type.getArgumentTypes(method.desc()).length == texts.size()).toList();
        IllegalArgumentException problem = null;
        for (MemberInfo constructor : constructors) {
            try {
                Emulator.Outcome outcome = emulator.construct(info.name(), constructor.desc(), arguments(constructor.desc(), texts, "The constructor"));
                if (outcome.returned()) {
                    return outcome.value();
                }
                problem = new IllegalArgumentException("The constructor did not finish. " + Reports.outcome(outcome, constructor.desc(), 500).lines().findFirst().orElse(""));
            } catch (IllegalArgumentException e) {
                problem = e;
            }
        }
        if (!texts.isEmpty()) {
            throw problem != null ? problem : new IllegalArgumentException(Names.dotted(info.name()) + " has no constructor with " + Reports.count(texts.size(), "argument", "arguments"));
        }
        notes.append("note: the object was created without running a constructor, so its fields are empty")
                .append(problem == null ? "" : " (" + problem.getMessage() + ")").append(". Pass constructor_arguments to change that.\n");
        return null;
    }
}
