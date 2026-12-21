package dev.deadbean.ui;

import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagLayout;
import java.awt.Image;
import java.awt.RenderingHints;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;

import com.formdev.flatlaf.util.UIScale;

/** What there is to see before anything is open. */
final class WelcomePanel extends JPanel {
    private static final int WIDTH = 440;

    private final Workbench bench;
    private final JPanel recent = new JPanel();
    private Image lockup = Themes.lockup();

    WelcomePanel(Workbench bench) {
        super(new GridBagLayout());
        this.bench = bench;
        JPanel column = new JPanel();
        column.setOpaque(false);
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        JComponent picture = new JComponent() {
            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics;
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.drawImage(lockup, 0, 0, getWidth(), getHeight(), null);
            }
        };
        int width = UIScale.scale(WIDTH);
        Dimension size = new Dimension(width, width * lockup.getHeight(null) / lockup.getWidth(null));
        picture.setPreferredSize(size);
        picture.setMaximumSize(size);
        picture.setMinimumSize(size);
        picture.setAlignmentX(Component.CENTER_ALIGNMENT);
        column.add(picture);
        column.add(Box.createVerticalStrut(26));
        JLabel hint = new JLabel("Drop a jar, a class file or a folder here", SwingConstants.CENTER);
        hint.setFont(Themes.text(3, false));
        hint.setAlignmentX(Component.CENTER_ALIGNMENT);
        column.add(hint);
        column.add(Box.createVerticalStrut(18));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
        buttons.setOpaque(false);
        JButton open = Swing.button("Open...", () -> bench.dialogs.open());
        open.putClientProperty("FlatLaf.style", "background: $Button.default.background; foreground: $Button.default.foreground; borderColor: $Button.default.borderColor; "
                + "hoverBackground: $Button.default.hoverBackground; pressedBackground: $Button.default.pressedBackground; focusedBackground: $Button.default.background");
        open.setFont(Themes.text(1, true));
        buttons.add(open);
        buttons.add(Swing.button("Attach to a running program...", () -> bench.dialogs.attach()));
        buttons.add(Swing.button("Connect an AI agent...", () -> bench.dialogs.agents()));
        buttons.setAlignmentX(Component.CENTER_ALIGNMENT);
        column.add(buttons);
        column.add(Box.createVerticalStrut(26));
        recent.setOpaque(false);
        recent.setLayout(new BoxLayout(recent, BoxLayout.Y_AXIS));
        recent.setAlignmentX(Component.CENTER_ALIGNMENT);
        column.add(recent);
        add(column);
        refresh();
    }

    @Override
    public void updateUI() {
        super.updateUI();
        if (bench != null) {
            lockup = Themes.lockup();
        }
    }

    /** Lists the files that were open lately. */
    void refresh() {
        recent.removeAll();
        List<Path> files = bench.recentFiles().stream().filter(Files::exists).limit(7).toList();
        if (!files.isEmpty()) {
            JLabel heading = Swing.hint("Recently opened");
            heading.setAlignmentX(Component.CENTER_ALIGNMENT);
            heading.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
            recent.add(heading);
        }
        for (Path file : files) {
            JButton button = Swing.button(file.getFileName().toString(), () -> bench.open(List.of(file)));
            button.setToolTipText(file.toString());
            button.putClientProperty("JButton.buttonType", "borderless");
            button.setForeground(Themes.color("good"));
            button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            button.setAlignmentX(Component.CENTER_ALIGNMENT);
            recent.add(button);
        }
        recent.revalidate();
        recent.repaint();
    }
}
