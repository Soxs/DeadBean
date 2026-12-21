package dev.deadbean.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.BorderFactory;
import javax.swing.JEditorPane;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;

/** Shows the kind of Markdown DeadBean writes itself: headings, lists, tables, code and links. */
final class Markdown {
    private static final Pattern INLINE = Pattern.compile("`([^`]+)`|\\*\\*(.+?)\\*\\*|\\[([^\\]]+)]\\(([^)\\s]+)\\)|(?<![\\w*])\\*([^*\\s][^*]*)\\*(?![\\w*])");

    private Markdown() {
    }

    /**
     * @param link   turns a piece of code into the address it leads to, or returns null
     * @param follow receives the address of a clicked link
     */
    static JEditorPane pane(String text, Function<String, String> link, Consumer<String> follow) {
        JEditorPane pane = new JEditorPane();
        HTMLEditorKit kit = new HTMLEditorKit();
        // Every pane needs a style sheet of its own; the default one is shared by the whole program.
        StyleSheet own = new StyleSheet();
        own.addStyleSheet(kit.getStyleSheet());
        style(own);
        kit = new HTMLEditorKit() {
            @Override
            public StyleSheet getStyleSheet() {
                return own;
            }
        };
        pane.setEditorKit(kit);
        pane.setEditable(false);
        pane.setBackground(Themes.color("surface"));
        pane.setBorder(BorderFactory.createEmptyBorder(16, 28, 24, 28));
        pane.setText("<html><body>" + html(text, link) + "</body></html>");
        pane.setCaretPosition(0);
        pane.addHyperlinkListener(e -> {
            if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
                follow.accept(e.getDescription());
            }
        });
        return pane;
    }

    private static String color(String key) {
        return String.format("#%06x", Themes.color(key).getRGB() & 0xFFFFFF);
    }

    private static void style(StyleSheet sheet) {
        var font = Themes.text(0, false);
        int size = font.getSize();
        String text = color("syntax.text");
        sheet.addRule("body { font-family: '" + font.getFamily() + "'; font-size: " + size + "pt; color: " + text + "; }");
        sheet.addRule("h1 { font-size: " + (size + 9) + "pt; margin: 4px 0 10px 0; }");
        sheet.addRule("h2 { font-size: " + (size + 4) + "pt; margin: 20px 0 6px 0; color: " + color("good") + "; }");
        sheet.addRule("h3 { font-size: " + (size + 1) + "pt; margin: 14px 0 4px 0; }");
        sheet.addRule("p { margin: 6px 0; }");
        sheet.addRule("ul { margin: 4px 0 4px 18px; }");
        sheet.addRule("ol { margin: 4px 0 4px 22px; }");
        sheet.addRule("li { margin: 3px 0; }");
        sheet.addRule("code { font-family: 'JetBrains Mono'; font-size: " + (size - 1) + "pt; color: " + color("syntax.string") + "; }");
        sheet.addRule("pre { font-family: 'JetBrains Mono'; font-size: " + (size - 1) + "pt; background: " + color("raised") + "; padding: 8px 12px; margin: 8px 0; }");
        sheet.addRule("td, th { padding: 4px 14px 4px 0; text-align: left; vertical-align: top; }");
        sheet.addRule("th { color: " + color("muted") + "; }");
        sheet.addRule("a { color: " + color("good") + "; text-decoration: none; }");
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String inline(String text, Function<String, String> link) {
        StringBuilder html = new StringBuilder();
        Matcher matcher = INLINE.matcher(text);
        int at = 0;
        while (matcher.find()) {
            html.append(escape(text.substring(at, matcher.start())));
            if (matcher.group(1) != null) {
                String target = link.apply(matcher.group(1));
                String code = "<code>" + escape(matcher.group(1)) + "</code>";
                html.append(target == null ? code : "<a href=\"" + escape(target) + "\">" + code + "</a>");
            } else if (matcher.group(2) != null) {
                html.append("<b>").append(inline(matcher.group(2), link)).append("</b>");
            } else if (matcher.group(3) != null) {
                html.append("<a href=\"").append(escape(matcher.group(4))).append("\">").append(inline(matcher.group(3), link)).append("</a>");
            } else {
                html.append("<i>").append(escape(matcher.group(5))).append("</i>");
            }
            at = matcher.end();
        }
        return html.append(escape(text.substring(at))).toString();
    }

    static String html(String markdown, Function<String, String> link) {
        StringBuilder html = new StringBuilder();
        List<String> paragraph = new ArrayList<>();
        /* Open lists with their indentation. */
        List<int[]> lists = new ArrayList<>();
        String[] lines = markdown.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String stripped = line.strip();
            int indent = line.length() - line.stripLeading().length();
            Matcher item = Pattern.compile("^(?:[-*]|(\\d+)\\.)\\s+(.*)").matcher(stripped);
            if (item.matches()) {
                end(html, paragraph, link);
                while (!lists.isEmpty() && lists.get(lists.size() - 1)[0] > indent) {
                    html.append(lists.remove(lists.size() - 1)[1] == 1 ? "</ol>" : "</ul>");
                }
                if (lists.isEmpty() || lists.get(lists.size() - 1)[0] < indent) {
                    boolean numbered = item.group(1) != null;
                    lists.add(new int[] {indent, numbered ? 1 : 0});
                    html.append(numbered ? "<ol>" : "<ul>");
                }
                StringBuilder text = new StringBuilder(item.group(2));
                // Long items continue on indented lines.
                while (i + 1 < lines.length && lines[i + 1].startsWith("  ") && !lines[i + 1].isBlank() && !lines[i + 1].strip().matches("(?:[-*]|\\d+\\.)\\s+.*") && !lines[i + 1].strip().startsWith("```")) {
                    text.append(' ').append(lines[++i].strip());
                }
                html.append("<li>").append(inline(text.toString(), link)).append("</li>");
                continue;
            }
            if (!stripped.isEmpty() || i + 1 < lines.length && !lines[i + 1].strip().matches("(?:[-*]|\\d+\\.)\\s+.*")) {
                while (!lists.isEmpty()) {
                    html.append(lists.remove(lists.size() - 1)[1] == 1 ? "</ol>" : "</ul>");
                }
            }
            if (stripped.startsWith("```")) {
                end(html, paragraph, link);
                StringBuilder code = new StringBuilder();
                while (++i < lines.length && !lines[i].strip().startsWith("```")) {
                    code.append(lines[i]).append('\n');
                }
                html.append("<pre>").append(escape(code.toString().stripTrailing())).append("</pre>");
            } else if (stripped.startsWith("#")) {
                end(html, paragraph, link);
                int level = Math.min(3, stripped.length() - stripped.replaceFirst("^#+", "").length());
                html.append("<h").append(level).append('>').append(inline(stripped.replaceFirst("^#+\\s*", ""), link)).append("</h").append(level).append('>');
            } else if (stripped.startsWith("|")) {
                end(html, paragraph, link);
                html.append("<table>");
                boolean head = i + 1 < lines.length && lines[i + 1].strip().matches("\\|[-| :]+\\|");
                for (; i < lines.length && lines[i].strip().startsWith("|"); i++) {
                    String row = lines[i].strip();
                    if (row.matches("\\|[-| :]+\\|")) {
                        head = false;
                        continue;
                    }
                    html.append("<tr>");
                    for (String cell : row.substring(1, row.endsWith("|") ? row.length() - 1 : row.length()).split("(?<!\\\\)\\|")) {
                        html.append(head ? "<th>" : "<td>").append(inline(cell.strip().replace("\\|", "|"), link)).append(head ? "</th>" : "</td>");
                    }
                    html.append("</tr>");
                }
                i--;
                html.append("</table>");
            } else if (stripped.isEmpty()) {
                end(html, paragraph, link);
            } else {
                paragraph.add(stripped);
            }
        }
        end(html, paragraph, link);
        while (!lists.isEmpty()) {
            html.append(lists.remove(lists.size() - 1)[1] == 1 ? "</ol>" : "</ul>");
        }
        return html.toString();
    }

    private static void end(StringBuilder html, List<String> paragraph, Function<String, String> link) {
        if (!paragraph.isEmpty()) {
            html.append("<p>").append(inline(String.join(" ", paragraph), link)).append("</p>");
            paragraph.clear();
        }
    }
}
