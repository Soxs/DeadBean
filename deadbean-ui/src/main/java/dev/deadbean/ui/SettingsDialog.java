package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import dev.deadbean.Settings;
import dev.deadbean.decompile.DecompileService;

/** Preferences. Everything takes effect at once. */
final class SettingsDialog extends JDialog {
    private final JPanel form = new JPanel(new GridBagLayout());
    private int row;

    SettingsDialog(Workbench bench) {
        super(bench.frame, "Settings", false);
        Settings settings = bench.app.settings();

        JComboBox<String> theme = new JComboBox<>(new String[] {"Dark", "Light"});
        theme.setSelectedIndex(Themes.isDark() ? 0 : 1);
        theme.addActionListener(e -> bench.setTheme(theme.getSelectedIndex() == 0 ? "dark" : "light"));
        field("Theme", theme, null);

        JSpinner size = new JSpinner(new SpinnerNumberModel(Themes.codeSize(), Themes.SMALLEST_CODE, Themes.LARGEST_CODE, 1));
        size.addChangeListener(e -> {
            Themes.setCodeSize((Integer) size.getValue());
            settings.set("ui.codeSize", (Integer) size.getValue());
            bench.updateCodeAreas();
        });
        field("Code size", size, "Also with Ctrl and the mouse wheel in any editor");

        List<String[]> engines = JavaView.engines(bench.app.decompilers());
        JComboBox<String> engine = new JComboBox<>(engines.stream().map(item -> item[1]).toArray(String[]::new));
        for (int i = 0; i < engines.size(); i++) {
            if (engines.get(i)[0].equals(settings.get("decompile.engine", DecompileService.AUTO))) {
                engine.setSelectedIndex(i);
            }
        }
        engine.addActionListener(e -> settings.set("decompile.engine", engines.get(engine.getSelectedIndex())[0]));
        field("Decompiler", engine, "Automatic uses the first that succeeds. Tabs that are open keep theirs");

        JSpinner timeout = new JSpinner(new SpinnerNumberModel(settings.get("decompile.timeout", 60), 5, 3600, 5));
        timeout.addChangeListener(e -> settings.set("decompile.timeout", (Integer) timeout.getValue()));
        field("Time limit per class", timeout, "Seconds a decompiler may spend on one class");

        List<String> compilers = List.of("auto", "javac", "ecj");
        JComboBox<String> compiler = new JComboBox<>(new String[] {"Automatic", "javac, if this Java has one", "Eclipse compiler"});
        compiler.setSelectedIndex(Math.max(0, compilers.indexOf(settings.get("compile.engine", "auto"))));
        compiler.addActionListener(e -> settings.set("compile.engine", compilers.get(compiler.getSelectedIndex())));
        field("Compiler", compiler, "Turns edited Java back into bytecode");

        JCheckBox overview = new JCheckBox("Show the overview when a program is opened", settings.get("ui.overview", true));
        overview.addActionListener(e -> settings.set("ui.overview", overview.isSelected()));
        field("", overview, null);

        JPanel content = new JPanel(new BorderLayout());
        content.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));
        content.add(form, BorderLayout.CENTER);
        JLabel place = Swing.hint("Kept in " + bench.app.home());
        content.add(Swing.buttons(place, Swing.button("Close", this::dispose)), BorderLayout.PAGE_END);
        setContentPane(content);
        Swing.finish(this, null);
    }

    private void field(String label, Component component, String explanation) {
        form.add(new JLabel(label), new GridBagConstraints(0, row, 1, 1, 0, 0, GridBagConstraints.LINE_START, GridBagConstraints.NONE, new Insets(6, 0, explanation == null ? 6 : 0, 18), 0, 0));
        form.add(component, new GridBagConstraints(1, row, 1, 1, 1, 0, GridBagConstraints.LINE_START, component instanceof JComboBox ? GridBagConstraints.HORIZONTAL : GridBagConstraints.NONE,
                new Insets(6, 0, explanation == null ? 6 : 0, 0), 0, 0));
        row++;
        if (explanation != null) {
            form.add(Swing.hint(explanation), new GridBagConstraints(1, row, 1, 1, 1, 0, GridBagConstraints.LINE_START, GridBagConstraints.NONE, new Insets(2, 0, 8, 0), 0, 0));
            row++;
        }
    }
}
