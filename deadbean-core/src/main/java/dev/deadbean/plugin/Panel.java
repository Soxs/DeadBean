package dev.deadbean.plugin;

import java.util.function.Function;

import javax.swing.JComponent;

/**
 * A tool window in the workbench.
 *
 * @param content builds the window's content on the user interface thread, the first time it is shown. The argument
 *                offers the same abilities as a menu entry
 */
public record Panel(String title, Function<MenuAction.Target, JComponent> content) {
}
