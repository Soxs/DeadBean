package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;

import dev.deadbean.workspace.WorkspaceEvent;

/** The tabs in the middle of the window, or the welcome page when there are none. */
final class EditorTabs extends JPanel {
    private final Workbench bench;
    private final JTabbedPane tabs = new JTabbedPane();
    private final List<Editor> editors = new ArrayList<>();
    private final CardLayout cards = new CardLayout();

    EditorTabs(Workbench bench, JComponent welcome) {
        this.bench = bench;
        setLayout(cards);
        tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        tabs.putClientProperty("JTabbedPane.tabClosable", true);
        tabs.putClientProperty("JTabbedPane.tabCloseToolTipText", "Close (Ctrl+W)");
        tabs.putClientProperty("JTabbedPane.tabCloseCallback", (BiConsumer<JTabbedPane, Integer>) (pane, index) -> close(editors.get(index)));
        tabs.putClientProperty("JTabbedPane.maximumTabWidth", 260);
        tabs.addChangeListener(e -> {
            Editor current = current();
            if (current != null) {
                current.shown();
            }
            bench.editorChanged(current);
        });
        tabs.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                int index = tabs.indexAtLocation(e.getX(), e.getY());
                if (index >= 0 && SwingUtilities.isMiddleMouseButton(e)) {
                    close(editors.get(index));
                } else {
                    offerMenu(e, index);
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                offerMenu(e, tabs.indexAtLocation(e.getX(), e.getY()));
            }

            private void offerMenu(MouseEvent e, int index) {
                if (index < 0 || !e.isPopupTrigger()) {
                    return;
                }
                Editor editor = editors.get(index);
                JPopupMenu menu = new JPopupMenu();
                menu.add(Swing.item("Close", null, () -> close(editor)));
                menu.add(Swing.item("Close others", null, () -> closeAll(other -> other != editor)));
                menu.add(Swing.item("Close all", null, () -> closeAll(other -> true)));
                if (editor instanceof ClassEditor type) {
                    menu.addSeparator();
                    menu.add(Swing.item("Show in the program tree", null, () -> bench.frame.tree().reveal(type.workspace, type.outermost())));
                }
                menu.show(tabs, e.getX(), e.getY());
            }
        });
        JPanel holder = new JPanel(new BorderLayout());
        holder.add(tabs);
        add(welcome, "welcome");
        add(holder, "tabs");
    }

    Editor current() {
        int index = tabs.getSelectedIndex();
        return index < 0 || index >= editors.size() ? null : editors.get(index);
    }

    List<Editor> all() {
        return List.copyOf(editors);
    }

    /** Finds an open tab. */
    @SuppressWarnings("unchecked")
    <T extends Editor> T find(Class<T> type, Predicate<T> wanted) {
        for (Editor editor : editors) {
            if (type.isInstance(editor) && wanted.test((T) editor)) {
                return (T) editor;
            }
        }
        return null;
    }

    void open(Editor editor) {
        if (!editors.contains(editor)) {
            // The list has to be complete before the tabs tell anyone about the new one.
            int index = tabs.getSelectedIndex() + 1;
            editors.add(index, editor);
            tabs.insertTab(editor.title(), editor.icon(), editor.component(), editor.explanation(), index);
        }
        cards.show(this, "tabs");
        tabs.setSelectedIndex(editors.indexOf(editor));
        editor.component().requestFocusInWindow();
    }

    /** Shows the right title and a dot when something has not been saved. */
    void refresh(Editor editor) {
        int index = editors.indexOf(editor);
        if (index >= 0) {
            tabs.setTitleAt(index, (editor.isDirty() ? "● " : "") + editor.title());
            tabs.setIconAt(index, editor.icon());
            tabs.setToolTipTextAt(index, editor.explanation());
        }
    }

    /** Asks first when there are unsaved changes. Returns false when the person wants to keep the tab. */
    boolean close(Editor editor) {
        if (editor.isDirty()) {
            tabs.setSelectedIndex(editors.indexOf(editor));
            int answer = JOptionPane.showOptionDialog(this, "Your changes to " + editor.title() + " have not been saved.", "Close " + editor.title(), JOptionPane.DEFAULT_OPTION,
                    JOptionPane.QUESTION_MESSAGE, null, new String[] {"Save", "Discard", "Cancel"}, "Save");
            if (answer == 0) {
                editor.save();
                return false;
            }
            if (answer != 1) {
                return false;
            }
        }
        remove(editor);
        return true;
    }

    private void remove(Editor editor) {
        int index = editors.indexOf(editor);
        if (index < 0) {
            return;
        }
        editors.remove(index);
        tabs.removeTabAt(index);
        editor.closed();
        if (editors.isEmpty()) {
            cards.show(this, "welcome");
            bench.editorChanged(null);
        }
    }

    boolean closeAll(Predicate<Editor> which) {
        for (Editor editor : all()) {
            if (which.test(editor) && !close(editor)) {
                return false;
            }
        }
        return true;
    }

    void next(int step) {
        if (!editors.isEmpty()) {
            tabs.setSelectedIndex(Math.floorMod(tabs.getSelectedIndex() + step, editors.size()));
        }
    }

    void workspaceChanged(WorkspaceEvent event) {
        for (Editor editor : all()) {
            if (editor.changed(event)) {
                refresh(editor);
            } else {
                remove(editor);
            }
        }
    }
}
