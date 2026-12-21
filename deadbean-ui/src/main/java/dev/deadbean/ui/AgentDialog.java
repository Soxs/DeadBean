package dev.deadbean.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;

import dev.deadbean.mcp.Access;
import dev.deadbean.mcp.ClientSetup;

/** Connects AI applications, and decides what they may do. */
final class AgentDialog extends JDialog {
    private final Workbench bench;
    private final ClientSetup setup = new ClientSetup();
    private final JPanel clients = new JPanel();
    private final JLabel address = Swing.hint("");
    private final JButton copy;

    AgentDialog(Workbench bench) {
        super(bench.frame, "Connect an AI agent", false);
        this.bench = bench;
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));
        content.add(Swing.paragraph("An agent can open, search, read, explain and change programs for you, and write plugins. While this window is open it works on the same programs as you: "
                + "you see every step under <b>Agents</b>, and everything it changes can be undone.", 470));
        content.add(heading("Applications on this computer"));
        clients.setLayout(new BoxLayout(clients, BoxLayout.Y_AXIS));
        clients.setAlignmentX(Component.LEFT_ALIGNMENT);
        content.add(clients);

        content.add(heading("What agents may do"));
        ButtonGroup group = new ButtonGroup();
        for (Access access : Access.values()) {
            JRadioButton button = new JRadioButton(switch (access) {
                case READ -> "Only look";
                case EDIT -> "Also change open programs and save files";
                case FULL -> "Everything, including scripts, running programs and plugins";
            }, bench.server.access() == access);
            button.setAlignmentX(Component.LEFT_ALIGNMENT);
            button.addActionListener(e -> {
                bench.server.setAccess(access);
                bench.agentSettings.setAccess(access);
            });
            group.add(button);
            content.add(button);
        }

        content.add(heading("Any other application"));
        content.add(Swing.paragraph("Copy the settings for a local MCP server into the application. Most of them understand this form.", 470));
        content.add(Box.createVerticalStrut(6));
        content.add(Swing.row(Swing.button("Copy settings", () -> {
            Swing.copy(ClientSetup.generic(ClientSetup.Launch.current()));
            bench.status("Copied the MCP settings");
        }), Swing.button("Copy command", () -> {
            Swing.copy(ClientSetup.Launch.current().line());
            bench.status("Copied the command");
        })));
        content.add(Box.createVerticalStrut(8));
        JCheckBox http = new JCheckBox("Also accept connections over HTTP", bench.isServingHttp());
        http.setAlignmentX(Component.LEFT_ALIGNMENT);
        copy = Swing.button("Copy settings with address and token", () -> {
            Swing.copy(ClientSetup.generic(bench.httpUrl(), bench.agentSettings.token()));
            bench.status("Copied the address and token");
        });
        http.addActionListener(e -> {
            bench.serveHttp(http.isSelected());
            http.setSelected(bench.isServingHttp());
            updateHttp();
        });
        content.add(http);
        content.add(Box.createVerticalStrut(4));
        content.add(Swing.row(address, copy));
        JPanel outer = new JPanel(new BorderLayout());
        outer.add(content, BorderLayout.CENTER);
        JPanel bottom = Swing.buttons(null, Swing.button("Close", this::dispose), Swing.button("Guide", () -> bench.showGuide("agents")));
        bottom.setBorder(BorderFactory.createEmptyBorder(0, 18, 14, 18));
        outer.add(bottom, BorderLayout.PAGE_END);
        setContentPane(outer);
        updateHttp();
        refresh();
        Swing.finish(this, null);
    }

    private static JLabel heading(String text) {
        JLabel label = new JLabel(text);
        label.setFont(Themes.text(1, true));
        label.setBorder(BorderFactory.createEmptyBorder(16, 0, 6, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private void updateHttp() {
        address.setText(bench.isServingHttp() ? bench.httpUrl() : "");
        address.setVisible(bench.isServingHttp());
        copy.setVisible(bench.isServingHttp());
        pack();
    }

    private void refresh() {
        clients.removeAll();
        List<ClientSetup.Client> all = setup.clients();
        int shown = 0;
        for (ClientSetup.Client client : all) {
            ClientSetup.State state = setup.state(client);
            if (state == ClientSetup.State.MISSING) {
                continue;
            }
            shown++;
            boolean connected = state == ClientSetup.State.CONNECTED;
            JPanel row = new JPanel(new BorderLayout(12, 0));
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
            row.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 0));
            JLabel name = new JLabel(client.name(), connected ? new Badge("✓", "good") : new Badge("·", "muted"), JLabel.LEADING);
            name.setToolTipText(client.file().toString());
            row.add(name, BorderLayout.CENTER);
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
            buttons.add(Swing.button(connected ? "Update" : "Connect", () -> connect(client)));
            if (connected) {
                buttons.add(Swing.button("Disconnect", () -> disconnect(client)));
            }
            row.add(buttons, BorderLayout.EAST);
            clients.add(row);
        }
        if (shown == 0) {
            clients.add(Swing.paragraph("None of the applications DeadBean knows were found: " + String.join(", ", all.stream().map(ClientSetup.Client::name).toList()) + ".", 470));
        }
        clients.revalidate();
        clients.repaint();
    }

    private void connect(ClientSetup.Client client) {
        bench.tasks.run("Connecting " + client.name(), work -> setup.connect(client, ClientSetup.Launch.current()), done -> {
            refresh();
            pack();
            bench.dialogs.message(client.name(), done);
        });
    }

    private void disconnect(ClientSetup.Client client) {
        bench.tasks.run("Disconnecting " + client.name(), work -> setup.disconnect(client), done -> {
            refresh();
            pack();
            bench.status(done);
        });
    }
}
