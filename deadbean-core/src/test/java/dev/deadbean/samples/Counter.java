package dev.deadbean.samples;

import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;

/** Small methods whose results are easy to check after an edit. */
public class Counter {
    static class Step {
        int amount() {
            return 2;
        }
    }

    private static final int BASE = 10;
    private final int start;

    public Counter() {
        start = 1;
    }

    public int plain() {
        return start + BASE;
    }

    public int viaLambda() {
        IntUnaryOperator add = x -> x + start;
        IntUnaryOperator twice = x -> x * 2;
        return add.andThen(twice).applyAsInt(5);
    }

    public int viaAnonymous() {
        IntSupplier supplier = new IntSupplier() {
            @Override
            public int getAsInt() {
                return start + 40;
            }
        };
        return supplier.getAsInt();
    }

    public int viaSwitch(int choice) {
        TimeUnit unit = choice > 0 ? TimeUnit.DAYS : TimeUnit.HOURS;
        // Makes the compiler add a hidden class with a lookup table.
        switch (unit) {
            case DAYS:
                return 1;
            default:
                return -1;
        }
    }

    public int viaNested() {
        return new Step().amount();
    }

    public int viaCatch(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return -5;
        }
    }
}
