package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListSelectionModel;

import dev.deadbean.workspace.Actor;
import dev.deadbean.workspace.ChangeSet;
import dev.deadbean.workspace.Workspace;

/** Everything that was changed in the active program, by whom, and a way back. */
final class HistoryPanel extends JPanel {
    /** @param undone whether the step was taken back and could be applied again */
    private record Step(ChangeSet change, boolean undone) {
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final Workbench bench;
    private final DefaultListModel<Step> model = new DefaultListModel<>();
    private final JList<Step> list = new JList<>(model);
    private final JLabel empty = Swing.hint("Changes will be listed here. Every one of them can be taken back.");
    private final JButton undo;
    private final JButton redo;
    private final JButton back;
    private final JButton changes;

    HistoryPanel(Workbench bench) {
        super(new BorderLayout());
        this.bench = bench;
        undo = Swing.button("Undo", () -> bench.actions.undo());
        redo = Swing.button("Redo", () -> bench.actions.redo());
        back = Swing.button("Go back to here", this::goBack);
        back.setToolTipText("Take back everything after the selected step");
        changes = Swing.button("Show all changes", () -> bench.actions.compareWithOriginal());
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 6));
        top.add(undo);
        top.add(redo);
        top.add(back);
        top.add(changes);
        add(top, BorderLayout.PAGE_START);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> owner, Object value, int index, boolean selected, boolean focused) {
                Step step = (Step) value;
                ChangeSet change = step.change();
                String muted = String.format("%06x", Themes.color("muted").getRGB() & 0xFFFFFF);
                String label = change.label().replace("&", "&amp;").replace("<", "&lt;");
                super.getListCellRendererComponent(owner, "<html>" + (step.undone() ? "<span style='color:#" + muted + "'>" + label + " (taken back)</span>" : label) + "  <span style='color:#" + muted + "'>"
                        + change.actor() + ", " + LocalTime.ofInstant(change.when(), ZoneId.systemDefault()).format(TIME) + "</span></html>", index, selected, focused);
                setIcon(change.actor().equals(Actor.AGENT) ? Icons.AGENT : Icons.HISTORY);
                return this;
            }
        });
        list.addListSelectionListener(e -> updateButtons());
        empty.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
        add(Swing.scroll(list), BorderLayout.CENTER);
        add(empty, BorderLayout.PAGE_END);
        refresh();
    }

    void refresh() {
        model.clear();
        Workspace workspace = bench.app.active();
        if (workspace != null) {
            workspace.undone().reversed().forEach(change -> model.addElement(new Step(change, true)));
            workspace.history().forEach(change -> model.addElement(new Step(change, false)));
        }
        empty.setVisible(model.isEmpty());
        updateButtons();
    }

    private void updateButtons() {
        Workspace workspace = bench.app.active();
        undo.setEnabled(workspace != null && !workspace.history().isEmpty());
        redo.setEnabled(workspace != null && !workspace.undone().isEmpty());
        changes.setEnabled(undo.isEnabled());
        back.setEnabled(list.getSelectedIndex() >= 0);
    }

    private void goBack() {
        Step target = list.getSelectedValue();
        Workspace workspace = bench.app.active();
        if (target == null || workspace == null) {
            return;
        }
        bench.tasks.run("Going back", work -> {
            if (target.undone()) {
                while (!workspace.undone().isEmpty() && !workspace.history().contains(target.change())) {
                    workspace.redo();
                }
            } else {
                while (!workspace.history().isEmpty() && workspace.history().get(0) != target.change()) {
                    workspace.undo();
                }
            }
            return null;
        }, done -> { });
    }

    int steps() {
        return model.size();
    }
}
