package dev.deadbean.query;

/** A query that cannot be understood, and where it goes wrong. */
public class QueryException extends IllegalArgumentException {
    private final int position;

    public QueryException(String message, int position) {
        super(message + " (at position " + (position + 1) + ")");
        this.position = position;
    }

    /** 0-based offset in the query text. */
    public int position() {
        return position;
    }
}
