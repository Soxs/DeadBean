package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import com.google.gson.JsonObject;
import dev.deadbean.mcp.McpServer;

/** What AI agents are doing in the open programs, as it happens. */
final class AgentPanel extends JPanel implements McpServer.CallListener {
    private static final int MOST = 1_000;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private record Call(LocalTime when, String tool, String arguments, long millis, String failure) {
    }

    private final class Model extends AbstractTableModel {
        private static final String[] COLUMNS = {"Time", "Tool", "With", "Took", "Result"};

        @Override
        public int getRowCount() {
            return calls.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Object getValueAt(int row, int column) {
            Call call = calls.get(calls.size() - 1 - row);
            return switch (column) {
                case 0 -> call.when().format(TIME);
                case 1 -> call.tool();
                case 2 -> call.arguments();
                case 3 -> call.millis() < 1000 ? call.millis() + " ms" : String.format("%.1f s", call.millis() / 1000.0);
                default -> call.failure() == null ? "OK" : call.failure().lines().findFirst().orElse("");
            };
        }
    }

    private final List<Call> calls = new ArrayList<>();
    private final Model model = new Model();
    private final JLabel state = Swing.hint("");
    private final Workbench bench;

    AgentPanel(Workbench bench) {
        super(new BorderLayout());
        this.bench = bench;
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 6));
        top.add(Swing.button("Connect an agent...", () -> bench.dialogs.agents()));
        top.add(state);
        add(top, BorderLayout.PAGE_START);
        JTable table = new JTable(model);
        table.setFillsViewportHeight(true);
        if (table.getTableHeader().getDefaultRenderer() instanceof DefaultTableCellRenderer header) {
            header.setHorizontalAlignment(JLabel.LEADING);
        }
        table.getColumnModel().getColumn(0).setPreferredWidth(80);
        table.getColumnModel().getColumn(1).setPreferredWidth(140);
        table.getColumnModel().getColumn(2).setPreferredWidth(620);
        table.getColumnModel().getColumn(3).setPreferredWidth(70);
        table.getColumnModel().getColumn(4).setPreferredWidth(340);
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable owner, Object value, boolean selected, boolean focused, int row, int column) {
                super.getTableCellRendererComponent(owner, value, selected, false, row, column);
                boolean failed = calls.get(calls.size() - 1 - row).failure() != null;
                if (!selected) {
                    setForeground(column == 4 ? Themes.color(failed ? "bad" : "good") : column == 0 || column == 3 ? Themes.color("muted") : owner.getForeground());
                }
                setToolTipText(column == 2 || column == 4 ? String.valueOf(value) : null);
                return this;
            }
        });
        add(Swing.scroll(table), BorderLayout.CENTER);
        update();
    }

    @Override
    public void finished(String tool, JsonObject arguments, long millis, String failure) {
        String text = arguments.entrySet().stream().map(entry -> entry.getKey() + "=" + shorten(entry.getValue().isJsonPrimitive() ? entry.getValue().getAsString() : entry.getValue().toString()))
                .collect(Collectors.joining(", "));
        SwingUtilities.invokeLater(() -> {
            calls.add(new Call(LocalTime.now(), tool, text, millis, failure));
            if (calls.size() > MOST) {
                calls.remove(0);
            }
            model.fireTableDataChanged();
            bench.status("Agent: " + tool.replace('_', ' ') + (failure == null ? "" : " failed"));
        });
    }

    private static String shorten(String text) {
        String line = text.replaceAll("\\s+", " ").strip();
        return line.length() > 120 ? line.substring(0, 120) + "…" : line;
    }

    /** Says how many agents are connected. */
    void update() {
        int clients = bench.server.clients();
        state.setText(clients == 0 ? "No agent is connected. While this window is open, agents you connect work on the same open programs as you."
                : clients == 1 ? "1 agent is connected" : clients + " agents are connected");
    }

    int count() {
        return calls.size();
    }
}
