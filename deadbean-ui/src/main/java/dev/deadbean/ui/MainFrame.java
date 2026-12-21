package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;

import dev.deadbean.plugin.Command;
import dev.deadbean.plugin.MenuAction;
import dev.deadbean.plugin.Panel;
import dev.deadbean.workspace.Workspace;

/** The window: menus, tool bar, program tree, tabs, lower panel and status bar. */
final class MainFrame extends JFrame {
    private static final List<String> MENUS = List.of("File", "Edit", "Go", "View", "Analyze", "Tools", "Plugins", "Help");

    private final Workbench bench;
    private final ProgramTree tree;
    private final OutlinePanel outline;
    private final SearchPanel search;
    private final HistoryPanel history;
    private final JTextArea log = new JTextArea();
    private final JTabbedPane tools = new JTabbedPane();
    private final JSplitPane withTools;
    private final JSplitPane withOutline;
    private final JSplitPane withTree;
    private final JLabel message = new JLabel(" ");
    private final JLabel program = Swing.hint("");
    private final JButton agents = new JButton(Icons.AGENT);
    private final Palette palette;
    private final Map<String, JMenuItem> items = new LinkedHashMap<>();
    private final Map<String, JButton> buttons = new LinkedHashMap<>();
    private final Map<Panel, Component> pluginPanels = new LinkedHashMap<>();
    private final Timer clearMessage;
    private int toolsHeight = 260;
    private int outlineWidth = 260;
    private long lastShift;

    MainFrame(Workbench bench) {
        super("DeadBean");
        this.bench = bench;
        setIconImages(Themes.windowIcons());
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        tree = new ProgramTree(bench);
        outline = new OutlinePanel(bench);
        search = new SearchPanel(bench);
        history = new HistoryPanel(bench);
        palette = new Palette(bench);

        setJMenuBar(menus());
        JPanel root = new JPanel(new BorderLayout());
        root.add(toolbar(), BorderLayout.PAGE_START);
        log.setEditable(false);
        log.setFont(Themes.code().deriveFont(12f));
        log.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
        tools.addTab("Search", search);
        tools.addTab("History", history);
        tools.addTab("Agents", bench.agentPanel);
        tools.addTab("Log", Swing.scroll(log));
        tools.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
        tools.putClientProperty("JTabbedPane.tabHeight", 30);
        JButton hide = Swing.toolButton(Icons.DOWN, "Hide (Ctrl+J)", this::toggleTools);
        JPanel corner = new JPanel(new FlowLayout(FlowLayout.TRAILING, 4, 2));
        corner.setOpaque(false);
        corner.add(hide);
        tools.putClientProperty("JTabbedPane.trailingComponent", corner);

        withTools = split(JSplitPane.VERTICAL_SPLIT, bench.editors, tools, 1);
        withOutline = split(JSplitPane.HORIZONTAL_SPLIT, withTools, outline, 1);
        withTree = split(JSplitPane.HORIZONTAL_SPLIT, tree, withOutline, 0);
        root.add(withTree, BorderLayout.CENTER);
        root.add(statusBar(), BorderLayout.PAGE_END);
        setContentPane(root);
        tools.setVisible(false);
        outline.setVisible(false);
        tree.setVisible(false);
        clearMessage = new Timer(8_000, e -> message.setText(" "));
        clearMessage.setRepeats(false);

        FileDrop.install(root, bench::open);
        FileDrop.install(getRootPane(), bench::open);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                bench.quit();
            }
        });
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(this::onShift);
        restoreBounds();
        updateActions();
    }

    private static JSplitPane split(int orientation, Component first, Component second, double weight) {
        JSplitPane split = new JSplitPane(orientation, first, second);
        split.setBorder(BorderFactory.createEmptyBorder());
        split.setResizeWeight(weight);
        return split;
    }

    // ---- window

    private void restoreBounds() {
        String[] parts = bench.app.settings().get("ui.window", "").split(",");
        Rectangle bounds = new Rectangle(0, 0, 1360, 860);
        boolean placed = false;
        if (parts.length == 4) {
            try {
                bounds = new Rectangle(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
                // The screen it was on may be gone.
                for (GraphicsDevice device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                    for (GraphicsConfiguration configuration : device.getConfigurations()) {
                        placed |= configuration.getBounds().contains(bounds.x + bounds.width / 2, bounds.y + 20);
                    }
                }
            } catch (NumberFormatException e) {
                bounds = new Rectangle(0, 0, 1360, 860);
            }
        }
        setSize(Math.max(640, bounds.width), Math.max(420, bounds.height));
        if (placed) {
            setLocation(bounds.x, bounds.y);
        } else {
            setLocationRelativeTo(null);
        }
        if (bench.app.settings().get("ui.maximized", false)) {
            setExtendedState(MAXIMIZED_BOTH);
        }
    }

    void storeBounds() {
        boolean maximized = (getExtendedState() & MAXIMIZED_BOTH) == MAXIMIZED_BOTH;
        bench.app.settings().set("ui.maximized", maximized);
        if (!maximized) {
            bench.app.settings().set("ui.window", getX() + "," + getY() + "," + getWidth() + "," + getHeight());
        }
    }

    /** Pressing Shift twice opens the search for everything. */
    private boolean onShift(KeyEvent e) {
        if (e.getID() == KeyEvent.KEY_PRESSED && e.getKeyCode() != KeyEvent.VK_SHIFT) {
            lastShift = 0;
        } else if (e.getID() == KeyEvent.KEY_RELEASED && e.getKeyCode() == KeyEvent.VK_SHIFT && isActive() && e.getModifiersEx() == 0) {
            if (e.getWhen() - lastShift < 350) {
                lastShift = 0;
                palette("");
            } else {
                lastShift = e.getWhen();
            }
        }
        return false;
    }

    // ---- menus and tool bar

    static String describe(KeyStroke key) {
        String modifiers = InputEvent.getModifiersExText(key.getModifiers());
        return (modifiers.isEmpty() ? "" : modifiers + "+") + KeyEvent.getKeyText(key.getKeyCode());
    }

    private JMenuBar menus() {
        JMenuBar bar = new JMenuBar();
        for (String name : MENUS) {
            JMenu menu = new JMenu(name);
            menu.addMenuListener(new MenuListener() {
                @Override
                public void menuSelected(MenuEvent e) {
                    if (name.equals("Plugins")) {
                        fillPlugins(menu);
                    }
                    updateActions();
                }

                @Override
                public void menuDeselected(MenuEvent e) {
                    // Shortcuts have to work whether or not the state was up to date when the menu closed.
                    items.values().forEach(item -> item.setEnabled(true));
                }

                @Override
                public void menuCanceled(MenuEvent e) {
                    menuDeselected(e);
                }
            });
            for (Actions.Command command : bench.actions.commands()) {
                if (!command.group().equals(name)) {
                    continue;
                }
                if (command.title().isEmpty()) {
                    menu.addSeparator();
                    continue;
                }
                JMenuItem item = new JMenuItem(command.title(), command.icon());
                item.setAccelerator(command.key());
                item.addActionListener(e -> run(command));
                items.put(command.id(), item);
                menu.add(item);
            }
            bar.add(menu);
        }
        return bar;
    }

    private void run(Actions.Command command) {
        if (command.enabled().getAsBoolean()) {
            command.run().run();
        }
        updateActions();
    }

    private void fillPlugins(JMenu menu) {
        menu.removeAll();
        List<Actions.Command> more = pluginCommands();
        for (Actions.Command command : more) {
            JMenuItem item = new JMenuItem(command.title());
            item.addActionListener(e -> run(command));
            menu.add(item);
        }
        for (Panel panel : bench.app.plugins().panels()) {
            JMenuItem item = new JMenuItem("Show " + panel.title());
            item.addActionListener(e -> show(panel));
            menu.add(item);
        }
        if (menu.getItemCount() > 0) {
            menu.addSeparator();
        }
        JMenuItem manage = new JMenuItem("Manage plugins...", Icons.PLUGIN);
        manage.addActionListener(e -> bench.dialogs.plugins());
        menu.add(manage);
    }

    /** What plugins added to the menu, in the same form as DeadBean's own commands. */
    private List<Actions.Command> pluginCommands() {
        List<Actions.Command> commands = new ArrayList<>();
        for (MenuAction action : bench.app.plugins().menuActions()) {
            if (action.place() == MenuAction.Place.MENU) {
                commands.add(new Actions.Command("plugin:" + action.title(), action.title(), "Plugins", null, Icons.PLUGIN, () -> true,
                        () -> bench.actions.runPluginAction(action, bench.app.active(), null, null)));
            }
        }
        return commands;
    }

    /** Everything the command palette offers. */
    List<Actions.Command> commands() {
        List<Actions.Command> all = new ArrayList<>(bench.actions.commands());
        all.addAll(pluginCommands());
        for (Command command : bench.app.plugins().commands()) {
            all.add(new Actions.Command("command:" + command.name(), command.description(), "Plugin command " + command.name(), null, Icons.PLUGIN, () -> true, () -> bench.runPluginCommand(command)));
        }
        return all;
    }

    private JComponent toolbar() {
        JToolBar bar = new JToolBar();
        bar.setFloatable(false);
        bar.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Themes.color("line")), BorderFactory.createEmptyBorder(4, 8, 4, 8)));
        for (String id : List.of("open", "export", "", "back", "forward", "", "undo", "redo", "", "overview", "search", "deobfuscate", "suggest-names", "run-method", "calls", "compare", "script")) {
            if (id.isEmpty()) {
                bar.addSeparator(new Dimension(12, 20));
                continue;
            }
            Actions.Command command = bench.actions.command(id);
            JButton button = Swing.toolButton(command.icon(), command.title().replace("...", "") + (command.key() == null ? "" : " (" + describe(command.key()) + ")"), () -> run(command));
            button.setFocusable(false);
            buttons.put(id, button);
            bar.add(button);
        }
        bar.add(Box.createHorizontalGlue());
        JButton find = new JButton("Search everything    Shift Shift", Icons.SEARCH);
        find.setForeground(Themes.color("muted"));
        find.setFocusable(false);
        find.setToolTipText("Classes, methods, fields, files and commands");
        find.addActionListener(e -> palette(""));
        bar.add(find);
        bar.add(Box.createHorizontalStrut(8));
        agents.setFocusable(false);
        agents.putClientProperty("JButton.buttonType", "toolBarButton");
        agents.addActionListener(e -> bench.dialogs.agents());
        bar.add(agents);
        updateAgents();
        return bar;
    }

    void updateAgents() {
        int clients = bench.server.clients();
        agents.setText(clients == 0 ? "Connect an agent" : clients == 1 ? "1 agent" : clients + " agents");
        agents.setForeground(clients == 0 ? null : Themes.color("good"));
        agents.setToolTipText(clients == 0 ? "Let an AI agent work on the open programs together with you" : "Connected AI agents, and what they may do");
        bench.agentPanel.update();
    }

    /** Enables what makes sense right now. */
    void updateActions() {
        for (Actions.Command command : bench.actions.commands()) {
            boolean enabled = command.enabled().getAsBoolean();
            JButton button = buttons.get(command.id());
            if (button != null) {
                button.setEnabled(enabled);
            }
            JMenuItem item = items.get(command.id());
            if (item != null && item.getParent() != null && item.getParent().isVisible()) {
                item.setEnabled(enabled);
            }
        }
    }

    // ---- status bar

    private JComponent statusBar() {
        JPanel bar = new JPanel(new BorderLayout(16, 0));
        bar.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Themes.color("line")), BorderFactory.createEmptyBorder(4, 12, 4, 12)));
        bar.add(message, BorderLayout.CENTER);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 16, 0));
        right.add(bench.tasks.panel());
        right.add(program);
        bar.add(right, BorderLayout.EAST);
        bar.setPreferredSize(new Dimension(100, 30));
        return bar;
    }

    void status(String text) {
        message.setText(text.lines().findFirst().orElse(" "));
        message.setToolTipText(text);
        clearMessage.restart();
    }

    void showProgram(Workspace workspace) {
        if (tree.isVisible() == bench.app.workspaces().isEmpty()) {
            tree.setVisible(!bench.app.workspaces().isEmpty());
            withTree.setDividerLocation(300);
        }
        setTitle(workspace == null ? "DeadBean" : (workspace.isModified() ? "● " : "") + workspace.name() + " - DeadBean");
        program.setText(workspace == null ? "" : dev.deadbean.Reports.count(workspace.primary().classes().size(), "class", "classes"));
        history.refresh();
        updateActions();
    }

    void addLog(String line) {
        log.append(line + "\n");
        if (log.getDocument().getLength() > 500_000) {
            log.setText(log.getText().substring(250_000));
        }
        log.setCaretPosition(log.getDocument().getLength());
    }

    // ---- parts

    ProgramTree tree() {
        return tree;
    }

    OutlinePanel outline() {
        return outline;
    }

    HistoryPanel history() {
        return history;
    }

    SearchPanel searchPanel() {
        return search;
    }

    Palette palettePanel() {
        return palette;
    }

    void palette(String start) {
        palette.open(getLayeredPane(), start);
    }

    private void showTools(boolean visible) {
        if (tools.isVisible() == visible) {
            return;
        }
        if (!visible) {
            toolsHeight = Math.max(120, withTools.getHeight() - withTools.getDividerLocation());
        }
        tools.setVisible(visible);
        if (visible) {
            withTools.setDividerLocation(Math.max(120, withTools.getHeight() - toolsHeight));
        }
        withTools.revalidate();
    }

    void toggleTools() {
        showTools(!tools.isVisible());
    }

    void showOutline(boolean visible) {
        if (outline.isVisible() == visible) {
            return;
        }
        if (!visible) {
            outlineWidth = Math.max(140, withOutline.getWidth() - withOutline.getDividerLocation());
        }
        outline.setVisible(visible);
        if (visible) {
            SwingUtilities.invokeLater(() -> withOutline.setDividerLocation(Math.max(200, withOutline.getWidth() - outlineWidth)));
        }
        withOutline.revalidate();
    }

    void toggleOutline() {
        bench.app.settings().set("ui.outline", !outline.isVisible());
        showOutline(!outline.isVisible());
    }

    void search(String suggestion) {
        showTools(true);
        tools.setSelectedComponent(search);
        search.open(suggestion);
    }

    void showHistory() {
        showTools(true);
        tools.setSelectedComponent(history);
    }

    void showAgents() {
        showTools(true);
        tools.setSelectedComponent(bench.agentPanel);
    }

    /** Adds results as a tab of their own, which can be closed. */
    void showResults(String title, JComponent content) {
        int existing = tools.indexOfTab(title);
        if (existing >= 0) {
            tools.removeTabAt(existing);
        }
        content.putClientProperty("JTabbedPane.tabClosable", true);
        content.putClientProperty("JTabbedPane.tabCloseCallback", (BiConsumer<JTabbedPane, Integer>) JTabbedPane::removeTabAt);
        tools.addTab(title, content);
        showTools(true);
        tools.setSelectedComponent(content);
        // Old results are seldom looked at again.
        long closable = 0;
        for (int i = tools.getTabCount() - 1; i >= 0; i--) {
            if (((JComponent) tools.getComponentAt(i)).getClientProperty("JTabbedPane.tabClosable") != null && ++closable > 12) {
                tools.removeTabAt(i);
            }
        }
    }

    /** Shows a tool window that belongs to a plugin. */
    void show(Panel panel) {
        Component content = pluginPanels.computeIfAbsent(panel, key -> {
            try {
                return key.content().apply(new PluginTarget(bench, bench.app.active(), null, null));
            } catch (RuntimeException | LinkageError e) {
                bench.fail("Show " + key.title(), e);
                return null;
            }
        });
        if (content != null) {
            showResults(panel.title(), (JComponent) content);
        }
    }

    /** Takes away the tool windows of plugins that are no longer there. */
    void pluginsChanged() {
        pluginPanels.entrySet().removeIf(entry -> {
            boolean gone = !bench.app.plugins().panels().contains(entry.getKey());
            if (gone) {
                tools.remove(entry.getValue());
            }
            return gone;
        });
    }
}
