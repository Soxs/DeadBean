package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Function;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;

import com.formdev.flatlaf.util.SystemFileChooser;
import dev.deadbean.DeadBean;
import dev.deadbean.Reports;
import dev.deadbean.analysis.VersionMatcher;
import dev.deadbean.asm.Diagnostic;
import dev.deadbean.attach.JvmService;
import dev.deadbean.compile.SourcePatcher;
import dev.deadbean.decompile.Decompilation;
import dev.deadbean.decompile.DecompileService;
import dev.deadbean.decompile.SourceExporter;
import dev.deadbean.mapping.MappingFormat;
import dev.deadbean.mapping.Mappings;
import dev.deadbean.mapping.NameGenerator;
import dev.deadbean.plugin.PluginManager;
import dev.deadbean.plugin.PluginSource;
import dev.deadbean.project.ProjectFile;
import dev.deadbean.search.SearchService;
import dev.deadbean.util.Names;
import dev.deadbean.workspace.FileEntry;
import dev.deadbean.workspace.Workspace;
import dev.deadbean.workspace.WorkspaceExporter;
import dev.deadbean.workspace.WorkspaceLoader;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;

/** Questions to the person. The larger ones have classes of their own. */
final class Dialogs {
    private final Workbench bench;
    /** Receives messages instead of the person, for tests. */
    BiConsumer<String, String> messages;

    Dialogs(Workbench bench) {
        this.bench = bench;
    }

    // ---- files

    private SystemFileChooser chooser(String title, String... extensions) {
        SystemFileChooser chooser = new SystemFileChooser();
        chooser.setDialogTitle(title);
        String folder = bench.app.settings().get("ui.folder", "");
        if (!folder.isEmpty() && Files.isDirectory(Path.of(folder))) {
            chooser.setCurrentDirectory(new File(folder));
        }
        if (extensions.length > 1) {
            String[] endings = java.util.Arrays.copyOfRange(extensions, 1, extensions.length);
            SystemFileChooser.FileNameExtensionFilter filter = new SystemFileChooser.FileNameExtensionFilter(extensions[0], endings);
            chooser.addChoosableFileFilter(filter);
            chooser.setFileFilter(filter);
        }
        return chooser;
    }

    private void remember(File chosen) {
        if (chosen != null && chosen.getParent() != null) {
            bench.app.settings().set("ui.folder", chosen.getParent());
        }
    }

    /** @param filter a description followed by endings, or nothing */
    private Path openFile(String title, String... filter) {
        SystemFileChooser chooser = chooser(title, filter);
        if (chooser.showOpenDialog(bench.frame) != SystemFileChooser.APPROVE_OPTION) {
            return null;
        }
        remember(chooser.getSelectedFile());
        return chooser.getSelectedFile().toPath();
    }

    /** Asks where to save. The system's dialog asks before it replaces something. */
    Path saveAs(String title, String name) {
        SystemFileChooser chooser = chooser(title);
        chooser.setSelectedFile(new File(chooser.getCurrentDirectory(), name));
        if (chooser.showSaveDialog(bench.frame) != SystemFileChooser.APPROVE_OPTION) {
            return null;
        }
        remember(chooser.getSelectedFile());
        return chooser.getSelectedFile().toPath();
    }

    void open() {
        List<String> endings = new ArrayList<>(List.of("Programs and projects", "jar", "war", "ear", "zip", "class", "jmod", "bean", "apk", "dex", "aar"));
        SystemFileChooser chooser = chooser("Open", endings.toArray(String[]::new));
        chooser.setMultiSelectionEnabled(true);
        if (chooser.showOpenDialog(bench.frame) == SystemFileChooser.APPROVE_OPTION) {
            File[] files = chooser.getSelectedFiles();
            remember(files.length == 0 ? null : files[0]);
            bench.open(List.of(files).stream().map(File::toPath).toList());
        }
    }

    void addLibrary() {
        Workspace workspace = bench.app.active();
        Path file = openFile("Add library", "Jars", "jar", "zip", "aar", "jmod");
        if (file != null) {
            bench.tasks.run("Reading the library", work -> bench.app.addLibrary(workspace, file, work), library -> bench.status("Added " + library.name()));
        }
    }

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    void saveProgram() {
        Workspace workspace = bench.app.active();
        String name = workspace.name();
        String ending = name.matches("(?i).*\\.(jar|war|ear|zip|class)") ? name.substring(name.lastIndexOf('.')) : ".jar";
        Path target = saveAs("Save program", stem(name) + "-changed" + ending);
        if (target != null) {
            bench.tasks.run("Saving", work -> WorkspaceExporter.export(workspace, target, work), result -> {
                bench.frame.updateActions();
                if (result.notes().isEmpty()) {
                    bench.status("Saved " + target);
                } else {
                    message("Saved " + target.getFileName(), String.join("\n", result.notes()));
                }
            });
        }
    }

    void saveProject() {
        Workspace workspace = bench.app.active();
        Path target = saveAs("Save project", stem(workspace.name()) + ProjectFile.EXTENSION);
        if (target != null) {
            Path file = target.toString().endsWith(ProjectFile.EXTENSION) ? target : target.resolveSibling(target.getFileName() + ProjectFile.EXTENSION);
            bench.tasks.run("Saving", work -> {
                ProjectFile.save(workspace, file);
                return file;
            }, saved -> {
                bench.remember(saved);
                bench.status("Saved " + saved);
            });
        }
    }

    void saveSources() {
        Workspace workspace = bench.app.active();
        Path target = saveAs("Save sources", stem(workspace.name()) + "-sources.zip");
        if (target != null) {
            bench.tasks.run("Decompiling", work -> SourceExporter.export(bench.app.decompilers(), workspace, target, DecompileService.AUTO, work), result -> {
                if (result.problems().isEmpty()) {
                    bench.status("Saved " + Reports.count(result.files(), "source file", "source files") + " to " + target);
                } else {
                    message("Saved " + Reports.count(result.files(), "source file", "source files"), "These classes could not be decompiled:\n"
                            + String.join("\n", result.problems().subList(0, Math.min(12, result.problems().size()))));
                }
            });
        }
    }

    void savePicture(BufferedImage image, String name) {
        Path target = saveAs("Save picture", name);
        if (target != null) {
            bench.tasks.run("Saving", work -> {
                ImageIO.write(image, "png", target.toFile());
                return target;
            }, saved -> bench.status("Saved " + saved));
        }
    }

    void openScript() {
        Path file = openFile("Open script", "Java", "java", "jsh", "txt");
        if (file != null) {
            bench.editors.open(new ScriptEditor(bench, file));
        }
    }

    void replaceFile(ProgramTree.Item item) {
        Path file = openFile("Replace " + item.label());
        if (file != null) {
            bench.tasks.run("Replacing", work -> {
                byte[] bytes = Files.readAllBytes(file);
                return item.workspace().edit("Replace " + item.label(), edit -> edit.put(item.container(), new FileEntry(item.name(), bytes)));
            }, done -> bench.status("Replaced " + item.label()));
        }
    }

    // ---- small questions

    void message(String title, String text) {
        if (messages != null) {
            messages.accept(title, text);
            return;
        }
        JTextArea area = new JTextArea(text);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setOpaque(false);
        area.setFont(Themes.text(0, false));
        area.setColumns(56);
        JScrollPane scroll = Swing.scroll(area);
        int lines = (int) text.lines().mapToLong(line -> 1 + line.length() / 80).sum();
        scroll.setPreferredSize(new Dimension(520, Math.clamp(lines * 22L + 12, 40, 420)));
        JOptionPane.showMessageDialog(bench.frame, scroll, title, JOptionPane.PLAIN_MESSAGE);
    }

    /**
     * Asks for a name.
     *
     * @param problem says what is wrong with a name, or returns null when it is fine
     * @return the name, or null when the person changed their mind or nothing
     */
    String name(String title, String current, String suggestion, Function<String, String> problem) {
        JDialog dialog = new JDialog(bench.frame, title, true);
        JTextField field = new JTextField(suggestion, 34);
        field.setFont(Themes.code());
        JLabel hint = Swing.hint(current);
        JButton ok = new JButton("Rename");
        JButton cancel = Swing.button("Cancel", dialog::dispose);
        String[] result = new String[1];
        ok.addActionListener(e -> {
            result[0] = field.getText().strip();
            dialog.dispose();
        });
        Runnable check = () -> {
            String text = field.getText().strip();
            String wrong = text.isEmpty() ? "" : problem.apply(text);
            ok.setEnabled(wrong == null && !text.equals(suggestion) || wrong == null && !text.equals(current) && !text.equals(suggestion));
            hint.setText(wrong != null && !wrong.isEmpty() ? wrong : current);
            hint.setForeground(Themes.color(wrong != null && !wrong.isEmpty() ? "bad" : "muted"));
            field.putClientProperty("JComponent.outline", wrong != null && !wrong.isEmpty() ? "error" : null);
        };
        field.getDocument().addDocumentListener(Swing.onChange(check));
        check.run();
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        field.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel buttons = Swing.buttons(null, ok, cancel);
        buttons.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(hint);
        content.add(Box.createVerticalStrut(6));
        content.add(field);
        content.add(buttons);
        dialog.setContentPane(content);
        Swing.finish(dialog, ok);
        field.selectAll();
        dialog.setVisible(true);
        return result[0];
    }

    /** Asks for longer text. Returns null when the person changed their mind. */
    String text(String title, String initial) {
        JTextArea area = new JTextArea(initial == null ? "" : initial, 8, 48);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JScrollPane scroll = new JScrollPane(area);
        javax.swing.SwingUtilities.invokeLater(area::requestFocusInWindow);
        int answer = JOptionPane.showConfirmDialog(bench.frame, scroll, title, JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        return answer == JOptionPane.OK_OPTION ? area.getText() : null;
    }

    /** A dialog with a title, an explanation, some content and buttons. */
    JDialog dialog(String title, String explanation, Component content, JComponentButtons buttons) {
        JDialog dialog = new JDialog(bench.frame, title, false);
        JPanel panel = new JPanel(new BorderLayout(0, 12));
        panel.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));
        if (explanation != null) {
            panel.add(Swing.paragraph(explanation, 430), BorderLayout.PAGE_START);
        }
        panel.add(content, BorderLayout.CENTER);
        JButton[] made = buttons.make(dialog);
        panel.add(Swing.buttons(null, made), BorderLayout.PAGE_END);
        dialog.setContentPane(panel);
        Swing.finish(dialog, made.length == 0 ? null : made[0]);
        return dialog;
    }

    /** Buttons that need the dialog they are in. The first one is the default. */
    @FunctionalInterface
    interface JComponentButtons {
        JButton[] make(JDialog dialog);
    }

    // ---- larger ones

    void deobfuscate(String scope) {
        new DeobfuscateDialog(bench, scope).setVisible(true);
    }

    void runMethod(Workspace workspace, String owner, String name, String desc) {
        new RunDialog(bench, workspace, owner, name, desc).open();
    }

    void agents() {
        new AgentDialog(bench).setVisible(true);
    }

    void plugins() {
        new PluginDialog(bench).setVisible(true);
    }

    void settings() {
        new SettingsDialog(bench).setVisible(true);
    }

    void addMember(ClassEditor editor) {
        CodeArea code = new CodeArea(SyntaxConstants.SYNTAX_STYLE_JAVA, true);
        code.setPreferredSize(new Dimension(620, 260));
        code.setText("public static String hello() {\n    return \"hello\";\n}\n");
        String owner = editor.currentMember() == null ? editor.outermost() : editor.currentMember()[0];
        dialog("Add to " + Names.simple(owner), "Write a method, constructor or field. Only this is compiled; the rest of the class keeps its bytecode. Write types from other packages in full.", code, dialog -> {
            JButton add = new JButton("Add");
            add.addActionListener(e -> bench.tasks.run("Compiling", work -> {
                Decompilation original = bench.app.decompilers().decompile(editor.workspace, owner, DecompileService.AUTO, work);
                SourcePatcher.Result result = bench.app.patcher().patchMember(editor.workspace, original, owner, null, null, code.text(), work);
                if (result.ok()) {
                    result.apply(editor.workspace, "Add to " + Names.dotted(owner));
                }
                return result;
            }, result -> {
                if (result.ok()) {
                    dialog.dispose();
                    bench.status("Added " + String.join(", ", result.changed()));
                } else {
                    code.show(result.diagnostics());
                    message("This does not compile", Reports.diagnostics(result.diagnostics().stream().filter(Diagnostic::isError).toList(), code.text()));
                }
            }));
            return new JButton[] {add, Swing.button("Cancel", dialog::dispose)};
        }).setVisible(true);
    }

    void attach() {
        DefaultListModel<JvmService.Jvm> model = new DefaultListModel<>();
        JList<JvmService.Jvm> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> owner, Object value, int index, boolean selected, boolean focused) {
                JvmService.Jvm jvm = (JvmService.Jvm) value;
                String name = jvm.name().length() > 110 ? jvm.name().substring(0, 110) + "…" : jvm.name();
                return super.getListCellRendererComponent(owner, name + "   (" + jvm.pid() + ")", index, selected, focused);
            }
        });
        JTextField packages = new JTextField();
        packages.putClientProperty("JTextField.placeholderText", "All classes except the platform's own");
        Runnable refresh = () -> bench.tasks.run("Looking for running programs", work -> bench.app.jvms().list(), found -> {
            model.clear();
            found.forEach(model::addElement);
            if (!model.isEmpty()) {
                list.setSelectedIndex(0);
            }
        });
        JPanel content = new JPanel(new BorderLayout(0, 8));
        JScrollPane scroll = new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(620, 260));
        content.add(scroll, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout(8, 0));
        bottom.add(new JLabel("Only this package"), BorderLayout.WEST);
        bottom.add(packages, BorderLayout.CENTER);
        content.add(bottom, BorderLayout.PAGE_END);
        dialog("Attach to a running program", "Opens the classes a Java program on this computer has loaded, including those it created or decrypted while running. "
                + "Changed methods can be sent back into the running program.", content, dialog -> {
                    JButton attach = new JButton("Attach");
                    attach.addActionListener(e -> {
                        JvmService.Jvm jvm = list.getSelectedValue();
                        if (jvm != null) {
                            dialog.dispose();
                            bench.tasks.run("Attaching", work -> bench.app.jvms().open(jvm.pid(), packages.getText().isBlank() ? null : packages.getText(), work), workspace -> bench.app.add(workspace));
                        }
                    });
                    Swing.onDoubleClick(list, attach::doClick);
                    return new JButton[] {attach, Swing.button("Refresh", refresh), Swing.button("Cancel", dialog::dispose)};
                }).setVisible(true);
        refresh.run();
    }

    /** Offers a plugin that a program needs, and opens the program again once it is there. */
    void offerPlugin(Workspace workspace, String id, String reason) {
        if (messages != null) {
            messages.accept(id, reason);
            return;
        }
        int answer = JOptionPane.showConfirmDialog(bench.frame, reason + "\nInstall it from the catalog now?", workspace.name(), JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        Path file = workspace.primary().origin();
        if (answer == JOptionPane.YES_OPTION) {
            bench.tasks.run("Installing the plugin", work -> PluginSource.install(bench.app, id), plugin -> {
                if (plugin.state() == PluginManager.State.FAILED) {
                    message(plugin.info().name() + " does not start", plugin.problem());
                } else if (file != null) {
                    bench.app.close(workspace);
                    bench.open(List.of(file));
                }
            });
        }
    }

    // ---- names

    void suggestNames() {
        Workspace workspace = bench.app.active();
        JCheckBox everything = new JCheckBox("Also replace names that look fine");
        dialog("Suggest names", "Gives obfuscated classes, methods and fields readable names. Where the program still reveals the real name, that one is used: in source file names, enum constants, "
                + "log messages and similar. Everything else gets a unique name that says what kind of thing it is.", everything, dialog -> {
                    JButton run = new JButton("Rename");
                    run.addActionListener(e -> {
                        dialog.dispose();
                        bench.tasks.run("Reading names", work -> NameGenerator.propose(workspace, new NameGenerator.Options(everything.isSelected(), SearchService.Scope.ALL), work), proposal -> {
                            if (proposal.mappings().isEmpty()) {
                                bench.status("All names look fine already");
                            } else {
                                bench.actions.apply(workspace, proposal.mappings(), "Suggest names");
                            }
                        });
                    });
                    return new JButton[] {run, Swing.button("Cancel", dialog::dispose)};
                }).setVisible(true);
    }

    void importMappings() {
        Workspace workspace = bench.app.active();
        Path file = openFile("Import mappings");
        if (file == null) {
            return;
        }
        bench.tasks.run("Reading mappings", work -> {
            String text = Files.readString(file);
            MappingFormat format = bench.app.mappingFormats().detect(text);
            return new Object[] {format, format.read(text)};
        }, read -> {
            MappingFormat format = (MappingFormat) read[0];
            Mappings names = (Mappings) read[1];
            int answer = JOptionPane.showOptionDialog(bench.frame, Reports.count(names.size(), "name", "names") + ", " + format.displayName() + ".\nIn which direction?", "Import mappings",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, new String[] {"As written", "Reversed", "Cancel"}, "As written");
            if (answer == 0 || answer == 1) {
                bench.actions.apply(workspace, answer == 0 ? names : names.reversed(), "Apply " + file.getFileName());
            }
        });
    }

    void exportMappings() {
        Workspace workspace = bench.app.active();
        Mappings names = workspace.renames();
        if (names.isEmpty()) {
            message("Nothing to export", "Nothing has been renamed in this program yet.");
            return;
        }
        JComboBox<String> formats = new JComboBox<>(bench.app.mappingFormats().all().stream().map(MappingFormat::displayName).toArray(String[]::new));
        formats.setSelectedIndex(1);
        int answer = JOptionPane.showConfirmDialog(bench.frame, new Object[] {Reports.count(names.size(), "name", "names") + " in which format?", formats}, "Export mappings", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) {
            return;
        }
        MappingFormat format = bench.app.mappingFormats().all().get(formats.getSelectedIndex());
        Path target = saveAs("Export mappings", stem(workspace.name()) + "." + format.id().replaceAll("\\d", "").toLowerCase(Locale.ROOT));
        if (target != null) {
            bench.tasks.run("Saving", work -> Files.writeString(target, format.write(names)), done -> bench.status("Saved " + target));
        }
    }

    // ---- versions

    /** Another open program or a file. Opens nothing by itself. */
    private void withOther(String title, String explanation, java.util.function.Consumer<Tasks.Job<Workspace>> action) {
        Workspace active = bench.app.active();
        List<Workspace> others = bench.app.workspaces().stream().filter(workspace -> workspace != active).toList();
        List<String> options = new ArrayList<>(others.stream().map(workspace -> workspace.name() + " (open)").toList());
        options.add("Choose a file...");
        int answer = others.isEmpty() ? 0 : JOptionPane.showOptionDialog(bench.frame, explanation, title, JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options.toArray(), options.get(0));
        if (answer < 0) {
            return;
        }
        if (answer < others.size()) {
            action.accept(work -> others.get(answer));
            return;
        }
        Path file = openFile(title);
        if (file != null) {
            action.accept(work -> ProjectFile.isProject(file) ? ProjectFile.open(file, new WorkspaceLoader(bench.app.importers()), work) : new WorkspaceLoader(bench.app.importers()).open(file, work));
        }
    }

    void compare() {
        Workspace active = bench.app.active();
        withOther("Compare with", "Which version came before " + active.name() + "?", load -> bench.tasks.run("Opening", load,
                before -> bench.editors.open(new CompareEditor(bench, before.name() + " and " + active.name(), before, active))));
    }

    void matchVersions() {
        Workspace active = bench.app.active();
        withOther("Take names from", "Which version has the good names?", load -> bench.tasks.run("Matching versions", work -> VersionMatcher.match(load.run(work), active, work), result -> {
            int all = result.classes().size() + result.unmatched().size();
            int answer = JOptionPane.showConfirmDialog(bench.frame, "Recognized " + result.classes().size() + " of " + Reports.count(all, "class", "classes") + ".\nTake over "
                    + Reports.count(result.mappings().size(), "name", "names") + "?", "Take names from another version", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
            if (answer == JOptionPane.OK_OPTION) {
                bench.actions.apply(active, result.mappings(), "Take names from another version");
            }
        }));
    }

    // ---- about

    void about() {
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        Image lockup = Themes.lockup();
        JLabel picture = new JLabel(new ImageIcon(lockup.getScaledInstance(360, -1, Image.SCALE_SMOOTH)));
        picture.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(picture);
        content.add(Box.createVerticalStrut(14));
        JLabel version = new JLabel("Version " + DeadBean.version() + ", on Java " + Runtime.version().feature());
        version.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(version);
        content.add(Box.createVerticalStrut(10));
        content.add(Swing.paragraph("DeadBean is free software under the MIT license. The idea owes a lot to Recaf and YABR, two excellent tools for Java bytecode. "
                + "It builds on ASM, Vineflower, CFR, Procyon, the Eclipse compiler, FlatLaf and RSyntaxTextArea.", 360));
        dialog("About DeadBean", null, content, dialog -> new JButton[] {Swing.button("Close", dialog::dispose), Swing.button("GitHub", () -> bench.browse("https://github.com/Soxs/DeadBean"))}).setVisible(true);
    }

    /** Says that something went wrong, in words people can use. */
    void failure(String title, Throwable problem) {
        String text = problem.getMessage() == null || problem.getMessage().isBlank() ? problem.toString() : problem.getMessage();
        boolean expected = problem instanceof IOException || problem instanceof IllegalArgumentException || problem.getClass().getName().startsWith("dev.deadbean.");
        message(title + " did not work", expected ? text : problem.getClass().getSimpleName() + ": " + text + "\n\nThe log has the details.");
    }
}
