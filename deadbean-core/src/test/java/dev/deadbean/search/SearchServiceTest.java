package dev.deadbean.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import dev.deadbean.samples.Counter;
import dev.deadbean.samples.Shop;
import dev.deadbean.search.SearchService.Scope;
import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;

class SearchServiceTest {
    private static final String SHOP = "dev/deadbean/samples/Shop";
    private static final Workspace SAMPLES = TestClasses.of(Shop.class, Shop.Item.class, Shop.Size.class, Shop.Visitor.class, Counter.class, Sub.class, Base.class);

    static class Base {
        int shared() {
            return 1;
        }
    }

    static class Sub extends Base {
        int caller(Sub other) {
            return other.shared();
        }
    }

    private static List<String> locations(SearchService.Results results) {
        return results.hits().stream().map(Hit::member).distinct().sorted(java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())).toList();
    }

    @Test
    void stringsIncludeConcatenationsAndConstants() {
        SearchService.Results results = SearchService.strings(SAMPLES, TextMatch.CONTAINS.compile("SMALL: ", false), Scope.ALL, 10, Work.NONE);
        assertEquals(List.of("describe(Ldev/deadbean/samples/Shop$Size;)Ljava/lang/String;"), locations(results));
        assertTrue(results.hits().get(0).text().contains("small: {}"));
    }

    @Test
    void numbersMatchAcrossWidths() {
        SearchService.Results results = SearchService.numbers(SAMPLES, n -> n.doubleValue() == 100, Scope.ALL, 10, Work.NONE);
        assertEquals(2, results.total());
        assertEquals("discounted(I)Ldev/deadbean/samples/Shop$Item;", results.hits().get(0).member());
    }

    @Test
    void usagesFollowInheritance() {
        String base = Base.class.getName().replace('.', '/');
        SearchService.Results results = SearchService.usagesOfMember(SAMPLES, base, "shared", "()I", Scope.ALL, 10, Work.NONE);
        assertEquals(1, results.total(), "A call through the subclass is a call to the inherited method");
        assertTrue(results.hits().get(0).member().startsWith("caller("));
    }

    @Test
    void usagesOfFieldsAndClasses() {
        assertTrue(SearchService.usagesOfMember(SAMPLES, SHOP, "items", null, Scope.ALL, 50, Work.NONE).total() >= 4);
        SearchService.Results item = SearchService.usagesOfClass(SAMPLES, SHOP + "$Item", Scope.ALL, 100, Work.NONE);
        assertTrue(item.hits().stream().noneMatch(hit -> hit.className().equals(SHOP + "$Item")), "A class is not a user of itself");
        assertTrue(item.total() > 3);
    }

    @Test
    void declarationsAndScopes() {
        assertEquals(1, SearchService.declarations(SAMPLES, TextMatch.EXACT.compile("discounted", true), Scope.ALL, 10, Work.NONE).total());
        assertEquals(0, SearchService.declarations(SAMPLES, TextMatch.EXACT.compile("discounted", true), new Scope("some.other", true), 10, Work.NONE).total());
        assertEquals(1, SearchService.declarations(SAMPLES, TextMatch.EXACT.compile("discounted", true), new Scope("dev.deadbean.samples", true), 10, Work.NONE).total());
    }

    @Test
    void badPatternsAreExplained() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> TextMatch.REGEX.compile("(", true));
        assertTrue(e.getMessage().startsWith("Bad regular expression"));
    }
}
