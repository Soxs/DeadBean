package dev.deadbean.asm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Connects local variable names with slots. Names may repeat in different parts of a method, as they do in Java,
 * so a name is resolved at a position. The disassembler uses the same rules to check that what it prints will be
 * read back as the same slot.
 */
final class LocalNames {
    /** @param start first instruction index the name is valid at; {@code end} is exclusive */
    record Variable(String name, int slot, int start, int end) {
    }

    private final Map<String, Integer> parameters = new LinkedHashMap<>();
    private final List<Variable> variables = new ArrayList<>();

    /** Names from the method header are valid everywhere, unless a declared variable is a better match. */
    void parameter(String name, int slot) {
        parameters.putIfAbsent(name, slot);
    }

    void variable(Variable variable) {
        variables.add(variable);
    }

    /** A store creates the variable, so its name starts to count just after the instruction. */
    private static int position(int index, boolean store) {
        return store ? index + 1 : index;
    }

    /** The slot a name stands for, or -1 when it was never declared. */
    int resolve(String name, int index, boolean store) {
        int at = position(index, store);
        Variable nearest = null;
        int distance = Integer.MAX_VALUE;
        for (Variable variable : variables) {
            if (!variable.name().equals(name)) {
                continue;
            }
            int gap = at < variable.start() ? variable.start() - at : at >= variable.end() ? at - variable.end() + 1 : 0;
            if (gap < distance) {
                distance = gap;
                nearest = variable;
            }
        }
        if (nearest != null && distance == 0) {
            return nearest.slot();
        }
        Integer slot = parameters.get(name);
        if (slot != null) {
            return slot;
        }
        if (nearest != null) {
            return nearest.slot();
        }
        return numbered(name);
    }

    /** {@code v7} always means slot 7, unless something is really called that. */
    private static int numbered(String name) {
        if (name.length() < 2 || name.length() > 6 || name.charAt(0) != 'v' || name.length() > 2 && name.charAt(1) == '0') {
            return -1;
        }
        for (int i = 1; i < name.length(); i++) {
            if (name.charAt(i) < '0' || name.charAt(i) > '9') {
                return -1;
            }
        }
        int slot = Integer.parseInt(name.substring(1));
        return slot <= 65535 ? slot : -1;
    }

    /** How to write a slot at a position: a name when it is unambiguous, otherwise the number. */
    String describe(int slot, int index, boolean store) {
        int at = position(index, store);
        for (Variable variable : variables) {
            if (variable.slot() == slot && at >= variable.start() && at < variable.end()
                    && resolve(variable.name(), index, store) == slot) {
                return AsmText.local(variable.name());
            }
        }
        for (Map.Entry<String, Integer> parameter : parameters.entrySet()) {
            if (parameter.getValue() == slot && resolve(parameter.getKey(), index, store) == slot) {
                return AsmText.local(parameter.getKey());
            }
        }
        String fallback = "v" + slot;
        return resolve(fallback, index, store) == slot ? fallback : String.valueOf(slot);
    }
}
