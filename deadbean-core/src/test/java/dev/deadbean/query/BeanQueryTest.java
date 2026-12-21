package dev.deadbean.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;

import dev.deadbean.samples.Counter;
import dev.deadbean.samples.Shop;
import dev.deadbean.search.Hit;
import dev.deadbean.search.SearchService;
import dev.deadbean.support.TestClasses;
import dev.deadbean.util.Work;
import dev.deadbean.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BeanQueryTest {
    private static final Workspace SAMPLES = TestClasses.of(Shop.class, Shop.Item.class, Shop.Size.class, Shop.Visitor.class, Counter.class);

    private static List<Hit> run(String query) {
        return BeanQuery.parse(query).run(SAMPLES, SearchService.Scope.ALL, 100, Work.NONE).hits();
    }

    private static String names(String query) {
        return run(query).stream().map(hit -> hit.member() == null ? hit.className().substring(hit.className().lastIndexOf('/') + 1)
                : hit.member().replaceFirst("\\(.*", "")).distinct().sorted().collect(Collectors.joining(" "));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "classes where is record                                               | Shop$Item",
            "classes where is enum or is interface                                 | Shop$Size Shop$Visitor",
            "classes where extends = java.lang.Enum                                | Shop$Size",
            "classes where name like \"dev.deadbean.samples.C*\"                   | Counter",
            "methods where calls = \"java.lang.Integer.parseInt\"                  | parse viaCatch",
            "methods where calls ~ \"Integer\\.parse\" and strings has \"SHOP.\"   | parse",
            "methods where catches = java.lang.NumberFormatException and not strings has shop | viaCatch",
            "methods where numbers = 40                                            | ",
            "methods where returns = boolean and is public and class = \"dev.deadbean.samples.Shop\" | add",
            "fields where type = \"java.util.List\"                                | items",
            "fields where is static and class(name has Shop) and is public and type = int | LIMIT",
            "methods where sequence(\"new *Shop$Item\", \"dup\", \"..\", \"invokespecial *\") | discounted",
            "methods where arity = 1 and class(is record) and name != equals       | discounted",
    })
    void findsWhatItShould(String query, String expected) {
        assertEquals(expected == null ? "" : expected.strip(), names(query));
    }

    @Test
    void hitsPointAtTheEvidence() {
        Hit hit = run("methods where calls = \"java.lang.Integer.parseInt\" and name = parse").get(0);
        assertTrue(hit.instruction() >= 0);
        assertTrue(hit.line() > 0);
        assertTrue(hit.text().contains("java.lang.Integer.parseInt(java.lang.String) : int"), hit.text());
    }

    @Test
    void limitsAreRespectedAndCounted() {
        SearchService.Results results = BeanQuery.parse("methods limit 2").run(SAMPLES, SearchService.Scope.ALL, 100, Work.NONE);
        assertEquals(2, results.hits().size());
        assertTrue(results.truncated());
        assertTrue(results.total() > 20);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "things where x = 1            | starts with classes, methods or fields",
            "methods where cals = \"x\"    | did you mean calls?",
            "methods where is statc        | did you mean static?",
            "methods where size > big      | Expected a number",
            "methods where name = \"a\" name = \"b\" | join conditions",
            "methods where strings ~ \"(\" | Bad regular expression",
            "methods where (size > 1       | Expected ')' at the end",
            "methods where size > 1 #      | Unexpected character '#'",
    })
    void mistakesAreExplained(String query, String expected) {
        QueryException e = assertThrows(QueryException.class, () -> BeanQuery.parse(query));
        assertTrue(e.getMessage().contains(expected.strip()), e.getMessage());
    }
}
