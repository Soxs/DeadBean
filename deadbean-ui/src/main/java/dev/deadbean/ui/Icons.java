package dev.deadbean.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.function.Consumer;

import javax.swing.Icon;
import javax.swing.UIManager;

import com.formdev.flatlaf.util.UIScale;
import dev.deadbean.workspace.ClassInfo;
import dev.deadbean.workspace.MemberInfo;
import org.objectweb.asm.Opcodes;

/** Icons drawn as shapes, so that they are sharp at every size and follow the theme. */
final class Icons {
    private static final int SIZE = 16;

    /** Draws on a square of 16 by 16. */
    private record Drawing(Consumer<Graphics2D> painter, String color) implements Icon {
        @Override
        public void paintIcon(Component component, Graphics graphics, int x, int y) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.translate(x, y);
                double scale = UIScale.scale(1f);
                g.scale(scale, scale);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                boolean enabled = component == null || component.isEnabled();
                g.setColor(!enabled ? UIManager.getColor("Label.disabledForeground") : color == null ? UIManager.getColor("CheckBoxMenuItem.icon.checkmarkColor") : Themes.color(color));
                g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                painter.accept(g);
            } finally {
                g.dispose();
            }
        }

        @Override
        public int getIconWidth() {
            return UIScale.scale(SIZE);
        }

        @Override
        public int getIconHeight() {
            return UIScale.scale(SIZE);
        }
    }

    private Icons() {
    }

    private static Icon lines(double... path) {
        return new Drawing(g -> g.draw(shape(path)), null);
    }

    /** Points in pairs; NaN starts a new line. */
    private static Path2D shape(double... path) {
        Path2D shape = new Path2D.Double();
        boolean move = true;
        for (int i = 0; i < path.length; i++) {
            if (Double.isNaN(path[i])) {
                move = true;
                continue;
            }
            if (move) {
                shape.moveTo(path[i], path[i + 1]);
            } else {
                shape.lineTo(path[i], path[i + 1]);
            }
            move = false;
            i++;
        }
        return shape;
    }

    private static final double GAP = Double.NaN;

    static final Icon OPEN = lines(1.8, 12.8, 1.8, 3.6, 6, 3.6, 7.6, 5.4, 13, 5.4, 13, 7.2, GAP, 1.8, 12.8, 4, 7.2, 14.6, 7.2, 12.6, 12.8, 1.8, 12.8);
    static final Icon SAVE = lines(2.5, 2.5, 11.4, 2.5, 13.5, 4.6, 13.5, 13.5, 2.5, 13.5, 2.5, 2.5, GAP, 5, 2.5, 5, 6, 10.4, 6, 10.4, 2.5, GAP, 4.8, 13.5, 4.8, 9.2, 11.2, 9.2, 11.2, 13.5);
    static final Icon BACK = lines(9.8, 3.4, 5.2, 8, 9.8, 12.6);
    static final Icon FORWARD = lines(6.2, 3.4, 10.8, 8, 6.2, 12.6);
    static final Icon UP = lines(3.4, 9.8, 8, 5.2, 12.6, 9.8);
    static final Icon DOWN = lines(3.4, 6.2, 8, 10.8, 12.6, 6.2);
    static final Icon CLOSE = lines(4, 4, 12, 12, GAP, 12, 4, 4, 12);
    static final Icon CHECK = lines(3, 8.4, 6.5, 11.8, 13, 4.6);
    static final Icon LIST = lines(5.5, 4, 13.5, 4, GAP, 5.5, 8, 13.5, 8, GAP, 5.5, 12, 13.5, 12, GAP, 2.5, 4, 2.6, 4, GAP, 2.5, 8, 2.6, 8, GAP, 2.5, 12, 2.6, 12);
    static final Icon TERMINAL = lines(3, 4.4, 6.6, 8, 3, 11.6, GAP, 8, 12, 13, 12);
    static final Icon COPY = lines(5.5, 5.5, 13, 5.5, 13, 13.5, 5.5, 13.5, 5.5, 5.5, GAP, 3, 10.5, 3, 2.5, 10.5, 2.5);
    static final Icon FILE = lines(3.5, 1.8, 9.4, 1.8, 12.6, 5, 12.6, 14.2, 3.5, 14.2, 3.5, 1.8, GAP, 9.4, 1.8, 9.4, 5, 12.6, 5);
    static final Icon GRAPH = lines(5, 2, 11, 2, 11, 5.4, 5, 5.4, 5, 2, GAP, 1.6, 10.6, 6.4, 10.6, 6.4, 14, 1.6, 14, 1.6, 10.6, GAP, 9.6, 10.6, 14.4, 10.6, 14.4, 14, 9.6, 14, 9.6, 10.6,
            GAP, 8, 5.4, 8, 8, GAP, 4, 10.6, 4, 8, 12, 8, 12, 10.6);
    static final Icon PACKAGE = new Drawing(g -> g.draw(shape(1.8, 12.6, 1.8, 3.8, 6, 3.8, 7.5, 5.4, 14.2, 5.4, 14.2, 12.6, 1.8, 12.6)), "muted");
    static final Icon JAR = new Drawing(g -> {
        g.draw(new RoundRectangle2D.Double(2.8, 5, 10.4, 9, 3, 3));
        g.draw(new RoundRectangle2D.Double(4.2, 2, 7.6, 3, 1.4, 1.4));
        g.draw(new Line2D.Double(5.4, 9.5, 10.6, 9.5));
    }, "good");

    static final Icon SEARCH = new Drawing(g -> {
        g.draw(new Ellipse2D.Double(2.2, 2.2, 8.4, 8.4));
        g.draw(new Line2D.Double(9.6, 9.6, 13.6, 13.6));
    }, null);
    static final Icon UNDO = new Drawing(g -> {
        g.draw(shape(5.4, 2.6, 2.4, 5.6, 5.4, 8.6));
        Path2D curve = new Path2D.Double();
        curve.moveTo(2.6, 5.6);
        curve.lineTo(9.2, 5.6);
        curve.curveTo(15, 5.6, 15, 13, 9.2, 13);
        curve.lineTo(5.6, 13);
        g.draw(curve);
    }, null);
    static final Icon REDO = new Drawing(g -> {
        g.draw(shape(10.6, 2.6, 13.6, 5.6, 10.6, 8.6));
        Path2D curve = new Path2D.Double();
        curve.moveTo(13.4, 5.6);
        curve.lineTo(6.8, 5.6);
        curve.curveTo(1, 5.6, 1, 13, 6.8, 13);
        curve.lineTo(10.4, 13);
        g.draw(curve);
    }, null);
    static final Icon WAND = new Drawing(g -> {
        g.draw(shape(2.4, 13.6, 9.4, 6.6));
        g.draw(shape(11.2, 1.6, 11.2, 4, GAP, 11.2, 7.4, 11.2, 9.8, GAP, 7.2, 5.7, 9.4, 5.7, GAP, 13, 5.7, 15, 5.7));
    }, null);
    static final Icon RUN = new Drawing(g -> g.draw(shape(4.4, 2.8, 12.8, 8, 4.4, 13.2, 4.4, 2.8)), "good");
    static final Icon HISTORY = new Drawing(g -> {
        g.draw(new Ellipse2D.Double(2.2, 2.2, 11.6, 11.6));
        g.draw(shape(8, 4.8, 8, 8.2, 10.4, 9.8));
    }, null);
    static final Icon AGENT = new Drawing(g -> {
        g.draw(new RoundRectangle2D.Double(2.6, 5, 10.8, 8.2, 4, 4));
        g.draw(shape(8, 5, 8, 2.6));
        g.fill(new Ellipse2D.Double(7, 1, 2, 2));
        g.fill(new Ellipse2D.Double(5.1, 8, 1.9, 1.9));
        g.fill(new Ellipse2D.Double(9, 8, 1.9, 1.9));
    }, null);
    static final Icon PLUGIN = new Drawing(g -> {
        Path2D piece = new Path2D.Double();
        piece.moveTo(2.4, 5.4);
        piece.lineTo(5.6, 5.4);
        piece.curveTo(4.2, 1.4, 9.8, 1.4, 8.4, 5.4);
        piece.lineTo(11.4, 5.4);
        piece.lineTo(11.4, 8);
        piece.curveTo(15.4, 6.8, 15.4, 12, 11.4, 10.8);
        piece.lineTo(11.4, 13.8);
        piece.lineTo(2.4, 13.8);
        piece.closePath();
        g.draw(piece);
    }, null);
    static final Icon SETTINGS = new Drawing(g -> {
        g.draw(shape(2, 4.4, 14, 4.4, GAP, 2, 11.6, 14, 11.6));
        Color line = g.getColor();
        g.setColor(UIManager.getColor("Panel.background"));
        g.fill(new Ellipse2D.Double(8.4, 2.4, 4, 4));
        g.fill(new Ellipse2D.Double(3.6, 9.6, 4, 4));
        g.setColor(line);
        g.draw(new Ellipse2D.Double(8.4, 2.4, 4, 4));
        g.draw(new Ellipse2D.Double(3.6, 9.6, 4, 4));
    }, null);
    static final Icon COMPARE = lines(6.4, 2.6, 2.2, 2.6, 2.2, 13.4, 6.4, 13.4, GAP, 9.6, 2.6, 13.8, 2.6, 13.8, 13.4, 9.6, 13.4, GAP, 8, 1, 8, 15);
    static final Icon NAMES = lines(1.8, 12.6, 5.2, 3.4, 8.6, 12.6, GAP, 2.9, 9.6, 7.5, 9.6, GAP, 10.6, 12.6, 14.4, 12.6, GAP, 10.6, 8.4, 14.4, 8.4);
    static final Icon LINK = new Drawing(g -> {
        g.draw(new Arc2D.Double(1.6, 5.2, 6, 5.6, 60, 240, Arc2D.OPEN));
        g.draw(new Arc2D.Double(8.4, 5.2, 6, 5.6, 240, 240, Arc2D.OPEN));
        g.draw(new Line2D.Double(5.4, 8, 10.6, 8));
    }, null);
    static final Icon NOTE = lines(2.6, 2.6, 13.4, 2.6, 13.4, 10, 10, 13.4, 2.6, 13.4, 2.6, 2.6, GAP, 13.4, 10, 10, 10, 10, 13.4, GAP, 5, 5.6, 11, 5.6, GAP, 5, 8.2, 8.6, 8.2);

    // ---- classes and members

    /** A filled shape with a letter, as people know it from other development tools. */
    private static Icon badge(String letter, String color, boolean round, int access, boolean member) {
        return new Drawing(g -> {
            boolean enabled = g.getColor() != UIManager.getColor("Label.disabledForeground");
            g.setColor(enabled ? Themes.color("kind." + color) : g.getColor());
            g.fill(round ? new Ellipse2D.Double(1.5, 1.5, 13, 13) : new RoundRectangle2D.Double(1.5, 1.5, 13, 13, 5, 5));
            g.setColor(Themes.color("kind.letter"));
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 10));
            FontMetrics metrics = g.getFontMetrics();
            g.drawString(letter, (float) (8 - metrics.stringWidth(letter) / 2.0), (float) (8 + (metrics.getAscent() - metrics.getDescent()) / 2.0));
            if (member) {
                String visibility = (access & Opcodes.ACC_PUBLIC) != 0 ? null : (access & Opcodes.ACC_PRIVATE) != 0 ? "bad" : (access & Opcodes.ACC_PROTECTED) != 0 ? "warning" : "muted";
                if (visibility != null) {
                    g.setColor(UIManager.getColor("Tree.background"));
                    g.fill(new Ellipse2D.Double(9.6, 9.6, 6.4, 6.4));
                    g.setColor(Themes.color(visibility));
                    g.fill(new Ellipse2D.Double(10.8, 10.8, 4, 4));
                }
            }
        }, null);
    }

    static Icon of(ClassInfo info) {
        return switch (info.kind()) {
            case "interface" -> badge("I", "interface", true, 0, false);
            case "enum" -> badge("E", "enum", true, 0, false);
            case "record" -> badge("R", "record", true, 0, false);
            case "annotation" -> badge("@", "annotation", true, 0, false);
            case "module" -> badge("M", "annotation", true, 0, false);
            default -> badge("C", "class", true, 0, false);
        };
    }

    static Icon of(MemberInfo member) {
        return member.method() ? badge(member.name().equals("<clinit>") ? "s" : member.name().equals("<init>") ? "c" : "m", "method", false, member.access(), true)
                : badge("f", "field", false, member.access(), true);
    }
}
