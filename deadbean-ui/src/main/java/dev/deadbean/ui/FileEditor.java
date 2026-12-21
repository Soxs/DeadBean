package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

import javax.imageio.ImageIO;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JPanel;

import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Entry;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceEvent;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;

/** A file that is not a class: text that can be edited, a picture, or bytes. */
final class FileEditor extends JPanel implements Editor {
    private static final int LARGEST_TEXT = 8 << 20;
    private static final Map<String, String> SYNTAX = Map.ofEntries(Map.entry("xml", SyntaxConstants.SYNTAX_STYLE_XML), Map.entry("fxml", SyntaxConstants.SYNTAX_STYLE_XML),
            Map.entry("pom", SyntaxConstants.SYNTAX_STYLE_XML), Map.entry("html", SyntaxConstants.SYNTAX_STYLE_HTML), Map.entry("htm", SyntaxConstants.SYNTAX_STYLE_HTML),
            Map.entry("json", SyntaxConstants.SYNTAX_STYLE_JSON), Map.entry("mcmeta", SyntaxConstants.SYNTAX_STYLE_JSON), Map.entry("properties", SyntaxConstants.SYNTAX_STYLE_PROPERTIES_FILE),
            Map.entry("mf", SyntaxConstants.SYNTAX_STYLE_PROPERTIES_FILE), Map.entry("yml", SyntaxConstants.SYNTAX_STYLE_YAML), Map.entry("yaml", SyntaxConstants.SYNTAX_STYLE_YAML),
            Map.entry("js", SyntaxConstants.SYNTAX_STYLE_JAVASCRIPT), Map.entry("css", SyntaxConstants.SYNTAX_STYLE_CSS), Map.entry("sql", SyntaxConstants.SYNTAX_STYLE_SQL),
            Map.entry("java", SyntaxConstants.SYNTAX_STYLE_JAVA), Map.entry("kt", SyntaxConstants.SYNTAX_STYLE_KOTLIN), Map.entry("groovy", SyntaxConstants.SYNTAX_STYLE_GROOVY),
            Map.entry("gradle", SyntaxConstants.SYNTAX_STYLE_GROOVY), Map.entry("sh", SyntaxConstants.SYNTAX_STYLE_UNIX_SHELL), Map.entry("bat", SyntaxConstants.SYNTAX_STYLE_WINDOWS_BATCH),
            Map.entry("md", SyntaxConstants.SYNTAX_STYLE_MARKDOWN), Map.entry("toml", SyntaxConstants.SYNTAX_STYLE_PROPERTIES_FILE));

    private final Workbench bench;
    private final Workspace workspace;
    private final Container container;
    private final String path;
    private CodeArea area;
    private String loaded = "";
    private boolean dirty;
    private boolean replacing;

    FileEditor(Workbench bench, Workspace workspace, Container container, String path) {
        super(new BorderLayout());
        this.bench = bench;
        this.workspace = workspace;
        this.container = container;
        this.path = path;
        load();
    }

    boolean covers(Workspace other, Container otherContainer, String otherPath) {
        return other == workspace && otherContainer == container && otherPath.equals(path);
    }

    private void load() {
        Entry entry = container.entry(path);
        removeAll();
        area = null;
        byte[] bytes = entry.bytes();
        BufferedImage image = picture(bytes);
        String text = entry instanceof FileEntry file && bytes.length <= LARGEST_TEXT ? file.text() : null;
        if (image != null) {
            add(new Picture(image));
        } else if (text != null) {
            String ending = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            area = new CodeArea(SYNTAX.getOrDefault(ending, SyntaxConstants.SYNTAX_STYLE_NONE), true);
            loaded = text.replace("\r\n", "\n");
            replacing = true;
            area.setText(loaded);
            replacing = false;
            area.editor().getDocument().addDocumentListener(Swing.onChange(() -> {
                boolean now = !replacing && !area.text().equals(loaded);
                if (now != dirty) {
                    dirty = now;
                    bench.editors.refresh(this);
                }
            }));
            add(area);
        } else {
            HexPane hex = new HexPane();
            hex.show(bytes);
            add(Swing.scroll(hex));
        }
        revalidate();
        repaint();
    }

    private BufferedImage picture(byte[] bytes) {
        if (!path.toLowerCase(Locale.ROOT).matches(".*\\.(png|jpe?g|gif|bmp|ico|wbmp)") || bytes.length > 64 << 20) {
            return null;
        }
        try {
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException | RuntimeException e) {
            // Obfuscators like to break pictures as well. The bytes can still be looked at.
            return null;
        }
    }

    /** A picture at its own size, or smaller when it does not fit. */
    private static final class Picture extends JComponent {
        private final BufferedImage image;

        Picture(BufferedImage image) {
            this.image = image;
            setPreferredSize(new Dimension(image.getWidth(), image.getHeight()));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics;
            g.setColor(Themes.color("surface"));
            g.fillRect(0, 0, getWidth(), getHeight());
            double scale = Math.min((getWidth() - 40.0) / image.getWidth(), (getHeight() - 70.0) / image.getHeight());
            // Small icons are easier to judge when they are enlarged in whole steps.
            scale = scale >= 2 ? Math.min(8, Math.floor(scale)) : Math.min(1, scale);
            int width = (int) (image.getWidth() * scale);
            int height = (int) (image.getHeight() * scale);
            int x = (getWidth() - width) / 2;
            int y = (getHeight() - height - 30) / 2;
            g.setColor(Themes.color("raised"));
            g.fillRect(x, y, width, height);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, scale > 1 ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, x, y, width, height, null);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(Themes.text(0, false));
            g.setColor(Themes.color("muted"));
            String size = image.getWidth() + " × " + image.getHeight();
            g.drawString(size, (getWidth() - g.getFontMetrics().stringWidth(size)) / 2, y + height + 24);
        }
    }

    /** The text, or null for pictures and other binary files. */
    CodeArea area() {
        return area;
    }

    void goToLine(int line) {
        if (area != null) {
            area.goToLine(line, 1);
        }
    }

    @Override
    public JComponent component() {
        return this;
    }

    @Override
    public String title() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    @Override
    public Icon icon() {
        return Icons.FILE;
    }

    @Override
    public String explanation() {
        return (container.role() == Container.Role.EMBEDDED ? container.id() + "!/" : "") + path + " in " + workspace.name();
    }

    @Override
    public Workspace workspace() {
        return workspace;
    }

    @Override
    public boolean isDirty() {
        return dirty;
    }

    @Override
    public void save() {
        if (!dirty) {
            return;
        }
        String text = area.text();
        // Keep the line ends the file came with; manifests depend on them.
        boolean windows = container.entry(path) instanceof FileEntry file && file.text() != null && file.text().contains("\r\n");
        loaded = text;
        dirty = false;
        bench.editors.refresh(this);
        byte[] bytes = (windows ? text.replace("\n", "\r\n") : text).getBytes(StandardCharsets.UTF_8);
        workspace.edit("Edit " + title(), edit -> edit.put(container, new FileEntry(path, bytes)));
        bench.status("Changed " + title());
    }

    @Override
    public boolean changed(WorkspaceEvent event) {
        if (event.workspace() != workspace) {
            return true;
        }
        if (event.kind() == WorkspaceEvent.Kind.CLOSED || container.entry(path) == null) {
            return false;
        }
        boolean concerned = event.kind() == WorkspaceEvent.Kind.EDITED && event.change().changes().stream().anyMatch(change -> change.container() == container && change.path().equals(path));
        if (concerned && !dirty && !(area != null && container.entry(path) instanceof FileEntry file && loaded.equals(String.valueOf(file.text()).replace("\r\n", "\n")))) {
            load();
        }
        return true;
    }

    @Override
    public boolean requestFocusInWindow() {
        return area != null ? area.requestFocusInWindow() : super.requestFocusInWindow();
    }
}
