package dev.deadbean.decompile;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.deadbean.classfile.ConstantPool;
import dev.deadbean.source.JavaLexer;
import dev.deadbean.source.JavaLexer.Token;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.ClassInfo;
import dev.deadbean.workspace.MemberInfo;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Links names in Java source to classes and members for engines that do not report them.
 *
 * <p>Resolving Java properly needs a compiler. This uses a shortcut that is nearly as good for decompiled code:
 * everything the source mentions must also be in the constant pools of the classes it came from, so each name has
 * only a handful of candidates, usually one.
 */
final class SymbolIndexer {
    private record Reference(String owner, String name, String desc) {
    }

    /** A class body in the source. The name is null for anonymous classes. */
    private record Body(String name, int depth) {
    }

    private final List<Token> tokens;
    private final Decompiler.ClassSource classes;
    private final String outermost;
    private final Map<String, String> simpleNames = new HashMap<>();
    private final Map<String, Set<Reference>> methods = new HashMap<>();
    private final Map<String, Set<Reference>> fields = new HashMap<>();
    private final List<Symbol> symbols = new ArrayList<>();
    private final Deque<Body> bodies = new ArrayDeque<>();
    private final Set<String> variables = new HashSet<>();

    private SymbolIndexer(String text, String outermost, Decompiler.ClassSource classes) {
        this.tokens = JavaLexer.tokenize(text).stream().filter(token -> token.kind() != JavaLexer.Kind.COMMENT).toList();
        this.outermost = outermost;
        this.classes = classes;
    }

    static List<Symbol> index(String text, String outermost, Set<String> family, Decompiler.ClassSource classes) {
        SymbolIndexer indexer = new SymbolIndexer(text, outermost, classes);
        for (String name : family) {
            ClassEntry entry = classes.entry(name);
            if (entry != null) {
                indexer.collect(entry);
            }
        }
        // The classes in this file win over same-named ones elsewhere.
        for (String name : family) {
            indexer.learn(name, true);
        }
        indexer.walk();
        return Decompilation.sorted(indexer.symbols);
    }

    // ---- what the classes mention

    private void collect(ClassEntry entry) {
        ConstantPool pool = entry.raw().pool();
        for (ConstantPool.Item item : pool.items()) {
            switch (item.tag()) {
                case CLASS -> learnType(pool.utf8(item.first()));
                case FIELD, METHOD, INTERFACE_METHOD -> {
                    String owner = pool.className(item.first());
                    ConstantPool.Item signature = pool.get(item.second());
                    if (owner != null && signature != null && signature.tag() == ConstantPool.Tag.NAME_AND_TYPE) {
                        String name = pool.utf8(signature.first());
                        String desc = pool.utf8(signature.second());
                        if (name != null && desc != null) {
                            add(item.tag() == ConstantPool.Tag.FIELD ? fields : methods, owner, name, desc);
                        }
                    }
                }
                default -> {
                }
            }
        }
        ClassInfo info = entry.info();
        for (MemberInfo field : info.fields()) {
            add(fields, info.name(), field.name(), field.desc());
        }
        for (MemberInfo method : info.methods()) {
            add(methods, info.name(), method.name(), method.desc());
            method.exceptions().forEach(this::learnType);
        }
    }

    private void add(Map<String, Set<Reference>> index, String owner, String name, String desc) {
        index.computeIfAbsent(name, k -> new LinkedHashSet<>()).add(new Reference(owner, name, desc));
        learnDescriptor(desc);
    }

    private void learnType(String name) {
        if (name == null) {
            return;
        }
        if (name.startsWith("[")) {
            learnDescriptor(name);
        } else {
            learn(name, false);
        }
    }

    private void learnDescriptor(String desc) {
        int start = desc.indexOf('L');
        while (start >= 0) {
            int end = desc.indexOf(';', start);
            if (end < 0) {
                return;
            }
            learn(desc.substring(start + 1, end), false);
            start = desc.indexOf('L', end);
        }
    }

    private void learn(String internalName, boolean preferred) {
        String simple = Names.simple(internalName);
        remember(simple, internalName, preferred);
        int dollar = simple.lastIndexOf('$');
        if (dollar > 0 && dollar < simple.length() - 1) {
            remember(simple.substring(dollar + 1), internalName, preferred);
        }
    }

    private void remember(String simple, String internalName, boolean preferred) {
        if (preferred) {
            simpleNames.put(simple, internalName);
        } else {
            simpleNames.putIfAbsent(simple, internalName);
        }
    }

    // ---- reading the source

    private Token at(int index) {
        return index >= 0 && index < tokens.size() ? tokens.get(index) : new Token(JavaLexer.Kind.SYMBOL, 0, 0, "");
    }

    private boolean isWord(int index) {
        return at(index).kind() == JavaLexer.Kind.WORD && !Names.isKeyword(at(index).text());
    }

    private void walk() {
        int depth = 0;
        String pendingClass = null;
        boolean pendingAnonymous = false;
        Deque<Boolean> parentheses = new ArrayDeque<>();
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.is("import") && depth == 0) {
                i = readImport(i);
            } else if (token.is("package") && depth == 0) {
                while (i < tokens.size() && !at(i).is(";")) {
                    i++;
                }
            } else if (token.is("(")) {
                parentheses.push(isCreation(i));
                pendingAnonymous = false;
            } else if (token.is(")")) {
                pendingAnonymous = !parentheses.isEmpty() && parentheses.pop();
            } else if (token.is("{")) {
                depth++;
                if (pendingClass != null) {
                    bodies.push(new Body(pendingClass, depth));
                    pendingClass = null;
                } else if (pendingAnonymous) {
                    bodies.push(new Body(null, depth));
                }
                pendingAnonymous = false;
            } else if (token.is("}")) {
                if (!bodies.isEmpty() && bodies.peek().depth() == depth) {
                    bodies.pop();
                }
                depth--;
            } else if (isClassKeyword(i) && isWord(i + 1)) {
                pendingClass = declaredClass(at(i + 1).text());
                add(at(i + 1), Symbol.Kind.CLASS, true, pendingClass, null, null);
                i++;
            } else if (isWord(i)) {
                pendingAnonymous = false;
                boolean inClassBody = !bodies.isEmpty() && bodies.peek().depth() == depth && parentheses.isEmpty();
                readName(i, inClassBody);
            }
        }
    }

    private boolean isClassKeyword(int i) {
        Token token = at(i);
        if (token.is("class")) {
            return !at(i - 1).is(".");
        }
        if (token.is("interface") || token.is("enum")) {
            return true;
        }
        return token.is("record") && isWord(i + 1) && (at(i + 2).is("(") || at(i + 2).is("<")) && !at(i - 1).is(".") && !at(i - 1).is("=");
    }

    /** Whether the parenthesis at the index belongs to {@code new Something(}. */
    private boolean isCreation(int i) {
        int back = i - 1;
        if (at(back).is(">")) {
            int nested = 0;
            do {
                nested += at(back).is(">") ? 1 : at(back).is("<") ? -1 : 0;
                back--;
            } while (nested > 0 && back > 0);
        }
        while (isWord(back) && at(back - 1).is(".")) {
            back -= 2;
        }
        return isWord(back) && at(back - 1).is("new");
    }

    private String declaredClass(String simple) {
        String outer = null;
        for (Body body : bodies) {
            if (body.name() != null) {
                outer = body.name();
                break;
            }
        }
        if (outer == null) {
            return Names.simple(outermost).equals(simple) ? outermost : simpleNames.getOrDefault(simple, outermost);
        }
        String nested = outer + '$' + simple;
        return classes.entry(nested) != null ? nested : simpleNames.getOrDefault(simple, nested);
    }

    /** Learns an import and returns the index of its semicolon. */
    private int readImport(int i) {
        int index = i + 1;
        boolean isStatic = at(index).is("static");
        if (isStatic) {
            index++;
        }
        List<Token> parts = new ArrayList<>();
        while (index < tokens.size() && !at(index).is(";")) {
            if (at(index).kind() == JavaLexer.Kind.WORD) {
                parts.add(at(index));
            }
            index++;
        }
        int count = isStatic ? parts.size() - 1 : parts.size();
        if (count > 0) {
            String name = resolveQualified(parts.subList(0, count));
            if (name != null) {
                Token last = parts.get(count - 1);
                simpleNames.put(last.text(), name);
                add(last, Symbol.Kind.CLASS, false, name, null, null);
            }
        }
        return index;
    }

    /** Finds which dots separate packages and which nested classes. */
    private String resolveQualified(List<Token> parts) {
        for (int nested = 0; nested < parts.size(); nested++) {
            StringBuilder name = new StringBuilder();
            for (int i = 0; i < parts.size(); i++) {
                name.append(i == 0 ? "" : i >= parts.size() - nested ? "$" : "/").append(parts.get(i).text());
            }
            if (classes.entry(name.toString()) != null) {
                return name.toString();
            }
        }
        return null;
    }

    private void readName(int i, boolean inClassBody) {
        Token token = at(i);
        String text = token.text();
        Token before = at(i - 1);
        Token after = at(i + 1);
        boolean qualified = before.is(".") || before.is("::");
        String self = bodies.isEmpty() ? outermost : bodies.peek().name();
        String scope = self == null ? outermost : self;

        if (after.is("(")) {
            boolean creation = before.is("new") || before.is("@");
            if (inClassBody && self != null && !qualified && !creation && declareMember(i, self)) {
                return;
            }
            Reference target = creation ? null : pick(methods.get(text), i, countArguments(i + 1), qualified, self);
            if (target != null) {
                add(token, Symbol.Kind.METHOD, false, target.owner(), text, target.desc());
            } else {
                addClass(token);
            }
            return;
        }
        if (inClassBody && self != null && !qualified) {
            ClassEntry entry = classes.entry(self);
            MemberInfo field = entry == null ? null : entry.info().field(text, null);
            boolean ends = after.is(";") || after.is("=") || after.is(",")
                    || entry != null && entry.info().isEnum() && (after.is("}") || after.is("{"));
            if (field != null && ends) {
                add(token, Symbol.Kind.FIELD, true, self, text, field.desc());
                return;
            }
        }
        if (!qualified && isVariableDeclaration(i)) {
            variables.add(text);
            add(token, Symbol.Kind.VARIABLE, true, scope, text, null);
            return;
        }
        if (before.is("::")) {
            Reference target = pick(methods.get(text), i, -1, true, self);
            if (target != null) {
                add(token, Symbol.Kind.METHOD, false, target.owner(), text, target.desc());
                return;
            }
        }
        if (!qualified && variables.contains(text)) {
            add(token, Symbol.Kind.VARIABLE, false, scope, text, null);
            return;
        }
        Reference field = pick(fields.get(text), i, -1, qualified, self);
        boolean isType = !qualified && simpleNames.containsKey(text) && Character.isUpperCase(text.charAt(0)) && looksLikeType(i);
        if (field != null && !(isType && !field.owner().equals(self))) {
            add(token, Symbol.Kind.FIELD, false, field.owner(), text, field.desc());
        } else {
            addClass(token);
        }
    }

    /** Whether what follows a word usually follows a type. */
    private boolean looksLikeType(int i) {
        if (isWord(i + 1)) {
            return true;
        }
        return switch (at(i + 1).text()) {
            case ".", "::", "<", ">", "[", ")", ",", "{", "|", "&" -> true;
            default -> false;
        };
    }

    private void add(Token token, Symbol.Kind kind, boolean declaration, String owner, String name, String desc) {
        symbols.add(new Symbol(token.start(), token.end(), kind, declaration, owner, name, desc));
    }

    private void addClass(Token token) {
        String target = simpleNames.get(token.text());
        if (target != null) {
            add(token, Symbol.Kind.CLASS, false, target, null, null);
        }
    }

    /** {@code Type name} followed by something that ends a declaration. */
    private boolean isVariableDeclaration(int i) {
        Token before = at(i - 1);
        boolean typed = before.kind() == JavaLexer.Kind.WORD && (!Names.isKeyword(before.text()) || isPrimitive(before.text()))
                || before.is(">") || before.is("]") || before.is(".") && at(i - 2).is(".");
        Token after = at(i + 1);
        return typed && (after.is("=") || after.is(";") || after.is(",") || after.is(")") || after.is(":"));
    }

    private static boolean isPrimitive(String word) {
        return switch (word) {
            case "int", "long", "double", "float", "boolean", "char", "byte", "short" -> true;
            default -> false;
        };
    }

    /** Matches a method declaration in the source with the class it is in. */
    private boolean declareMember(int i, String self) {
        ClassEntry entry = classes.entry(self);
        if (entry == null) {
            return false;
        }
        String text = at(i).text();
        String simple = Names.simple(self);
        boolean constructor = simple.equals(text) || simple.endsWith("$" + text);
        List<String> parameters = parameterTypes(i + 1);
        MemberInfo best = null;
        for (MemberInfo method : entry.info().methods()) {
            if (!method.name().equals(constructor ? "<init>" : text)) {
                continue;
            }
            Type[] types = Type.getArgumentTypes(method.desc());
            // Constructors of enums and inner classes have leading parameters the source does not show.
            int hidden = types.length - parameters.size();
            if (hidden < 0 || hidden > 0 && !constructor) {
                continue;
            }
            if (matches(types, hidden, parameters)) {
                best = method;
                break;
            }
            best = best == null ? method : best;
        }
        if (best == null) {
            MemberInfo constant = entry.info().isEnum() ? entry.info().field(text, null) : null;
            if (constant != null && (constant.access() & Opcodes.ACC_ENUM) != 0) {
                add(at(i), Symbol.Kind.FIELD, true, self, text, constant.desc());
                return true;
            }
            return false;
        }
        variables.clear();
        add(at(i), Symbol.Kind.METHOD, true, self, best.name(), best.desc());
        return true;
    }

    private static boolean matches(Type[] types, int hidden, List<String> parameters) {
        for (int i = 0; i < parameters.size(); i++) {
            String name = types[i + hidden].getClassName().replace("[]", "");
            String simple = name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1);
            if (!simple.equals(parameters.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** Simple type names in a parameter list. */
    private List<String> parameterTypes(int open) {
        List<String> types = new ArrayList<>();
        int depth = 0;
        int angle = 0;
        String type = null;
        for (int i = open; i < tokens.size(); i++) {
            Token token = at(i);
            if (token.is("(")) {
                depth++;
            } else if (token.is(")")) {
                if (--depth == 0) {
                    if (type != null) {
                        types.add(type);
                    }
                    return types;
                }
            } else if (token.is("<")) {
                angle++;
            } else if (token.is(">")) {
                angle--;
            } else if (depth == 1 && angle == 0) {
                if (token.is(",")) {
                    types.add(type == null ? "" : type);
                    type = null;
                } else if (token.is("@")) {
                    i++;
                } else if (token.kind() == JavaLexer.Kind.WORD && !token.is("final")
                        && (type == null || at(i - 1).is(".") && !at(i - 2).is("."))) {
                    type = token.text();
                }
            }
        }
        return types;
    }

    /** Arguments of a call, or -1 when that cannot be told. */
    private int countArguments(int open) {
        int depth = 0;
        int count = at(open + 1).is(")") ? 0 : 1;
        for (int i = open; i < tokens.size(); i++) {
            Token token = at(i);
            if (token.is("(") || token.is("{") || token.is("[")) {
                depth++;
            } else if (token.is(")") || token.is("}") || token.is("]")) {
                if (--depth == 0) {
                    return count;
                }
            } else if (token.is(",") && depth == 1) {
                count++;
            }
        }
        return -1;
    }

    /** The most plausible of the members with a name. */
    private Reference pick(Set<Reference> candidates, int i, int arguments, boolean qualified, String self) {
        if (candidates == null) {
            return null;
        }
        String receiver = self;
        if (qualified) {
            Token before = at(i - 2);
            if (!before.is("this") && !before.is("super")) {
                boolean isName = before.kind() == JavaLexer.Kind.WORD && !variables.contains(before.text());
                receiver = isName ? simpleNames.get(before.text()) : null;
            }
        }
        Reference best = null;
        int bestScore = -1;
        for (Reference candidate : candidates) {
            int score = 0;
            if (arguments >= 0 && Type.getArgumentTypes(candidate.desc()).length == arguments) {
                score += 4;
            }
            if (candidate.owner().equals(receiver)) {
                score += 3;
            } else if (!qualified && self != null && self.startsWith(candidate.owner() + "$")) {
                score += 2;
            }
            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }
}
