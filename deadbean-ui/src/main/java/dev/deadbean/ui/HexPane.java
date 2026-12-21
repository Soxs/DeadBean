package dev.deadbean.ui;

import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.IntConsumer;

import javax.swing.JComponent;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;

/** Bytes in rows of sixteen, with a part highlighted. */
final class HexPane extends JComponent implements Scrollable {
    private static final int ROW = 16;

    private byte[] bytes = new byte[0];
    private int from;
    private int length;
    private IntConsumer clicked = offset -> { };

    HexPane() {
        setOpaque(true);
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                int offset = offsetAt(e.getX(), e.getY());
                if (offset >= 0) {
                    clicked.accept(offset);
                }
            }
        });
    }

    void show(byte[] content) {
        bytes = content;
        from = 0;
        length = 0;
        revalidate();
        repaint();
    }

    void onClick(IntConsumer listener) {
        clicked = listener;
    }

    /** Marks a range and scrolls to it. */
    void mark(int offset, int count) {
        from = offset;
        length = count;
        int height = rowHeight();
        int top = offset / ROW * height;
        int visible = getVisibleRect().height;
        if (top < getVisibleRect().y || top + height > getVisibleRect().y + visible) {
            scrollRectToVisible(new Rectangle(0, Math.max(0, top - visible / 3), 1, visible));
        }
        repaint();
    }

    private FontMetrics metrics() {
        return getFontMetrics(Themes.code());
    }

    private int rowHeight() {
        return metrics().getHeight() + 2;
    }

    private int charWidth() {
        return metrics().charWidth('0');
    }

    private int hexColumn(int index) {
        return 12 + charWidth() * (10 + index * 3 + (index >= 8 ? 1 : 0));
    }

    private int textColumn(int index) {
        return 12 + charWidth() * (10 + ROW * 3 + 3 + index);
    }

    private int offsetAt(int x, int y) {
        int row = y / rowHeight();
        for (int i = 0; i < ROW; i++) {
            boolean inHex = x >= hexColumn(i) && x < hexColumn(i) + charWidth() * 3;
            boolean inText = x >= textColumn(i) && x < textColumn(i) + charWidth();
            if ((inHex || inText) && row * ROW + i < bytes.length) {
                return row * ROW + i;
            }
        }
        return -1;
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(textColumn(ROW) + 12, (bytes.length + ROW - 1) / ROW * rowHeight() + 8);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Rectangle clip = g.getClipBounds();
            g.setColor(Themes.color("surface"));
            g.fill(clip);
            Font font = Themes.code();
            g.setFont(font);
            int height = rowHeight();
            int ascent = metrics().getAscent() + 1;
            int width = charWidth();
            int first = Math.max(0, clip.y / height);
            int last = Math.min((bytes.length - 1) / ROW, (clip.y + clip.height) / height);
            for (int row = first; row <= last; row++) {
                int y = row * height;
                g.setColor(Themes.color("editor.gutter"));
                g.drawString(String.format("%08x", row * ROW), 12, y + ascent);
                for (int i = 0; i < ROW && row * ROW + i < bytes.length; i++) {
                    int offset = row * ROW + i;
                    int value = bytes[offset] & 0xFF;
                    boolean marked = offset >= from && offset < from + length;
                    if (marked) {
                        g.setColor(Themes.color("editor.selection"));
                        boolean continues = i < ROW - 1 && offset + 1 < from + length;
                        g.fillRect(hexColumn(i) - width / 2, y, continues ? hexColumn(i + 1) - hexColumn(i) : width * 3, height);
                        g.fillRect(textColumn(i), y, width, height);
                    }
                    g.setColor(Themes.color(value == 0 ? "editor.gutter" : "syntax.text"));
                    g.drawString(String.format("%02x", value), hexColumn(i), y + ascent);
                    boolean printable = value >= 32 && value < 127;
                    g.setColor(Themes.color(printable ? "syntax.string" : "editor.gutter"));
                    g.drawString(printable ? String.valueOf((char) value) : ".", textColumn(i), y + ascent);
                }
            }
        } finally {
            g.dispose();
        }
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return new Dimension(textColumn(ROW) + 12, 400);
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
        return orientation == SwingConstants.VERTICAL ? rowHeight() : charWidth();
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
        return orientation == SwingConstants.VERTICAL ? visible.height - rowHeight() : visible.width;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return getParent() != null && getParent().getWidth() > getPreferredSize().width;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return getParent() != null && getParent().getHeight() > getPreferredSize().height;
    }
}
