package demo.whatif;

import ai.beestream.jitsql.calcite.JitsqlCalcite;
import ai.beestream.jitsql.columnar.SqlType;
import ai.beestream.jitsql.columnar.TableDef;
import ai.beestream.jitsql.runtime.Engine;
import ai.beestream.jitsql.runtime.Options;
import io.quarkus.runtime.ShutdownEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.ValueLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;
import org.apache.iceberg.DataFile;
import org.apache.iceberg.FileScanTask;
import org.apache.iceberg.PartitionSpec;
import org.apache.iceberg.Schema;
import org.apache.iceberg.Table;
import org.apache.iceberg.catalog.Namespace;
import org.apache.iceberg.catalog.TableIdentifier;
import org.apache.iceberg.data.GenericRecord;
import org.apache.iceberg.data.Record;
import org.apache.iceberg.data.parquet.GenericParquetReaders;
import org.apache.iceberg.data.parquet.GenericParquetWriter;
import org.apache.iceberg.expressions.Expressions;
import org.apache.iceberg.inmemory.InMemoryCatalog;
import org.apache.iceberg.parquet.Parquet;
import org.apache.iceberg.types.Types;
import org.jboss.logging.Logger;
import uk.ac.manchester.tornado.api.types.arrays.FloatArray;

/** What everybody had in earlier days: an Apache Iceberg table. The other history is a branch of it, and jitSQL compares the two. */
@ApplicationScoped
public class History {

    private static final Logger LOG = Logger.getLogger("History");
    private static final int FILES = 8;
    private static final double COOKIES = 100; // in a full jar
    private static final String[] BRANCHES = {"main", "what_if"};
    private static final Schema SCHEMA = new Schema(Types.NestedField.required(1, "monster", Types.IntegerType.get()), Types.NestedField.required(2, "cookies", Types.IntegerType.get()),
            Types.NestedField.required(3, "exact", Types.FloatType.get()));

    /** A question to both histories, and its answer. */
    record Answer(String about, String sql, long monsters, double millis) {
    }

    /** Who has an empty jar as it was, and the most of all these under the new rules. */
    record Monster(int monster, double jars) {
    }

    /** @param day of the snapshots that were compared */
    record Compared(int day, List<Answer> answers, Monster star) {
    }

    /** A history that parted from the first one. */
    record Branch(String name, int from, int to) {
    }

    /** @param days that are saved of each world @param branches with the current one at the end */
    record Told(List<Integer> days, List<Branch> branches, Compared compared) {
    }

    private static final String[][] QUESTIONS = {
        {"hungry as it was, but not under the new rules", """
            SELECT count(*) AS monsters
            FROM as_it_was JOIN what_if ON as_it_was.monster = what_if.monster
            WHERE as_it_was.cookies < 10 AND what_if.cookies >= 50"""},
        {"hungry only because of the new rules", """
            SELECT count(*) AS monsters
            FROM as_it_was JOIN what_if ON as_it_was.monster = what_if.monster
            WHERE as_it_was.cookies >= 50 AND what_if.cookies < 10"""},
    };

    /** What the biggest winner of the change has, among those who had nothing. */
    private static final String MOST = """
            SELECT max(what_if.cookies) AS cookies
            FROM as_it_was JOIN what_if ON as_it_was.monster = what_if.monster
            WHERE as_it_was.cookies < 1""";
    private static final String WHO = """
            SELECT min(what_if.monster) AS monster
            FROM as_it_was JOIN what_if ON as_it_was.monster = what_if.monster
            WHERE as_it_was.cookies < 1 AND what_if.cookies >= %d""";

    private final ExecutorService clerk = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("history").factory());
    private Path folder;
    private Table table;
    private volatile boolean ending;
    private final List<Map<Integer, Long>> saved = List.of(new ConcurrentSkipListMap<>(), new ConcurrentSkipListMap<>()); // day to snapshot
    private final List<Branch> older = new ArrayList<>();
    private volatile int from = -1;
    private volatile Compared compared;

    /** A new country, with a table of its own. */
    void begin() throws Exception {
        clerk.submit(() -> {
            clean();
            folder = Files.createTempDirectory("what-if");
            var catalog = new InMemoryCatalog();
            catalog.initialize("history", Map.of("warehouse", folder.toString()));
            catalog.createNamespace(Namespace.of("country"));
            table = catalog.buildTable(TableIdentifier.of("country", "monsters"), SCHEMA).withLocation(folder.resolve("monsters").toString()).create();
            Files.createDirectories(folder.resolve("monsters/data"));
            for (var s : saved) {
                s.clear();
            }
            synchronized (older) {
                older.clear();
            }
            from = -1;
            compared = null;
            return null;
        }).get();
    }

    /** Often in the beginning, when much happens. */
    static boolean worthSaving(int day) {
        return day % (day <= 100 ? 10 : day <= 300 ? 20 : day <= 1000 ? 50 : 250) == 0;
    }

    boolean has(int world, int day) {
        return saved.get(world).containsKey(day);
    }

    private boolean written(int world, int day) {
        return saved.get(world).getOrDefault(day, -1L) != -1;
    }

    /** The last day that is saved, not after this one. */
    int before(int world, int day) {
        return ((ConcurrentSkipListMap<Integer, Long>) saved.get(world)).floorKey(day);
    }

    /** Takes a copy, and writes it while the country goes on. */
    void save(int world, int day, FloatArray jars) {
        float[] copy = jars.getSegment().toArray(ValueLayout.JAVA_FLOAT);
        saved.get(world).put(day, -1L);
        clerk.submit(() -> {
            if (ending) {
                return;
            }
            try {
                write(world, day, copy);
            } catch (RejectedExecutionException e) { // Iceberg stopped its threads already: the program ends
                ending = true;
                return;
            } catch (Throwable t) {
                saved.get(world).remove(day);
                LOG.error("Day " + day + " was not saved", t);
                return;
            }
            if (day > from && written(0, day) && written(1, day)) {
                try {
                    compare(day);
                } catch (Throwable t) {
                    if (!ending) {
                        LOG.error("Day " + day + " was not compared", t);
                    }
                }
            }
        });
    }

    private void write(int world, int day, float[] jars) {
        int part = jars.length / FILES;
        String name = BRANCHES[world] + "-" + day + "-" + System.nanoTime() + "-";
        List<DataFile> files = IntStream.range(0, FILES).parallel().mapToObj(p -> {
            try {
                var out = Parquet.writeData(org.apache.iceberg.Files.localOutput(folder.resolve("monsters/data/" + name + p + ".parquet").toFile())).schema(SCHEMA).withSpec(PartitionSpec.unpartitioned())
                        .createWriterFunc(GenericParquetWriter::create).set("write.parquet.compression-codec", "uncompressed").build();
                try (out) {
                    var row = GenericRecord.create(SCHEMA);
                    for (int i = p * part; i < (p + 1) * part; i++) {
                        row.set(0, i);
                        row.set(1, (int) Math.min(COOKIES * jars[i], Integer.MAX_VALUE));
                        row.set(2, jars[i]);
                        out.write(row);
                    }
                }
                return out.toDataFile();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }).toList();
        var change = table.newOverwrite().toBranch(BRANCHES[world]).overwriteByRowFilter(Expressions.alwaysTrue()).set("day", "" + day);
        files.forEach(change::addFile);
        change.commit();
        saved.get(world).put(day, table.refs().get(BRANCHES[world]).snapshotId());
    }

    /** What everybody had in a saved day. */
    FloatArray read(int world, int day) throws Exception {
        return clerk.submit(() -> {
            var jars = new FloatArray(Country.MONSTERS);
            files(world, day).parallelStream().forEach(file -> {
                try (var rows = Parquet.read(org.apache.iceberg.Files.localInput(file)).project(SCHEMA).createReaderFunc(s -> GenericParquetReaders.buildReader(SCHEMA, s)).<Record>build()) {
                    for (var row : rows) {
                        jars.set((Integer) row.get(0), (Float) row.get(2));
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            return jars;
        }).get();
    }

    private List<String> files(int world, int day) throws IOException {
        try (var tasks = table.newScan().useSnapshot(saved.get(world).get(day)).planFiles()) {
            return StreamSupport.stream(tasks.spliterator(), false).map((FileScanTask t) -> t.file().location()).toList();
        }
    }

    /** A new branch that begins with a saved day of the first history. The one of before keeps its snapshots under another name. */
    void split(int day) throws Exception {
        clerk.submit(() -> {
            var change = table.manageSnapshots();
            if (from >= 0) {
                synchronized (older) {
                    String name = "what_if_" + (older.size() + 1);
                    change.renameBranch(BRANCHES[1], name);
                    older.add(new Branch(name, from, before(1, Integer.MAX_VALUE)));
                }
            }
            change.createBranch(BRANCHES[1], saved.get(0).get(day)).commit();
            saved.get(1).clear();
            saved.get(1).put(day, saved.get(0).get(day));
            from = day;
            compared = null;
            return null;
        }).get();
    }

    /** jitSQL reads the files of the two snapshots. */
    private void compare(int day) throws Exception {
        var here = folder.resolve("compare-" + System.nanoTime());
        var catalog = new ai.beestream.jitsql.columnar.Catalog();
        for (int w = 0; w < 2; w++) {
            var to = Files.createDirectories(here.resolve(Country.WORLDS[w]));
            int i = 0;
            for (String file : files(w, day)) {
                Files.createSymbolicLink(to.resolve(i++ + ".parquet"), Path.of(file));
            }
            catalog.add(TableDef.table(Country.WORLDS[w]).col("monster", SqlType.INTEGER).col("cookies", SqlType.INTEGER).build());
        }
        var answers = new ArrayList<Answer>();
        Monster star = null;
        try (var engine = new Engine(catalog, here, Options.defaults()); var sql = new JitsqlCalcite(engine, here, Engine.Mode.CPU)) {
            for (var q : QUESTIONS) {
                sql.query(q[1]); // the first time it is compiled
                long begin = System.nanoTime();
                var result = sql.query(q[1]);
                answers.add(new Answer(q[0], q[1], ((Number) result.rows().getFirst()[0]).longValue(), (System.nanoTime() - begin) / 1e6));
            }
            if (sql.query(MOST).rows().getFirst()[0] instanceof Number most && most.intValue() >= COOKIES) {
                int who = ((Number) sql.query(WHO.formatted(most.intValue())).rows().getFirst()[0]).intValue();
                star = new Monster(who, most.intValue() / COOKIES);
            }
        } finally {
            delete(here);
        }
        compared = new Compared(day, answers, star);
    }

    Told told() {
        synchronized (older) {
            var branches = new ArrayList<>(older);
            if (from >= 0) {
                branches.add(new Branch(BRANCHES[1], from, before(1, Integer.MAX_VALUE)));
            }
            return new Told(List.copyOf(saved.get(0).keySet()), branches, compared);
        }
    }

    private void clean() throws IOException {
        if (folder != null) {
            delete(folder);
            folder = null;
        }
    }

    private static void delete(Path what) throws IOException {
        try (var files = Files.walk(what)) {
            for (var file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(file);
            }
        }
    }

    void stop(@Observes ShutdownEvent event) throws Exception {
        ending = true;
        clerk.submit(() -> {
            clean();
            return null;
        }).get();
        clerk.shutdown();
    }
}
