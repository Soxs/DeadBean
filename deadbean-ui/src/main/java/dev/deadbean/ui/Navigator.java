package dev.deadbean.ui;

import java.util.ArrayDeque;
import java.util.Deque;

import dev.deadbean.workspace.Workspace;

/** Remembers where the person was, so that there is a way back. */
final class Navigator {
    private static final int MOST = 200;

    private record Place(Workspace workspace, String className, String view, int offset) {
    }

    private final Workbench bench;
    private final Deque<Place> back = new ArrayDeque<>();
    private final Deque<Place> forward = new ArrayDeque<>();

    Navigator(Workbench bench) {
        this.bench = bench;
    }

    private Place here() {
        return bench.editors.current() instanceof ClassEditor editor ? new Place(editor.workspace, editor.outermost(), editor.view(), editor.caret()) : null;
    }

    /** Call this before jumping somewhere else. */
    void remember() {
        Place place = here();
        if (place != null && !place.equals(back.peek())) {
            back.push(place);
            forward.clear();
            while (back.size() > MOST) {
                back.removeLast();
            }
        }
        bench.frame.updateActions();
    }

    boolean canGoBack() {
        return !back.isEmpty();
    }

    boolean canGoForward() {
        return !forward.isEmpty();
    }

    void back() {
        go(back, forward);
    }

    void forward() {
        go(forward, back);
    }

    private void go(Deque<Place> from, Deque<Place> to) {
        Place current = here();
        Place target = from.poll();
        while (target != null && (target.equals(current) || !bench.app.workspaces().contains(target.workspace()) || target.workspace().find(target.className()) == null)) {
            target = from.poll();
        }
        if (target != null) {
            if (current != null) {
                to.push(current);
            }
            ClassEditor editor = bench.openClass(target.workspace(), target.className(), null, null);
            if (editor != null) {
                editor.restore(target.view(), target.offset());
            }
        }
        bench.frame.updateActions();
    }

    /** Forgets everything about a program that was closed. */
    void forget(Workspace workspace) {
        back.removeIf(place -> place.workspace() == workspace);
        forward.removeIf(place -> place.workspace() == workspace);
    }
}
