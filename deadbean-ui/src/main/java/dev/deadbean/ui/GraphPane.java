package dev.deadbean.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.font.FontRenderContext;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import javax.swing.JComponent;

/** Draws a directed graph from top to bottom. Drag to move it, turn the wheel to zoom. */
final class GraphPane extends JComponent {
    /**
     * @param color name of a theme colour for the title
     * @param value handed back when the node is opened
     */
    record Node(String title, List<String> lines, String color, Object value) {
    }

    record Edge(int from, int to, String label, String color, boolean dashed) {
    }

    private static final int PAD_X = 12;
    private static final int PAD_Y = 8;
    private static final int GAP_X = 36;
    private static final int GAP_Y = 46;
    private static final int LONGEST_LINE = 70;

    /** A node with its place, or a bend in an edge that crosses several rows. */
    private static final class Box {
        final int node;
        double x;
        double y;
        double width;
        double height;
        int rank;
        final List<Box> above = new ArrayList<>();
        final List<Box> below = new ArrayList<>();

        Box(int node) {
            this.node = node;
        }

        double center() {
            return x + width / 2;
        }
    }

    private record Route(Edge edge, List<Box> path, boolean reversed) {
    }

    private List<Node> nodes = List.of();
    private final List<Box> boxes = new ArrayList<>();
    private final List<Route> routes = new ArrayList<>();
    private double zoom = 1;
    private double offsetX;
    private double offsetY;
    private double totalWidth;
    private double totalHeight;
    private boolean fitLater;
    /** The node to show when not everything fits. */
    private int center;
    private int selected = -1;
    private Point dragFrom;
    private Consumer<Object> open = value -> { };

    GraphPane() {
        setOpaque(true);
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                dragFrom = e.getPoint();
                int hit = nodeAt(e.getPoint());
                selected = hit;
                repaint();
                if (hit >= 0 && e.getClickCount() == 2) {
                    open.accept(nodes.get(hit).value());
                }
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                offsetX += e.getX() - dragFrom.x;
                offsetY += e.getY() - dragFrom.y;
                dragFrom = e.getPoint();
                setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
                repaint();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                setCursor(Cursor.getDefaultCursor());
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                zoomAt(e.getPoint(), Math.pow(1.12, -e.getPreciseWheelRotation()));
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
    }

    void onOpen(Consumer<Object> listener) {
        open = listener;
    }

    void show(List<Node> newNodes, List<Edge> edges) {
        show(newNodes, edges, 0);
    }

    /** @param important the node that must be visible at first, even if others are not */
    void show(List<Node> newNodes, List<Edge> edges, int important) {
        nodes = newNodes;
        center = important;
        selected = -1;
        layOut(edges);
        fitLater = true;
        repaint();
    }

    private void zoomAt(Point point, double factor) {
        double next = Math.clamp(zoom * factor, 0.08, 3);
        double actual = next / zoom;
        offsetX = point.x - (point.x - offsetX) * actual;
        offsetY = point.y - (point.y - offsetY) * actual;
        zoom = next;
        repaint();
    }

    void zoom(double factor) {
        zoomAt(new Point(getWidth() / 2, getHeight() / 2), factor);
    }

    /** Shows as much as can still be read: everything if possible, otherwise the beginning. */
    void fit() {
        if (getWidth() == 0 || boxes.isEmpty()) {
            fitLater = true;
            return;
        }
        fitLater = false;
        double all = Math.min((getWidth() - 40) / totalWidth, (getHeight() - 40) / totalHeight);
        zoom = Math.clamp(all, 0.6, 1);
        Box middle = boxes.get(Math.min(center, boxes.size() - 1));
        offsetX = totalWidth * zoom < getWidth() ? (getWidth() - totalWidth * zoom) / 2 : getWidth() / 2.0 - middle.center() * zoom;
        // From the top if the node is there, otherwise with the node near the bottom.
        double top = 20;
        double bottom = getHeight() - 40 - (middle.y + middle.height) * zoom;
        offsetY = totalHeight * zoom < getHeight() ? Math.max(20, (getHeight() - totalHeight * zoom) / 3) : Math.min(top, bottom);
        repaint();
    }

    private int nodeAt(Point point) {
        double x = (point.x - offsetX) / zoom;
        double y = (point.y - offsetY) / zoom;
        for (Box box : boxes) {
            if (box.node >= 0 && x >= box.x && x <= box.x + box.width && y >= box.y && y <= box.y + box.height) {
                return box.node;
            }
        }
        return -1;
    }

    // ---- layout

    private Font font() {
        return Themes.code().deriveFont(12f);
    }

    /** Independent of the screen, because pictures and zoomed graphs are painted in other sizes. */
    private static final FontRenderContext MEASURE = new FontRenderContext(null, true, true);

    private static double width(Font font, String text) {
        return font.getStringBounds(text, MEASURE).getWidth();
    }

    private static String shorten(String line) {
        return line.length() > LONGEST_LINE ? line.substring(0, LONGEST_LINE) + "…" : line;
    }

    private void layOut(List<Edge> edges) {
        boxes.clear();
        routes.clear();
        Font font = font();
        FontMetrics metrics = getFontMetrics(font);
        for (int i = 0; i < nodes.size(); i++) {
            Box box = new Box(i);
            Node node = nodes.get(i);
            double width = width(font, node.title());
            for (String line : node.lines()) {
                width = Math.max(width, width(font, shorten(line)));
            }
            box.width = width + 2 * PAD_X;
            box.height = metrics.getHeight() * (node.lines().size() + 1) + 2 * PAD_Y + (node.lines().isEmpty() ? 0 : 6);
            boxes.add(box);
        }
        if (nodes.isEmpty()) {
            return;
        }
        boolean[] backwards = backEdges(edges);
        rank(edges, backwards);
        List<List<Box>> rows = new ArrayList<>();
        for (Box box : boxes) {
            while (rows.size() <= box.rank) {
                rows.add(new ArrayList<>());
            }
            rows.get(box.rank).add(box);
        }
        for (int i = 0; i < edges.size(); i++) {
            Edge edge = edges.get(i);
            Box from = boxes.get(backwards[i] ? edge.to() : edge.from());
            Box to = boxes.get(backwards[i] ? edge.from() : edge.to());
            List<Box> path = new ArrayList<>(List.of(from));
            Box last = from;
            for (int rank = from.rank + 1; rank < to.rank; rank++) {
                Box bend = new Box(-1);
                bend.rank = rank;
                bend.width = 14;
                rows.get(rank).add(bend);
                last.below.add(bend);
                bend.above.add(last);
                path.add(bend);
                last = bend;
            }
            if (from != to) {
                last.below.add(to);
                to.above.add(last);
            }
            path.add(to);
            routes.add(new Route(edge, path, backwards[i]));
        }
        order(rows);
        place(rows);
        rows.forEach(row -> row.stream().filter(box -> box.node < 0).forEach(boxes::add));
    }

    /** Edges that lead back up, found by walking the graph from its first node. */
    private boolean[] backEdges(List<Edge> edges) {
        boolean[] back = new boolean[edges.size()];
        Map<Integer, List<Integer>> outgoing = new HashMap<>();
        for (int i = 0; i < edges.size(); i++) {
            outgoing.computeIfAbsent(edges.get(i).from(), k -> new ArrayList<>()).add(i);
        }
        int[] state = new int[nodes.size()];
        for (int root = 0; root < nodes.size(); root++) {
            if (state[root] != 0) {
                continue;
            }
            List<int[]> stack = new ArrayList<>();
            stack.add(new int[] {root, 0});
            state[root] = 1;
            while (!stack.isEmpty()) {
                int[] top = stack.get(stack.size() - 1);
                List<Integer> next = outgoing.getOrDefault(top[0], List.of());
                if (top[1] >= next.size()) {
                    state[top[0]] = 2;
                    stack.remove(stack.size() - 1);
                    continue;
                }
                int edge = next.get(top[1]++);
                int target = edges.get(edge).to();
                if (state[target] == 1) {
                    back[edge] = true;
                } else if (state[target] == 0) {
                    state[target] = 1;
                    stack.add(new int[] {target, 0});
                }
            }
        }
        return back;
    }

    /** Every node goes one row below the lowest one that leads to it. */
    private void rank(List<Edge> edges, boolean[] back) {
        boolean changed = true;
        for (int round = 0; changed && round <= nodes.size(); round++) {
            changed = false;
            for (int i = 0; i < edges.size(); i++) {
                Edge edge = edges.get(i);
                if (edge.from() == edge.to()) {
                    continue;
                }
                Box from = boxes.get(back[i] ? edge.to() : edge.from());
                Box to = boxes.get(back[i] ? edge.from() : edge.to());
                if (to.rank < from.rank + 1) {
                    to.rank = from.rank + 1;
                    changed = true;
                }
            }
        }
    }

    /** Sorts each row by where its neighbours are, which removes most crossings. */
    private static void order(List<List<Box>> rows) {
        for (int round = 0; round < 8; round++) {
            boolean down = round % 2 == 0;
            for (int i = 1; i < rows.size(); i++) {
                int row = down ? i : rows.size() - 1 - i;
                List<Box> fixed = rows.get(down ? row - 1 : row + 1);
                Map<Box, Integer> position = new HashMap<>();
                for (int j = 0; j < fixed.size(); j++) {
                    position.put(fixed.get(j), j);
                }
                List<Box> current = rows.get(row);
                Map<Box, Double> weight = new HashMap<>();
                for (int j = 0; j < current.size(); j++) {
                    Box box = current.get(j);
                    int index = j;
                    weight.put(box, (down ? box.above : box.below).stream().mapToInt(position::get).average().orElse(index));
                }
                current.sort(Comparator.comparingDouble(weight::get));
            }
        }
    }

    /** Pulls boxes towards the middle of their neighbours without letting them overlap. */
    private void place(List<List<Box>> rows) {
        double y = 0;
        for (List<Box> row : rows) {
            double x = 0;
            double height = 0;
            for (Box box : row) {
                box.x = x;
                box.y = y;
                x += box.width + GAP_X;
                height = Math.max(height, box.height);
            }
            for (Box box : row) {
                if (box.node < 0) {
                    box.height = height;
                }
            }
            y += height + GAP_Y;
        }
        totalHeight = y - GAP_Y;
        for (int round = 0; round < 24; round++) {
            boolean down = round % 2 == 0;
            for (int i = 0; i < rows.size(); i++) {
                List<Box> row = rows.get(down ? i : rows.size() - 1 - i);
                double[] wanted = new double[row.size()];
                for (int j = 0; j < row.size(); j++) {
                    Box box = row.get(j);
                    List<Box> neighbours = down ? box.above : box.below;
                    wanted[j] = neighbours.isEmpty() ? box.x : neighbours.stream().mapToDouble(Box::center).average().orElse(0) - box.width / 2;
                }
                // From left to right nobody may overlap the one before; from right to left the same. The mean suits both.
                double[] left = new double[row.size()];
                double[] right = new double[row.size()];
                for (int j = 0; j < row.size(); j++) {
                    left[j] = j == 0 ? wanted[j] : Math.max(wanted[j], left[j - 1] + row.get(j - 1).width + GAP_X);
                }
                for (int j = row.size() - 1; j >= 0; j--) {
                    right[j] = j == row.size() - 1 ? wanted[j] : Math.min(wanted[j], right[j + 1] - row.get(j).width - GAP_X);
                }
                for (int j = 0; j < row.size(); j++) {
                    row.get(j).x = (left[j] + right[j]) / 2;
                }
            }
        }
        double least = rows.stream().flatMap(List::stream).mapToDouble(box -> box.x).min().orElse(0);
        rows.forEach(row -> row.forEach(box -> box.x -= least));
        totalWidth = rows.stream().flatMap(List::stream).mapToDouble(box -> box.x + box.width).max().orElse(1);
    }

    // ---- painting

    @Override
    protected void paintComponent(Graphics graphics) {
        if (fitLater) {
            fit();
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setColor(Themes.color("surface"));
            g.fillRect(0, 0, getWidth(), getHeight());
            g.translate(offsetX, offsetY);
            g.scale(zoom, zoom);
            draw(g);
        } finally {
            g.dispose();
        }
    }

    private void draw(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setFont(font());
        Rectangle2D visible = g.getClipBounds();
        for (Route route : routes) {
            drawRoute(g, route);
        }
        for (Box box : boxes) {
            if (box.node >= 0 && (visible == null || visible.intersects(box.x, box.y, box.width, box.height))) {
                drawBox(g, box, nodes.get(box.node));
            }
        }
    }

    private void drawBox(Graphics2D g, Box box, Node node) {
        RoundRectangle2D shape = new RoundRectangle2D.Double(box.x, box.y, box.width, box.height, 10, 10);
        g.setColor(Themes.color("raised"));
        g.fill(shape);
        g.setStroke(new BasicStroke(box.node == selected ? 2f : 1f));
        g.setColor(Themes.color(box.node == selected ? "good" : "line"));
        g.draw(shape);
        FontMetrics metrics = g.getFontMetrics();
        float y = (float) box.y + PAD_Y + metrics.getAscent();
        g.setColor(Themes.color(node.color()));
        g.drawString(node.title(), (float) box.x + PAD_X, y);
        y += metrics.getHeight() + 6;
        for (String line : node.lines()) {
            String text = shorten(line);
            int space = text.indexOf(' ');
            String word = space < 0 ? text : text.substring(0, space);
            g.setColor(Themes.color("syntax.keyword"));
            g.drawString(word, (float) box.x + PAD_X, y);
            if (space >= 0) {
                g.setColor(Themes.color("syntax.text"));
                g.drawString(text.substring(space), (float) (box.x + PAD_X + width(g.getFont(), word)), y);
            }
            y += metrics.getHeight();
        }
    }

    private void drawRoute(Graphics2D g, Route route) {
        List<Point2D> points = new ArrayList<>();
        Box first = route.path().get(0);
        Box last = route.path().get(route.path().size() - 1);
        if (first == last) {
            points.add(new Point2D.Double(first.x + first.width, first.y + first.height - 12));
            points.add(new Point2D.Double(first.x + first.width + 18, first.y + first.height / 2));
            points.add(new Point2D.Double(first.x + first.width, first.y + 12));
        } else {
            points.add(new Point2D.Double(first.center() + spread(route, true), first.y + first.height));
            for (Box bend : route.path().subList(1, route.path().size() - 1)) {
                points.add(new Point2D.Double(bend.center(), bend.y));
                points.add(new Point2D.Double(bend.center(), bend.y + bend.height));
            }
            points.add(new Point2D.Double(last.center() + spread(route, false), last.y));
        }
        if (route.reversed()) {
            points = new ArrayList<>(points.reversed());
        }
        Color color = Themes.color(route.edge().color());
        g.setColor(color);
        g.setStroke(route.edge().dashed() ? new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1, new float[] {5, 4}, 0) : new BasicStroke(1.4f));
        Path2D line = new Path2D.Double();
        line.moveTo(points.get(0).getX(), points.get(0).getY());
        for (int i = 1; i < points.size(); i++) {
            Point2D a = points.get(i - 1);
            Point2D b = points.get(i);
            double middle = (a.getY() + b.getY()) / 2;
            if (first == last) {
                line.lineTo(b.getX(), b.getY());
            } else {
                line.curveTo(a.getX(), middle, b.getX(), middle, b.getX(), b.getY());
            }
        }
        g.draw(line);
        Point2D tip = points.get(points.size() - 1);
        double direction = first == last ? Math.PI : route.reversed() ? -Math.PI / 2 : Math.PI / 2;
        Path2D arrow = new Path2D.Double();
        arrow.moveTo(tip.getX(), tip.getY());
        arrow.lineTo(tip.getX() - 8 * Math.cos(direction - 0.42), tip.getY() - 8 * Math.sin(direction - 0.42));
        arrow.lineTo(tip.getX() - 8 * Math.cos(direction + 0.42), tip.getY() - 8 * Math.sin(direction + 0.42));
        arrow.closePath();
        g.fill(arrow);
        if (!route.edge().label().isEmpty() && points.size() > 1) {
            Point2D a = points.get(0);
            Point2D b = points.get(1);
            String text = shorten(route.edge().label());
            FontMetrics metrics = g.getFontMetrics();
            double width = width(g.getFont(), text);
            double x = (a.getX() * 2 + b.getX()) / 3 - width / 2;
            double y = (a.getY() * 2 + b.getY()) / 3 + metrics.getAscent() / 2.0;
            g.setColor(Themes.color("surface"));
            g.fill(new Rectangle2D.Double(x - 3, y - metrics.getAscent(), width + 6, metrics.getHeight()));
            g.setColor(color);
            g.drawString(text, (float) x, (float) y);
        }
    }

    /** Edges at the same box start and end next to each other instead of on top of each other. */
    private double spread(Route route, boolean start) {
        List<Route> same = routes.stream().filter(other -> start ? other.path().get(0) == route.path().get(0)
                : other.path().get(other.path().size() - 1) == route.path().get(route.path().size() - 1)).filter(other -> other.path().get(0) != other.path().get(other.path().size() - 1))
                .sorted(Comparator.comparingDouble(other -> start ? other.path().get(1).center() : other.path().get(other.path().size() - 2).center())).toList();
        Box box = start ? route.path().get(0) : route.path().get(route.path().size() - 1);
        double step = Math.min(24, (box.width - 30) / Math.max(1, same.size()));
        return (same.indexOf(route) - (same.size() - 1) / 2.0) * step;
    }

    /** The whole graph as a picture. */
    BufferedImage image() {
        double scale = Math.min(2, 12_000 / Math.max(totalWidth, totalHeight));
        BufferedImage image = new BufferedImage((int) ((totalWidth + 40) * scale), (int) ((totalHeight + 40) * scale), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Themes.color("surface"));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.scale(scale, scale);
        g.translate(20, 20);
        draw(g);
        g.dispose();
        return image;
    }
}
