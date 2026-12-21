package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import dev.deadbean.util.Names;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.ClassEntry;
import dev.deadbean.workspace.Container;
import dev.deadbean.workspace.Describe;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.MemberInfo;
import dev.deadbean.workspace.Workspace;

/** Finds classes, members, files and commands by a few letters of their name. */
final class Palette extends JPanel {
    private static final int MOST = 80;

    /** @param detail quieter text after the title */
    private record Item(String title, String detail, Icon icon, int score, Runnable action) {
    }

    private final Workbench bench;
    private final JTextField text = new JTextField();
    private final DefaultListModel<Item> model = new DefaultListModel<>();
    private final JList<Item> list = new JList<>(model);
    private final JPanel box = new JPanel(new BorderLayout());
    private final Timer delay;
    private Tasks.Running searching;
    private Component focusBefore;

    Palette(Workbench bench) {
        super(null);
        this.bench = bench;
        setOpaque(false);
        setVisible(false);
        text.putClientProperty("JTextField.placeholderText", "Classes, methods, fields and files.   > for commands");
        text.putClientProperty("JTextField.leadingIcon", Icons.SEARCH);
        text.setFont(Themes.text(2, false));
        text.setBorder(BorderFactory.createEmptyBorder(8, 6, 8, 6));
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFocusable(false);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> owner, Object value, int index, boolean selected, boolean focused) {
                Item item = (Item) value;
                super.getListCellRendererComponent(owner, "<html>" + item.title().replace("&", "&amp;").replace("<", "&lt;") + "  <span style='color:#"
                        + String.format("%06x", Themes.color("muted").getRGB() & 0xFFFFFF) + "'>" + item.detail().replace("&", "&amp;").replace("<", "&lt;") + "</span></html>", index, selected, focused);
                setIcon(item.icon());
                setIconTextGap(10);
                return this;
            }
        });
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                activate();
            }
        });
        box.add(text, BorderLayout.PAGE_START);
        JScrollPane scroll = Swing.scroll(list);
        scroll.setBorder(BorderFactory.createEmptyBorder(6, 0, 0, 0));
        box.add(scroll, BorderLayout.CENTER);
        box.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        box.setOpaque(false);
        add(box);
        delay = new Timer(60, e -> search());
        delay.setRepeats(false);
        text.getDocument().addDocumentListener(Swing.onChange(delay::restart));
        key(KeyEvent.VK_DOWN, () -> move(1));
        key(KeyEvent.VK_UP, () -> move(-1));
        key(KeyEvent.VK_PAGE_DOWN, () -> move(10));
        key(KeyEvent.VK_PAGE_UP, () -> move(-10));
        key(KeyEvent.VK_ENTER, this::activate);
        key(KeyEvent.VK_ESCAPE, this::close);
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                close();
            }
        });
    }

    private void key(int code, Runnable action) {
        text.getInputMap().put(KeyStroke.getKeyStroke(code, 0), "palette" + code);
        text.getActionMap().put("palette" + code, Swing.action(action));
    }

    private void move(int step) {
        if (!model.isEmpty()) {
            int next = Math.clamp((long) list.getSelectedIndex() + step, 0, model.size() - 1);
            list.setSelectedIndex(next);
            list.ensureIndexIsVisible(next);
        }
    }

    private void activate() {
        Item item = list.getSelectedValue();
        close();
        if (item != null) {
            SwingUtilities.invokeLater(item.action());
        }
    }

    /** @param start {@code >} for commands, {@code @} for classes, or nothing for everything */
    void open(JLayeredPane layers, String start) {
        focusBefore = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (getParent() != layers) {
            layers.add(this, JLayeredPane.MODAL_LAYER);
        }
        setBounds(0, 0, layers.getWidth(), layers.getHeight());
        text.setText(start);
        setVisible(true);
        doLayout();
        text.requestFocusInWindow();
        text.setCaretPosition(start.length());
        search();
    }

    void close() {
        setVisible(false);
        if (focusBefore instanceof JComponent component) {
            component.requestFocusInWindow();
        }
    }

    @Override
    public void doLayout() {
        int width = Math.min(720, getWidth() - 80);
        int rows = Math.clamp(model.size(), 1, 14);
        int row = model.isEmpty() ? 26 : list.getCellBounds(0, 0) == null ? 26 : list.getCellBounds(0, 0).height;
        int height = Math.min(text.getPreferredSize().height + 28 + rows * row, getHeight() - 140);
        box.setBounds((getWidth() - width) / 2, 70, width, height);
        box.validate();
    }

    @Override
    public Dimension getPreferredSize() {
        return getParent() == null ? new Dimension(800, 600) : getParent().getSize();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Color shadow = Themes.color("shadow");
        for (int i = 14; i > 0; i -= 2) {
            g.setColor(new Color(shadow.getRed(), shadow.getGreen(), shadow.getBlue(), shadow.getAlpha() / 9));
            g.fillRoundRect(box.getX() - i, box.getY() - i + 5, box.getWidth() + 2 * i, box.getHeight() + 2 * i, 24, 24);
        }
        g.setColor(Themes.color("raised"));
        g.fillRoundRect(box.getX(), box.getY(), box.getWidth(), box.getHeight(), 16, 16);
        g.setColor(Themes.color("line"));
        g.drawRoundRect(box.getX(), box.getY(), box.getWidth() - 1, box.getHeight() - 1, 16, 16);
        g.dispose();
    }

    // ---- searching

    private void search() {
        String wanted = text.getText();
        if (searching != null) {
            searching.cancel();
        }
        if (wanted.startsWith(">")) {
            show(commands(wanted.substring(1).strip()));
            return;
        }
        boolean onlyClasses = wanted.startsWith("@");
        String name = (onlyClasses ? wanted.substring(1) : wanted).strip();
        Workspace active = bench.app.active();
        searching = bench.tasks.quietly("Finding", work -> find(active, name, onlyClasses, work), found -> {
            List<Item> all = new ArrayList<>(found);
            if (!onlyClasses) {
                all.addAll(commands(name));
            }
            all.sort(Comparator.comparingInt(Item::score).reversed().thenComparing(item -> item.title().length()));
            show(all);
        }, problem -> { });
    }

    private void show(List<Item> items) {
        model.clear();
        items.stream().limit(MOST).forEach(model::addElement);
        if (!model.isEmpty()) {
            list.setSelectedIndex(0);
            list.ensureIndexIsVisible(0);
        }
        doLayout();
        repaint();
    }

    private List<Item> commands(String wanted) {
        List<Item> found = new ArrayList<>();
        for (Actions.Command command : bench.frame.commands()) {
            int score = wanted.isEmpty() ? 1 : score(command.title(), wanted) - 60;
            if (!command.title().isEmpty() && score > 0 && command.enabled().getAsBoolean()) {
                String key = command.key() == null ? "" : ",  " + MainFrame.describe(command.key());
                found.add(new Item(command.title().replace("...", ""), command.group() + key, command.icon() == null ? Icons.TERMINAL : command.icon(), score, command.run()));
            }
        }
        if (!wanted.isEmpty()) {
            found.sort(Comparator.comparingInt(Item::score).reversed());
        }
        return found;
    }

    private List<Item> find(Workspace workspace, String wanted, boolean onlyClasses, Work work) {
        List<Item> found = new ArrayList<>();
        if (workspace == null || wanted.isEmpty() && !onlyClasses) {
            return found;
        }
        for (ClassEntry entry : workspace.classes(true)) {
            work.check();
            String simple = Names.simple(entry.name());
            int score = wanted.isEmpty() ? 1 : wanted.contains(".") || wanted.contains("/") ? score(Names.dotted(entry.name()), wanted.replace('/', '.')) : score(simple, wanted);
            if (score > 0) {
                found.add(new Item(simple, Names.dotted(Names.packageOf(entry.name())), Icons.of(entry.info()), score + 20, () -> open(workspace, entry.name(), null, null)));
            }
            if (onlyClasses || wanted.length() < 2) {
                continue;
            }
            for (List<MemberInfo> members : List.of(entry.info().methods(), entry.info().fields())) {
                for (MemberInfo member : members) {
                    int points = member.name().startsWith("<") ? 0 : score(member.name(), wanted);
                    if (points > 40) {
                        found.add(new Item(Describe.member(member.id()), Names.dotted(entry.name()), Icons.of(member), points, () -> open(workspace, entry.name(), member.name(), member.desc())));
                    }
                }
            }
        }
        if (!onlyClasses) {
            for (Container container : workspace.editable()) {
                for (FileEntry file : container.files()) {
                    int score = score(file.path().substring(file.path().lastIndexOf('/') + 1), wanted);
                    if (score > 40) {
                        found.add(new Item(file.path().substring(file.path().lastIndexOf('/') + 1), file.path(), Icons.FILE, score - 5, () -> bench.openFile(workspace, container, file.path())));
                    }
                }
            }
        }
        found.sort(Comparator.comparingInt(Item::score).reversed().thenComparing(item -> item.title().length()).thenComparing(Item::title));
        return found.size() > MOST ? found.subList(0, MOST) : found;
    }

    private void open(Workspace workspace, String type, String name, String desc) {
        bench.navigator.remember();
        bench.openClass(workspace, type, name, desc);
    }

    /** How well a name fits what was typed: 0 for not at all, up to about 120 for the same. */
    static int score(String name, String wanted) {
        String lower = name.toLowerCase(Locale.ROOT);
        String small = wanted.toLowerCase(Locale.ROOT);
        if (lower.equals(small)) {
            return 120;
        }
        if (lower.startsWith(small)) {
            return 100;
        }
        int at = lower.indexOf(small);
        if (at > 0) {
            boolean word = !Character.isLetterOrDigit(name.charAt(at - 1)) || Character.isUpperCase(name.charAt(at));
            return word ? 85 : 60;
        }
        // The first letters of the words: "scb" finds StringConcatBuilder.
        StringBuilder initials = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (i == 0 || Character.isUpperCase(c) || !Character.isLetterOrDigit(name.charAt(i - 1))) {
                initials.append(Character.toLowerCase(c));
            }
        }
        if (small.length() > 1 && initials.toString().startsWith(small)) {
            return 80;
        }
        int position = 0;
        for (char c : small.toCharArray()) {
            position = lower.indexOf(c, position) + 1;
            if (position == 0) {
                return 0;
            }
        }
        return small.length() > 2 ? 30 : 0;
    }

    /** What is listed for a text, for tests. */
    List<String> titles() {
        List<String> titles = new ArrayList<>();
        for (int i = 0; i < model.size(); i++) {
            titles.add(model.get(i).title());
        }
        return titles;
    }
}
