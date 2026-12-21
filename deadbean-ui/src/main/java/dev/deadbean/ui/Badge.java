package dev.deadbean.ui;

import java.awt.Component;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

import javax.swing.Icon;

import com.formdev.flatlaf.util.UIScale;

/** One coloured character in the size of an icon. */
record Badge(String text, String color) implements Icon {
    @Override
    public void paintIcon(Component component, Graphics graphics, int x, int y) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(Themes.color(color));
            g.setFont(Themes.code().deriveFont(Font.BOLD, UIScale.scale(14f)));
            FontMetrics metrics = g.getFontMetrics();
            g.drawString(text, x + (getIconWidth() - metrics.stringWidth(text)) / 2, y + (getIconHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
        } finally {
            g.dispose();
        }
    }

    @Override
    public int getIconWidth() {
        return UIScale.scale(16);
    }

    @Override
    public int getIconHeight() {
        return UIScale.scale(16);
    }
}
