package demo.whatif;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;
import uk.ac.manchester.tornado.api.GridScheduler;
import uk.ac.manchester.tornado.api.KernelContext;
import uk.ac.manchester.tornado.api.TaskGraph;
import uk.ac.manchester.tornado.api.TornadoExecutionPlan;
import uk.ac.manchester.tornado.api.TornadoExecutionResult;
import uk.ac.manchester.tornado.api.WorkerGrid1D;
import uk.ac.manchester.tornado.api.enums.DataTransferMode;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;
import uk.ac.manchester.tornado.api.types.arrays.IntArray;

/** Eight million monsters, once or twice: the same monsters with the same luck, under two sets of rules. */
@ApplicationScoped
public class Country {

    static final int MONSTERS = 1 << 23;
    static final int WIDTH = 1600;
    static final int HEIGHT = 896;
    static final String[] WORLDS = {"as_it_was", "what_if"};
    private static final int TEAM = 64;
    private static final Logger LOG = Logger.getLogger("Country");

    /** Where somebody looks from. @param pace days in a second */
    record Look(float yaw, float pitch, float distance, float pace) {
    }

    /** @param top share of all cookies that the luckiest 1 of 100 monsters have @param hungry monsters with less than a tenth of a jar @param middle jars of somebody in the middle @param most the same for the most */
    record Facts(double top, long hungry, double middle, double most) {
    }

    /** @param split day in which the histories parted, or -1 */
    record State(int game, int split, Facts[] facts, String[] laws) {
    }

    /**
     * How it went and how it may go on, for both worlds.
     *
     * @param version another one when something changed @param shares what the luckiest 1% had on each day @param ahead the newest forecast @param then the oldest one that says something about this day
     */
    record Curves(int version, float[][] shares, Oracle.Ahead[] ahead, Oracle.Ahead[] then) {
    }

    record Frame(byte[] picture, State state) {
    }

    @ConfigProperty(name = "quarkus.http.port")
    int port;
    @ConfigProperty(name = "whatif.store")
    Path store;
    @Inject
    History history;

    private final ExecutorService gpu = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("gpu").factory());
    private Island island;
    private final FloatArray[] jars = {new FloatArray(MONSTERS), new FloatArray(MONSTERS)};
    private final FloatArray[] sums = {new FloatArray(2 * MONSTERS / Law.GROUP), new FloatArray(2 * MONSTERS / Law.GROUP)};
    private final FloatArray[] some = {new FloatArray(2 * MONSTERS / Law.GROUP / Law.SOME), new FloatArray(2 * MONSTERS / Law.GROUP / Law.SOME)};
    private final FloatArray[] all = {new FloatArray(2), new FloatArray(2)};
    private final IntArray[] counts = {new IntArray(Monsters.BINS), new IntArray(Monsters.BINS)};
    private final IntArray clock = new IntArray(4);
    private final FloatArray view = new FloatArray(Eye.VIEW);
    private final IntArray map = new IntArray(2 * Eye.GLOWS * Eye.GLOWS);
    private final FloatArray lit = new FloatArray(2 * Eye.GLOWS * Eye.GLOWS);
    private final FloatArray scene = new FloatArray(3 * WIDTH * HEIGHT);
    private final FloatArray depth = new FloatArray(WIDTH * HEIGHT);
    private final IntArray light = new IntArray(3 * WIDTH * HEIGHT);
    private final FloatArray small = new FloatArray(3 * WIDTH / Eye.SMALL * HEIGHT / Eye.SMALL);
    private final FloatArray blurred = new FloatArray(3 * WIDTH / Eye.SMALL * HEIGHT / Eye.SMALL);
    private final IntArray picture = new IntArray(WIDTH * HEIGHT);

    private TornadoExecutionPlan plan;
    private int plans;
    private String[] texts = {Law.FIRST, null};
    private Law[] laws = new Law[2];
    private int game;
    private double due; // games that should have passed
    private int split = -1;
    private double opened; // 0 one world, 1 two of them side by side
    private double time;
    private long before;
    private final float[][] shares = {new float[2048], new float[2048]}; // what the luckiest 1% have, for each day
    private final List<TreeMap<Integer, Oracle.Ahead>> aheads = List.of(new TreeMap<>(), new TreeMap<>()); // by the day in which they were made
    private Oracle oracle;
    private volatile Curves curves = new Curves(0, new float[2][], new Oracle.Ahead[2], new Oracle.Ahead[2]);
    private volatile boolean shared; // a language model needs the GPU too
    private volatile boolean ready;
    private volatile String problem = "";

    void start(@Observes StartupEvent event) {
        gpu.submit(() -> {
            try {
                long begin = System.nanoTime();
                island = new Island(MONSTERS);
                laws[0] = new Law(Law.FIRST);
                begin();
                draw(new Look(0, 0.5f, 2.4f, 0), 0);
                ready = true;
                LOG.infof("Ready in %.1f s: %,d monsters", (System.nanoTime() - begin) / 1e9, MONSTERS);
                System.out.printf("%nOpen http://localhost:%d in your browser%n%n", port);
                Thread.ofVirtual().start(this::look);
            } catch (Throwable t) {
                problem = String.valueOf(t.getMessage());
                LOG.error("The country did not start", t);
            }
        });
    }

    /** Not needed for the rest, so it comes later, and may fail. */
    private void look() {
        try {
            var files = new Store(store);
            files.fill(new Consumer<>() {
                private long told;

                @Override
                public void accept(String now) {
                    if (System.nanoTime() - told > 3e9) {
                        told = System.nanoTime();
                        LOG.info(now);
                    }
                }
            });
            on(() -> oracle = new Oracle(files.model()));
        } catch (Exception e) {
            LOG.warnf("No forecasts: %s", e.getMessage());
        }
    }

    /** The newest law, or the first one. */
    String law() {
        return texts[1] == null ? texts[0] : texts[1];
    }

    /** @param facts of each world, in words. No paper knows that there is another world */
    record News(int day, List<String> facts) {
    }

    News news() throws Exception {
        return on(() -> {
            int day = game / 12;
            var facts = new ArrayList<String>();
            for (int w = 0; w < (split < 0 ? 1 : 2); w++) {
                var now = facts(w);
                var text = new StringBuilder("Day %d.%n".formatted(day));
                text.append("The luckiest 1%% of the monsters hold %.0f%% of all cookies.".formatted(100 * now.top));
                if (day >= 20) {
                    text.append(" Twenty days ago it was %.0f%%.".formatted(100 * shares[w][day - 20]));
                }
                text.append("%n%.1f of %.1f million monsters have a nearly empty cookie jar, less than a tenth full.%nThe biggest hoard is about %,.0f jars. On average there is one jar for everybody.%n".formatted(now.hungry / 1e6, MONSTERS / 1e6, now.most));
                if (w == 0) {
                    text.append("Nobody has to share cookies, and nobody ever had to.\n");
                } else {
                    text.append("Since day %d there is a house rule. give says how many jars somebody has to give away each day, get says who gets them:%n%s%n".formatted(split, texts[1]));
                }
                var ahead = aheads.get(w);
                if (!ahead.isEmpty()) {
                    var last = ahead.lastEntry().getValue();
                    text.append("The oracle expects the luckiest 1%% to hold %.0f%% on day %d.%n".formatted(100 * last.middle()[Oracle.DAYS - 1], last.from() + Oracle.DAYS));
                }
                facts.add(text.toString());
            }
            return new News(day, facts);
        });
    }

    Curves curves() {
        return curves;
    }

    /** @param shared true for fewer pictures, so that there is time for something else on the GPU */
    void share(boolean shared) {
        this.shared = shared;
    }

    boolean ready() {
        return ready;
    }

    String problem() {
        return problem;
    }

    /** Everybody has one jar, and nobody gives anything. */
    private void begin() throws Exception {
        history.begin();
        for (var w : jars) {
            w.init(1f);
        }
        texts = new String[] {Law.FIRST, null};
        laws = new Law[] {new Law(Law.FIRST), null};
        game = 0;
        due = 0;
        split = -1;
        opened = 0;
        aheads.forEach(Map::clear);
        remember();
        plan(1);
        history.save(0, 0, jars[0]);
    }

    void again() throws Exception {
        on(() -> {
            begin();
            return null;
        });
    }

    /** From that day on there are two histories: one under the rules of before, and one under these. @return the day in which they part, the latest one before that is saved */
    int whatIf(int day, String text) throws Exception {
        var law = new Law(text);
        return on(() -> {
            int from = history.before(0, Math.min(day, game / 12));
            var then = history.read(0, from);
            for (var w : jars) {
                MemorySegment.copy(then.getSegment(), 0, w.getSegment(), 0, w.getSegment().byteSize());
            }
            var old = laws[1];
            laws[1] = law;
            try {
                plan(2);
            } catch (RuntimeException e) {
                LOG.warn("A rule did not reach the GPU", e);
                laws[1] = old;
                throw new Law.Broken("The GPU cannot run this rule");
            }
            texts[1] = text;
            history.split(from);
            game = 12 * from;
            due = game;
            split = from;
            System.arraycopy(shares[0], 0, shares[1], 0, from + 1);
            aheads.get(0).tailMap(from, false).clear();
            aheads.get(1).clear();
            remember();
            return from;
        });
    }

    private <T> T on(Callable<T> work) throws Exception {
        try {
            return gpu.submit(work).get();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception x ? x : e;
        }
    }

    /** Lets time pass, and draws. */
    Frame frame(Look look) throws Exception {
        if (shared) {
            Thread.sleep(12);
        }
        return on(() -> {
            long now = System.nanoTime();
            double seconds = before == 0 ? 0.016 : Math.min(0.05, (now - before) / 1e9);
            before = now;
            draw(look, seconds);
            var facts = new Facts[] {facts(0), split < 0 ? null : facts(1)};
            return new Frame(picture.getSegment().toArray(ValueLayout.JAVA_BYTE), new State(game, split, facts, texts));
        });
    }

    private void draw(Look look, double seconds) throws Exception {
        time += seconds;
        due = Math.min(due + 12 * seconds * Math.clamp(look.pace, 0f, 10f), game + 1.5);
        boolean live = due >= game + 1;
        opened = split < 0 ? 0 : Math.min(1, opened + seconds / 1.6);
        clock.set(0, game);
        clock.set(1, live ? 1 : 0);
        int meets = 1 + (int) (Monsters.chance(game, 77) * (MONSTERS - 2));
        clock.set(2, meets);
        clock.set(3, 31 - Integer.numberOfLeadingZeros(meets));
        see(look);
        TornadoExecutionResult done = plan.execute();
        if (live) {
            game++;
            if (game % 12 == 0) {
                remember();
            }
            if (game % 12 == 0 && History.worthSaving(game / 12)) {
                for (int w = 0; w < (split < 0 ? 1 : 2); w++) {
                    if (!history.has(w, game / 12)) {
                        done.transferToHost(jars[w]);
                        history.save(w, game / 12, jars[w]);
                    }
                }
            }
        }
    }

    /** Writes down how the day ended. Every ten days somebody looks ahead. */
    private void remember() {
        int day = game / 12;
        var known = new float[2][];
        var ahead = new Oracle.Ahead[2];
        var then = new Oracle.Ahead[2];
        for (int w = 0; w < (split < 0 ? 1 : 2); w++) {
            if (day >= shares[w].length) {
                shares[w] = Arrays.copyOf(shares[w], 2 * shares[w].length);
            }
            if (day != split) {
                shares[w][day] = day == 0 ? 0.01f : (float) facts(w).top;
            }
            var made = aheads.get(w);
            if (oracle != null && day >= Oracle.ENOUGH && day % 10 == 0 && (w == 0 || day > split)) {
                made.put(day, oracle.ahead(Arrays.copyOf(shares[w], day + 1)));
            }
            known[w] = Arrays.copyOf(shares[w], day + 1);
            ahead[w] = made.isEmpty() ? null : made.lastEntry().getValue();
            var old = made.ceilingEntry(Math.max(0, day - Oracle.DAYS));
            then[w] = old == null || old.getKey() >= day ? null : old.getValue();
        }
        curves = new Curves(curves.version + 1, known, ahead, then);
    }

    private void see(Look look) {
        double yaw = look.yaw;
        double pitch = Math.clamp(look.pitch, 0.06, 1.5);
        double distance = Math.clamp(look.distance, 0.5, 5);
        double open = opened * opened * (3 - 2 * opened);
        double[] to = {Math.cos(pitch) * Math.sin(yaw), Math.sin(pitch), Math.cos(pitch) * Math.cos(yaw)};
        double[] right = {Math.cos(yaw), 0, -Math.sin(yaw)};
        double[] up = {-Math.sin(pitch) * Math.sin(yaw), Math.cos(pitch), -Math.sin(pitch) * Math.cos(yaw)};
        distance *= 1 + 0.72 * open; // two islands have half the room each
        for (int i = 0; i < 3; i++) {
            view.set(i, (float) (distance * to[i]));
            view.set(3 + i, (float) right[i]);
            view.set(6 + i, (float) up[i]);
            view.set(9 + i, (float) -to[i]);
        }
        view.set(12, WIDTH * 1.05f);
        view.set(13, (float) (time % 3600));
        view.set(14, (float) (WIDTH * (1 - 0.5 * open)));
        view.set(15, (float) (WIDTH * (0.5 - 0.25 * open)));
        view.set(16, (float) (WIDTH * (1.25 - 0.5 * open)));
        view.set(17, 0.011f);
        view.set(18, HEIGHT * 0.35f);
    }

    /** From the counts: how much there is in each step, and who has it. */
    private Facts facts(int world) {
        double cookies = 0;
        for (int i = 0; i < Monsters.BINS; i++) {
            cookies += counts[world].get(i) * middle(i);
        }
        long top = MONSTERS / 100;
        double theirs = 0;
        double most = 0;
        for (int i = Monsters.BINS - 1; i >= 0 && top > 0; i--) {
            int here = counts[world].get(i);
            if (here > 0 && most == 0) {
                most = middle(i);
            }
            long take = Math.min(top, here);
            theirs += take * middle(i);
            top -= take;
        }
        long hungry = 0;
        long half = 0;
        double median = 0;
        for (int i = 0; i < Monsters.BINS; i++) {
            int here = counts[world].get(i);
            hungry += middle(i) < 0.1 ? here : 0;
            half += here;
            if (median == 0 && half >= MONSTERS / 2) {
                median = middle(i);
            }
        }
        return new Facts(theirs / Math.max(cookies, 1e-9), hungry, median, most);
    }

    private static double middle(int bin) {
        return bin == 0 ? 0 : Math.pow(2, (bin + 0.5) / 4 - 14);
    }

    private void plan(int worlds) throws Exception {
        String name = "country" + plans++;
        int smallWidth = WIDTH / Eye.SMALL;
        int smallHeight = HEIGHT / Eye.SMALL;
        var c = new KernelContext();
        var grid = new GridScheduler();
        var graph = new TaskGraph(name).transferToDevice(DataTransferMode.FIRST_EXECUTION, jars[0], jars[1], sums[0], sums[1], some[0], some[1], all[0], all[1], counts[0], counts[1], island.homes, island.heights, map, lit, scene, depth, light, small, blurred)
                .transferToDevice(DataTransferMode.EVERY_EXECUTION, clock, view);
        graph.task("clear", Eye::clear, c, map, map.getSize());
        grid.addWorkerGrid(name + ".clear", threads(map.getSize()));
        for (int w = 0; w < worlds; w++) {
            graph.task("trade" + w, Monsters::trade, c, jars[w], clock, MONSTERS);
            laws[w].collect(graph, "collect" + w, c, jars[w], sums[w], clock, MONSTERS);
            graph.task("some" + w, Monsters::add, c, sums[w], some[w], clock, MONSTERS / Law.GROUP, Law.SOME);
            graph.task("all" + w, Monsters::add, c, some[w], all[w], clock, MONSTERS / Law.GROUP / Law.SOME, MONSTERS / Law.GROUP / Law.SOME);
            laws[w].settle(graph, "settle" + w, c, jars[w], all[w], clock, MONSTERS);
            graph.task("empty" + w, Monsters::empty, c, counts[w], Monsters.BINS);
            graph.task("measure" + w, Monsters::measure, c, jars[w], counts[w], MONSTERS);
            graph.task("ground" + w, Eye::ground, c, island.homes, jars[w], map, w, worlds, MONSTERS);
            grid.addWorkerGrid(name + ".trade" + w, threads(MONSTERS / 2));
            grid.addWorkerGrid(name + ".collect" + w, threads(MONSTERS / Law.GROUP));
            grid.addWorkerGrid(name + ".some" + w, threads(MONSTERS / Law.GROUP / Law.SOME));
            grid.addWorkerGrid(name + ".all" + w, threads(1));
            grid.addWorkerGrid(name + ".settle" + w, threads(MONSTERS));
            grid.addWorkerGrid(name + ".empty" + w, threads(Monsters.BINS));
            grid.addWorkerGrid(name + ".measure" + w, threads(MONSTERS));
            grid.addWorkerGrid(name + ".ground" + w, threads(MONSTERS));
        }
        graph.task("spread", Eye::spread, c, map, lit, MONSTERS).task("land", Eye::land, c, island.heights, lit, view, scene, depth, WIDTH, HEIGHT).task("dark", Eye::clear, c, light, light.getSize());
        grid.addWorkerGrid(name + ".spread", threads(lit.getSize()));
        grid.addWorkerGrid(name + ".land", threads(WIDTH * HEIGHT));
        grid.addWorkerGrid(name + ".dark", threads(light.getSize()));
        for (int w = 0; w < worlds; w++) {
            graph.task("shine" + w, Eye::shine, c, island.homes, jars[w], view, depth, light, w, worlds, MONSTERS, WIDTH, HEIGHT);
            grid.addWorkerGrid(name + ".shine" + w, threads(MONSTERS));
        }
        graph.task("shrink", Eye::shrink, c, light, small, WIDTH, smallWidth, smallHeight).task("glow", Eye::glow, c, small, blurred, 0, smallWidth, smallHeight).task("glow2", Eye::glow, c, blurred, small, 1, smallWidth, smallHeight)
                .task("develop", Eye::develop, c, scene, light, small, view, picture, WIDTH, HEIGHT).transferToHost(DataTransferMode.EVERY_EXECUTION, picture, counts[0], counts[1]).transferToHost(DataTransferMode.UNDER_DEMAND, jars[0], jars[1]);
        for (String task : new String[] {".shrink", ".glow", ".glow2"}) {
            grid.addWorkerGrid(name + task, threads(small.getSize()));
        }
        grid.addWorkerGrid(name + ".develop", threads(WIDTH * HEIGHT));
        var next = new TornadoExecutionPlan(graph.snapshot()).withGridScheduler(grid);
        try {
            next.withPreCompilation();
        } catch (RuntimeException e) {
            next.close();
            throw e;
        }
        close();
        plan = next;
    }

    private static WorkerGrid1D threads(int needed) {
        var grid = new WorkerGrid1D((needed + TEAM - 1) / TEAM * TEAM);
        grid.setLocalWork(TEAM, 1, 1);
        return grid;
    }

    private void close() throws Exception {
        if (plan != null) {
            plan.freeDeviceMemory();
            plan.close();
            plan = null;
        }
    }

    void stop(@Observes ShutdownEvent event) throws Exception {
        gpu.submit(() -> {
            if (oracle != null) {
                oracle.close();
            }
            close();
            return null;
        });
        gpu.shutdown();
        gpu.awaitTermination(5, TimeUnit.SECONDS);
    }
}
