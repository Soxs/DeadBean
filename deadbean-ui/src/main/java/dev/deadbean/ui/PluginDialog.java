package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;

import com.formdev.flatlaf.util.SystemFileChooser;
import dev.deadbean.plugin.PluginCatalog;
import dev.deadbean.plugin.PluginInfo;
import dev.deadbean.plugin.PluginManager;
import dev.deadbean.plugin.PluginProject;
import dev.deadbean.plugin.PluginSource;

/** Installed plugins, and those that can be installed. */
final class PluginDialog extends JDialog {
    private final Workbench bench;
    private final JPanel installed = column();
    private final JPanel available = column();
    private final JTextField filter = new JTextField(24);
    private final Runnable listener = () -> javax.swing.SwingUtilities.invokeLater(this::refresh);
    private List<PluginCatalog.Item> items = List.of();

    PluginDialog(Workbench bench) {
        super(bench.frame, "Plugins", false);
        this.bench = bench;
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Installed", Swing.scroll(installed));
        JPanel catalog = new JPanel(new BorderLayout());
        filter.putClientProperty("JTextField.placeholderText", "Search the catalog");
        filter.putClientProperty("JTextField.leadingIcon", Icons.SEARCH);
        filter.getDocument().addDocumentListener(Swing.onChange(this::showItems));
        catalog.add(Swing.padded(filter, 10, 14, 4, 14), BorderLayout.PAGE_START);
        catalog.add(Swing.scroll(available), BorderLayout.CENTER);
        tabs.addTab("Catalog", catalog);
        tabs.addChangeListener(e -> {
            if (tabs.getSelectedIndex() == 1 && items.isEmpty()) {
                loadCatalog();
            }
        });
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        left.add(Swing.button("Install from GitHub...", this::installFromGitHub));
        left.add(Swing.button("Install from file...", this::installFromFile));
        left.add(Swing.button("Write a plugin...", this::create));
        left.setBorder(BorderFactory.createEmptyBorder(0, -6, 0, 0));
        JPanel content = new JPanel(new BorderLayout());
        content.setBorder(BorderFactory.createEmptyBorder(6, 14, 14, 14));
        content.add(tabs, BorderLayout.CENTER);
        content.add(Swing.buttons(left, Swing.button("Close", this::dispose)), BorderLayout.PAGE_END);
        content.setPreferredSize(new Dimension(680, 480));
        setContentPane(content);
        refresh();
        bench.app.plugins().addListener(listener);
        Swing.finish(this, null);
    }

    @Override
    public void dispose() {
        bench.app.plugins().removeListener(listener);
        super.dispose();
    }

    private static JPanel column() {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 14, 14, 14));
        return panel;
    }

    /** One plugin with its description and buttons. */
    private static JComponent entry(String name, String version, String text, String color, JButton... buttons) {
        JPanel row = new JPanel(new BorderLayout(12, 2));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Themes.color("line")), BorderFactory.createEmptyBorder(10, 0, 10, 0)));
        JPanel words = new JPanel(new BorderLayout(0, 3));
        JLabel title = new JLabel("<html><b>" + name.replace("<", "&lt;") + "</b>  <span style='color:#" + String.format("%06x", Themes.color("muted").getRGB() & 0xFFFFFF) + "'>" + version + "</span></html>");
        words.add(title, BorderLayout.PAGE_START);
        JLabel description = Swing.paragraph(text.replace("&", "&amp;").replace("<", "&lt;"), 330);
        description.setForeground(Themes.color(color));
        words.add(description, BorderLayout.CENTER);
        row.add(words, BorderLayout.CENTER);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        for (JButton button : buttons) {
            right.add(button);
        }
        row.add(right, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return row;
    }

    private void refresh() {
        installed.removeAll();
        List<PluginManager.Loaded> plugins = bench.app.plugins().plugins();
        for (PluginManager.Loaded plugin : plugins) {
            PluginInfo info = plugin.info();
            boolean on = plugin.state() != PluginManager.State.DISABLED;
            installed.add(entry(info.name(), info.version() + (info.author().isBlank() ? "" : ", by " + info.author()) + (on ? "" : ", off"),
                    plugin.problem() != null ? plugin.problem() : info.description(), plugin.problem() != null ? "bad" : "muted",
                    Swing.button(on ? "Turn off" : "Turn on", () -> bench.tasks.run("Changing plugins", work -> {
                        bench.app.plugins().setEnabled(info.id(), !on);
                        return null;
                    }, done -> { })), Swing.button("Remove", () -> remove(info))));
        }
        if (plugins.isEmpty()) {
            installed.add(Box.createVerticalStrut(10));
            installed.add(Swing.paragraph("No plugins are installed. The catalog has some to start with, and writing one takes a few minutes: DeadBean creates a working project and builds it, without any other tools.", 460));
        }
        installed.revalidate();
        installed.repaint();
        showItems();
    }

    private void remove(PluginInfo info) {
        bench.tasks.run("Removing " + info.name(), work -> {
            bench.app.plugins().uninstall(info.id());
            return null;
        }, done -> bench.status("Removed " + info.name()));
    }

    private void loadCatalog() {
        available.removeAll();
        available.add(Swing.hint("Loading..."));
        bench.tasks.quietly("Loading the catalog", work -> PluginSource.catalog(bench.app).fetch(), found -> {
            items = found;
            showItems();
        }, problem -> {
            available.removeAll();
            available.add(Swing.paragraph("The catalog could not be loaded: " + problem.getMessage(), 460));
            available.revalidate();
            available.repaint();
        });
    }

    private void showItems() {
        if (items.isEmpty()) {
            return;
        }
        available.removeAll();
        String wanted = filter.getText().toLowerCase(Locale.ROOT);
        for (PluginCatalog.Item item : items) {
            if (!(item.name() + " " + item.description() + " " + item.tags()).toLowerCase(Locale.ROOT).contains(wanted)) {
                continue;
            }
            PluginManager.Loaded present = bench.app.plugins().plugins().stream().filter(plugin -> plugin.info().id().equals(item.id())).findFirst().orElse(null);
            boolean newer = present != null && PluginInfo.compareVersions(item.version(), present.info().version()) > 0;
            JButton button = Swing.button(present == null ? "Install" : newer ? "Update" : "Installed", () -> install(item.id(), item.name()));
            button.setEnabled(present == null || newer);
            available.add(entry(item.name(), item.version() + (item.author().isBlank() ? "" : ", by " + item.author()), item.description(), "muted", button));
        }
        available.revalidate();
        available.repaint();
    }

    private void install(String source, String name) {
        int answer = JOptionPane.showConfirmDialog(this, "Install " + name + "?\nPlugins can do everything you can do on this computer, so install only what you trust.", "Install plugin",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) {
            return;
        }
        bench.tasks.run("Installing " + name, work -> PluginSource.install(bench.app, source), plugin -> {
            if (plugin.state() == PluginManager.State.FAILED) {
                bench.dialogs.message(plugin.info().name() + " does not start", plugin.problem());
            } else {
                bench.status("Installed " + plugin.info().name());
            }
        });
    }

    private void installFromGitHub() {
        String repository = JOptionPane.showInputDialog(this, "GitHub repository, as owner/repository. The jar of its latest release is installed.", "Install from GitHub", JOptionPane.PLAIN_MESSAGE);
        if (repository != null && !repository.isBlank()) {
            install(repository.strip(), repository.strip());
        }
    }

    private void installFromFile() {
        SystemFileChooser chooser = new SystemFileChooser();
        chooser.setDialogTitle("Install plugin");
        chooser.setFileFilter(new SystemFileChooser.FileNameExtensionFilter("Plugins", "jar"));
        if (chooser.showOpenDialog(this) == SystemFileChooser.APPROVE_OPTION) {
            install(chooser.getSelectedFile().getPath(), chooser.getSelectedFile().getName());
        }
    }

    private void create() {
        String id = JOptionPane.showInputDialog(this, "Short name of the plugin: lowercase letters, digits and dashes.", "my-plugin");
        if (id == null || id.isBlank()) {
            return;
        }
        SystemFileChooser chooser = new SystemFileChooser();
        chooser.setDialogTitle("Folder for the project");
        chooser.setFileSelectionMode(SystemFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) != SystemFileChooser.APPROVE_OPTION) {
            return;
        }
        File parent = chooser.getSelectedFile();
        Path folder = parent.toPath().resolve(id.strip());
        String wanted = id.strip();
        bench.tasks.run("Creating the project", work -> PluginProject.create(folder, wanted, Character.toUpperCase(wanted.charAt(0)) + wanted.substring(1).replace('-', ' '), null), files ->
                bench.dialogs.message("Created " + folder.getFileName(), "The project is in " + folder + ".\n\nIt works already. Build and install it with\n\ndeadbean plugin build \"" + folder + "\" --install\n\n"
                        + "or let a connected agent write the plugin for you. The plugins guide in the Help menu explains what plugins can do."));
    }
}
