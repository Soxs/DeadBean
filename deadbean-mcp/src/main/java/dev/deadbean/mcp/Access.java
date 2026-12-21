package dev.deadbean.mcp;

import dev.deadbean.plugin.Tool;

/** How much agents are allowed to do. */
public enum Access {
    /** Look, but change nothing. */
    READ,
    /** Also edit open workspaces and write files. */
    EDIT,
    /** Also run scripts, attach to other programs and install plugins. */
    FULL;

    public boolean allows(Tool.Effect effect) {
        return switch (effect) {
            case READ -> true;
            case EDIT -> this != READ;
            case HOST -> this == FULL;
        };
    }

    public static Access parse(String name) {
        for (Access access : values()) {
            if (access.name().equalsIgnoreCase(name)) {
                return access;
            }
        }
        throw new IllegalArgumentException("Unknown access level '" + name + "'; use read, edit or full");
    }
}
