package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;

import dev.deadbean.query.BeanQuery;
import dev.deadbean.query.QueryException;
import dev.deadbean.search.SearchService;
import dev.deadbean.search.TextMatch;
import dev.deadbean.workspace.Workspace;

/** Searches the open program, for text or with the query language. */
final class SearchPanel extends JPanel {
    private static final int MOST = 5_000;
    private static final List<String> PLACES = List.of("Everywhere", "Text constants", "Names", "Used methods and fields", "Files", "Numbers", "Query language");
    private static final int QUERY = 6;

    private final Workbench bench;
    private final JTextField text = new JTextField();
    private final JComboBox<String> place = new JComboBox<>(PLACES.toArray(String[]::new));
    private final JComboBox<String> match = new JComboBox<>(new String[] {"Contains", "Exact", "Regular expression", "Pattern with *"});
    private final JTextField packages = new JTextField(13);
    private final JButton go;
    private final JLabel message = new JLabel();
    private final CardLayout cards = new CardLayout();
    private final JPanel center = new JPanel(cards);

    SearchPanel(Workbench bench) {
        super(new BorderLayout());
        this.bench = bench;
        text.putClientProperty("JTextField.placeholderText", "Search the program");
        text.putClientProperty("JTextField.leadingIcon", Icons.SEARCH);
        text.putClientProperty("JTextField.showClearButton", true);
        packages.putClientProperty("JTextField.placeholderText", "All packages");
        packages.setToolTipText("Only look in this package, class or pattern, such as com.example.**");
        go = Swing.button("Search", this::search);
        JPanel choices = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        choices.add(place);
        choices.add(match);
        choices.add(packages);
        choices.add(go);
        JPanel top = new JPanel(new BorderLayout());
        top.setBorder(BorderFactory.createEmptyBorder(8, 10, 6, 4));
        top.add(text, BorderLayout.CENTER);
        top.add(choices, BorderLayout.EAST);
        message.setBorder(BorderFactory.createEmptyBorder(6, 2, 0, 0));
        message.setVisible(false);
        top.add(message, BorderLayout.PAGE_END);
        add(top, BorderLayout.PAGE_START);
        add(center, BorderLayout.CENTER);
        JLabel empty = Swing.paragraph("Finds text constants, names, and everything the code calls or accesses. The query language answers questions such as "
                + "<b>methods where calls ~ \"Runtime.exec\" and strings has \"cmd\"</b>.", 520);
        empty.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
        JPanel hint = new JPanel(new BorderLayout());
        hint.add(empty, BorderLayout.PAGE_START);
        center.add(hint, "hint");
        text.addActionListener(e -> search());
        packages.addActionListener(e -> search());
        place.addActionListener(e -> {
            boolean query = place.getSelectedIndex() == QUERY;
            match.setVisible(!query && place.getSelectedIndex() != 5);
            text.putClientProperty("JTextField.placeholderText", query ? "methods where calls ~ \"decrypt\"" : place.getSelectedIndex() == 5 ? "42, 0xFF or 1000..2000" : "Search the program");
            text.repaint();
        });
    }

    /** Puts the caret into the field, with a first suggestion. */
    void open(String suggestion) {
        if (suggestion != null && !suggestion.isBlank()) {
            text.setText(suggestion);
        }
        text.requestFocusInWindow();
        text.selectAll();
    }

    void run(String wanted, String where) {
        text.setText(wanted);
        place.setSelectedItem(where);
        search();
    }

    private void search() {
        Workspace workspace = bench.app.active();
        String wanted = text.getText();
        message.setVisible(false);
        text.putClientProperty("JComponent.outline", null);
        if (workspace == null || wanted.isBlank()) {
            return;
        }
        SearchService.Scope scope = new SearchService.Scope(packages.getText().isBlank() ? null : packages.getText(), true);
        int where = place.getSelectedIndex();
        BeanQuery query = null;
        Predicate<String> filter = null;
        Predicate<Number> numbers = null;
        try {
            if (where == QUERY) {
                query = BeanQuery.parse(wanted);
            } else if (where == 5) {
                numbers = SearchService.numberFilter(wanted);
            } else {
                filter = List.of(TextMatch.CONTAINS, TextMatch.EXACT, TextMatch.REGEX, TextMatch.GLOB).get(match.getSelectedIndex()).compile(wanted, false);
            }
        } catch (IllegalArgumentException e) {
            message.setText(e.getMessage());
            message.setVisible(true);
            message.setForeground(Themes.color("bad"));
            text.putClientProperty("JComponent.outline", "error");
            if (e instanceof QueryException problem) {
                text.requestFocusInWindow();
                text.setCaretPosition(Math.clamp(problem.position(), 0, wanted.length()));
            }
            return;
        }
        BeanQuery parsed = query;
        Predicate<String> words = filter;
        Predicate<Number> values = numbers;
        bench.tasks.run("Searching", work -> {
            List<SearchService.Results> all = new ArrayList<>();
            if (parsed != null) {
                all.add(parsed.run(workspace, scope, MOST, work));
            } else if (values != null) {
                all.add(SearchService.numbers(workspace, values, scope, MOST, work));
            } else {
                if (where == 0 || where == 2) {
                    all.add(SearchService.declarations(workspace, words, scope, MOST, work));
                }
                if (where == 0 || where == 1) {
                    all.add(SearchService.strings(workspace, words, scope, MOST, work));
                }
                if (where == 0 || where == 3) {
                    all.add(SearchService.references(workspace, words, scope, MOST, work));
                }
                if (where == 0 || where == 4) {
                    all.add(SearchService.files(workspace, words, true, MOST, work));
                }
            }
            return all;
        }, all -> {
            ResultsPanel results = new ResultsPanel(bench, workspace);
            results.show(all);
            center.add(results, "results");
            cards.show(center, "results");
            // Keep only the latest results.
            while (center.getComponentCount() > 2) {
                center.remove(1);
            }
            center.revalidate();
        });
    }

    /** The latest results, for tests. */
    ResultsPanel results() {
        return center.getComponentCount() > 1 ? (ResultsPanel) center.getComponent(1) : null;
    }
}
