package dev.deadbean.samples;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Exercises the language features decompilers and the symbol index care about. */
public class Shop {
    public static final int LIMIT = 3;
    private final List<Item> items = new ArrayList<>();
    private int total;

    public enum Size { SMALL, LARGE }

    public record Item(String name, int price, Size size) {
        public Item discounted(int percent) {
            return new Item(name, price * (100 - percent) / 100, size);
        }
    }

    public interface Visitor {
        void visit(Item item);
    }

    public Shop() {
        this(0);
    }

    public Shop(int start) {
        total = start;
    }

    public boolean add(Item item) {
        if (items.size() >= LIMIT) {
            return false;
        }
        items.add(item);
        total += item.price();
        return true;
    }

    public int total() {
        return total;
    }

    public int count(Predicate<Item> filter) {
        int count = 0;
        for (Item item : items) {
            if (filter.test(item)) {
                count++;
            }
        }
        return count;
    }

    public String describe(Size size) {
        StringBuilder text = new StringBuilder();
        accept(new Visitor() {
            @Override
            public void visit(Item item) {
                if (item.size() == size) {
                    text.append(item.name()).append(';');
                }
            }
        });
        return switch (size) {
            case SMALL -> "small: " + text;
            case LARGE -> "large: " + text;
        };
    }

    private void accept(Visitor visitor) {
        items.forEach(visitor::visit);
    }

    public static int parse(String text) {
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return -1;
        } finally {
            System.setProperty("shop.parsed", text);
        }
    }
}
