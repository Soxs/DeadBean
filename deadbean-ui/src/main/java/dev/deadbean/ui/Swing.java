package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.Consumer;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/** Small things that Swing makes long-winded. */
final class Swing {
    private Swing() {
    }

    static DocumentListener onChange(Runnable action) {
        return new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                action.run();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                action.run();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                // Only colours changed.
            }
        };
    }

    static Action action(Runnable body) {
        return new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                body.run();
            }
        };
    }

    static JButton toolButton(Icon icon, String explanation, Runnable action) {
        JButton button = new JButton(icon);
        button.setToolTipText(explanation);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.addActionListener(e -> action.run());
        return button;
    }

    static JButton button(String text, Runnable action) {
        JButton button = new JButton(text);
        button.addActionListener(e -> action.run());
        return button;
    }

    static JMenuItem item(String text, KeyStroke key, Runnable action) {
        JMenuItem item = new JMenuItem(text);
        item.setAccelerator(key);
        item.addActionListener(e -> action.run());
        return item;
    }

    /** Text that explains something, quieter than the rest and as wide as needed. */
    static JLabel hint(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(Themes.color("muted"));
        return label;
    }

    /** Explanatory text that wraps at a width. */
    static JLabel paragraph(String text, int width) {
        JLabel label = hint("<html><body style='width:" + width + "px'>" + text + "</body></html>");
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    static JLabel title(String text) {
        JLabel label = new JLabel(text);
        label.setFont(Themes.text(5, true));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    static JPanel row(Component... parts) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (Component part : parts) {
            row.add(part);
        }
        // The first part should line up with whatever is above it.
        ((FlowLayout) row.getLayout()).setAlignOnBaseline(true);
        row.setBorder(BorderFactory.createEmptyBorder(0, -6, 0, 0));
        return row;
    }

    static JScrollPane scroll(JComponent content) {
        JScrollPane scroll = new JScrollPane(content);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.getHorizontalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    static JPanel padded(JComponent content, int top, int left, int bottom, int right) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setOpaque(false);
        panel.setBorder(BorderFactory.createEmptyBorder(top, left, bottom, right));
        panel.add(content);
        return panel;
    }

    static void copy(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
    }

    /** Closes the dialog with Escape, and gives it a size, a place and a default button. */
    static void finish(JDialog dialog, JButton main) {
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        if (main != null) {
            dialog.getRootPane().setDefaultButton(main);
        }
        dialog.pack();
        dialog.setLocationRelativeTo(dialog.getOwner());
    }

    /** The usual bottom of a dialog: buttons on the right, something else on the left. */
    static JPanel buttons(JComponent left, JButton... buttons) {
        JPanel panel = new JPanel(new BorderLayout());
        JPanel right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
        for (JButton button : buttons) {
            right.add(button);
        }
        right.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, -8));
        panel.add(right, BorderLayout.EAST);
        if (left != null) {
            panel.add(left, BorderLayout.WEST);
        }
        panel.setBorder(BorderFactory.createEmptyBorder(12, 0, 0, 0));
        return panel;
    }

    static void onDoubleClick(JComponent component, Runnable action) {
        component.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                    action.run();
                }
            }
        });
    }

    static void onEnter(JComponent component, Runnable action) {
        component.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "activate");
        component.getActionMap().put("activate", action(action));
    }

    /** Shows a menu where the mouse is, after selecting what is under it. */
    static void onMenu(JTree tree, Consumer<MouseEvent> action) {
        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                offer(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                offer(e);
            }

            private void offer(MouseEvent e) {
                if (e.isPopupTrigger()) {
                    int row = tree.getClosestRowForLocation(e.getX(), e.getY());
                    if (row >= 0 && !tree.isRowSelected(row)) {
                        tree.setSelectionRow(row);
                    }
                    action.accept(e);
                }
            }
        });
    }

    static void expandAll(JTree tree, int limit) {
        for (int i = 0; i < tree.getRowCount() && i < limit; i++) {
            tree.expandRow(i);
        }
    }

    static Dimension size(int width, int height) {
        return new Dimension(width, height);
    }

    static Window windowOf(Component component) {
        return component instanceof Window window ? window : SwingUtilities.getWindowAncestor(component);
    }

    /** Whether the mouse was pressed inside a component or something in it. */
    static boolean isInside(Component component, Container parent) {
        return component != null && SwingUtilities.isDescendingFrom(component, parent);
    }
}
