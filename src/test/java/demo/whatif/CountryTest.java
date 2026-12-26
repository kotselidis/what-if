package demo.whatif;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Needs a GPU. */
class CountryTest {

    private static final String NOTHING = "float give(float jars) { return 0; } float get(float jars) { return 1; }";
    private static final String SHARE = "float give(float jars) { return jars * 0.05; } float get(float jars) { return 1; }";
    private static final int DAY = 20;

    private static final Country country = new Country();
    private static final History history = new History();

    @BeforeAll
    static void start() {
        country.history = history;
        country.store = Path.of(System.getProperty("user.home"), ".cache/what-if");
        country.start(null);
    }

    @AfterAll
    static void stop() throws Exception {
        history.stop(null);
    }

    @BeforeEach
    void begin() throws Exception {
        while (!country.ready()) {
            assertEquals("", country.problem());
            Thread.sleep(100);
        }
        country.again();
        live();
    }

    private Country.State live() throws Exception {
        Country.State state;
        do {
            state = country.frame(new Country.Look(0, 0.4f, 2.4f, 5)).state();
        } while (state.game() <= DAY * 12);
        return state;
    }

    private float[] jars(int world) throws Exception {
        return history.read(world, DAY).getSegment().toArray(ValueLayout.JAVA_FLOAT);
    }

    private static double sum(float[] of) {
        double sum = 0;
        for (float f : of) {
            sum += f;
        }
        return sum;
    }

    @Test
    void withoutANewRuleHistoryRepeatsItself() throws Exception {
        assertEquals(0, country.whatIf(0, NOTHING));
        live();
        assertArrayEquals(jars(0), jars(1));
    }

    @Test
    void sharingMovesCookiesButLosesNone() throws Exception {
        country.whatIf(0, SHARE);
        var state = live();
        float[] was = jars(0), is = jars(1);
        assertEquals(1, sum(was) / Country.MONSTERS, 1e-3);
        assertEquals(1, sum(is) / Country.MONSTERS, 1e-3);
        assertTrue(state.facts()[1].top() < state.facts()[0].top());
        assertTrue(state.facts()[1].hungry() < state.facts()[0].hungry());
    }

    @Test
    void theGreediestGetNearlyEverything() throws Exception {
        country.whatIf(0, "float give(float jars) { return jars * 0.05; } float get(float jars) { return jars * jars * jars * jars; }");
        var state = live();
        assertEquals(1, sum(jars(1)) / Country.MONSTERS, 1e-3);
        assertTrue(state.facts()[1].most() > 100 * state.facts()[0].most());
    }

    @Test
    void jitSqlCountsTheMonstersWhoseLivesDiffer() throws Exception {
        country.whatIf(0, SHARE);
        live();
        float[] was = jars(0), is = jars(1);
        long better = 0, worse = 0;
        for (int i = 0; i < was.length; i++) {
            int a = (int) (100.0 * was[i]), b = (int) (100.0 * is[i]);
            better += a < 10 && b >= 50 ? 1 : 0;
            worse += a >= 50 && b < 10 ? 1 : 0;
        }
        var compared = history.told().compared();
        assertEquals(DAY, compared.day());
        assertTrue(better > 0);
        assertEquals(better, compared.answers().get(0).monsters());
        assertEquals(worse, compared.answers().get(1).monsters());
    }

    @Test
    void aRuleIsArithmeticAndNothingElse() {
        for (String law : new String[] {"", "float give(float jars) { return cookies; } float get(float jars) { return 1; }",
            "float give(float jars) { System.exit(1); return 0; } float get(float jars) { return 1; }",
            "float give(float jars) { while (true) {} } float get(float jars) { return 1; }"}) {
            assertThrows(Law.Broken.class, () -> country.whatIf(0, law), law);
        }
    }
}
