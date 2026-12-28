package org.ctc.testsupport;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.ctc.testsupport.SharedDatabaseSnapshot.Row;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListener;

/**
 * Fails every test class that leaves the shared in-memory database or the logo files of its teams different from how it found them.
 * Only the first completed start of a context on it writes seed data. A {@code @Nested} class belongs to its outer class.
 */
public class SharedDatabaseGuard
        implements TestExecutionListener, ApplicationContextInitializer<ConfigurableApplicationContext>, Ordered {

    private static final int ROWS_PER_HEADING = 5;

    private static final String HOW_TO_FIX = "Later classes in this JVM would trip over these rows. Use @Transactional, or remove created rows"
            + " and restore seeded rows in @AfterEach (.planning/codebase/TESTING.md, \"Shared database guard\").";

    private static final List<String> LOG = new CopyOnWriteArrayList<>();

    /** The content before a class changed it, empty for a row it added: restoring a reported row is no new finding. */
    private static final Map<RowId, Optional<Row>> REPORTED = new HashMap<>();

    private static OpenClass open;

    private static boolean seeded;

    private static SeededLogos logos = SeededLogos.NONE;

    private static String lastClass;

    private static SharedDatabaseSnapshot lastState = SharedDatabaseSnapshot.EMPTY;

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(SharedDatabaseGuard::writeLog, "SharedDatabaseGuard-shutdown"));
    }

    private record RowId(String table, String key) {
    }

    private static final class OpenClass {
        private final Class<?> type;
        private final String lateWrites;
        private SharedDatabaseSnapshot expected;
        private long nanos;

        private OpenClass(Class<?> type, String lateWrites, SharedDatabaseSnapshot expected) {
            this.type = type;
            this.lateWrites = lateWrites;
            this.expected = expected;
        }
    }

    private enum Change { ADDED, REMOVED, CHANGED }

    private record Difference(Change change, String table, String key, Row before, Row after) {

        private RowId id() {
            return new RowId(table, key);
        }

        private String describe() {
            String row = key + (after == null ? before : after).label();
            return change == Change.CHANGED ? row + " " + before.changedColumns(after) : row;
        }
    }

    /** First before a class and last after it, so that SQL scripts of the class count as its own work. */
    @Override
    public int getOrder() {
        return HIGHEST_PRECEDENCE;
    }

    @Override
    public void beforeTestClass(TestContext testContext) {
        Class<?> type = testContext.getTestClass();
        if (open != null && type.isMemberClass() && !Modifier.isStatic(type.getModifiers())) {
            return;
        }
        long start = System.nanoTime();
        SharedDatabaseSnapshot now = SharedDatabaseSnapshot.read();
        String lateWrites = "";
        if (lastState.exists()) {
            lateWrites = report("Rows were written after " + lastClass + " ended, before " + type.getName() + " started.", findings(lastState, now));
        }
        CreatedRows.startNewClass();
        open = new OpenClass(type, lateWrites, now);
        open.nanos = System.nanoTime() - start;
    }

    @Override
    public void afterTestClass(TestContext testContext) {
        if (open == null || open.type != testContext.getTestClass()) {
            return;
        }
        OpenClass finished = open;
        open = null;
        long start = System.nanoTime();
        SharedDatabaseSnapshot now = SharedDatabaseSnapshot.read();
        lastClass = finished.type.getName();
        // Without a completed start the content is a partial seed that the next start may complete.
        List<Difference> findings = seeded ? findings(finished.expected, now) : List.of();
        lastState = seeded ? now : SharedDatabaseSnapshot.EMPTY;
        String lostLogos = lostLogos();
        long micros = (finished.nanos + System.nanoTime() - start) / 1000;
        LOG.add(lastClass + "\t" + now.size() + "\t" + micros + "\t" + findings.size());
        String problems = Stream.of(report(lastClass + " changed the shared test database and did not restore it.", findings), lostLogos, finished.lateWrites)
                .filter(problem -> !problem.isEmpty()).collect(Collectors.joining("\n"));
        if (!problems.isEmpty()) {
            throw new AssertionError(problems + "\n" + HOW_TO_FIX);
        }
    }

    /** The class may start its context late, so the seed of a new database is taken over at the end of that start. */
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        if (!seeded) {
            context.addApplicationListener(new SeedListener());
        }
    }

    private static final class SeedListener implements ApplicationListener<AvailabilityChangeEvent<?>> {

        @Override
        public void onApplicationEvent(AvailabilityChangeEvent<?> event) {
            if (event.getState() != ReadinessState.ACCEPTING_TRAFFIC) {
                return;
            }
            var context = (ConfigurableApplicationContext) event.getSource();
            context.removeApplicationListener(this);
            String url = context.getEnvironment().getProperty("spring.datasource.url", "");
            if (!seeded && url.startsWith(SharedDatabaseSnapshot.URL + ";")) {
                seeded = true;
                SharedDatabaseSnapshot seed = SharedDatabaseSnapshot.read();
                logos = SeededLogos.read(Path.of(context.getEnvironment().getRequiredProperty("app.upload-dir")), seed);
                if (open != null) {
                    open.expected = seed;
                }
            }
        }
    }

    private static String lostLogos() {
        List<Path> lost = logos.restoreLost();
        if (lost.isEmpty()) {
            return "";
        }
        return lastClass + " removed or replaced " + lost.size() + " logo files of the seeded teams, for example " + lost.getFirst()
                + ". A backup import swaps the whole upload folder: a class with a private database needs an upload folder of its own.";
    }

    private static List<Difference> findings(SharedDatabaseSnapshot before, SharedDatabaseSnapshot after) {
        List<Difference> findings = differences(before.tables(), after.tables());
        findings.removeIf(finding -> {
            Optional<Row> original = REPORTED.get(finding.id());
            return original != null && original.map(Row::values).equals(Optional.ofNullable(finding.after()).map(Row::values));
        });
        findings.forEach(finding -> REPORTED.putIfAbsent(finding.id(), Optional.ofNullable(finding.before())));
        return findings;
    }

    private static List<Difference> differences(Map<String, Map<String, Row>> before, Map<String, Map<String, Row>> after) {
        List<Difference> differences = new ArrayList<>();
        after.forEach((table, rows) -> differences(table, before.getOrDefault(table, Map.of()), rows, differences));
        before.forEach((table, rows) -> {
            if (!after.containsKey(table)) {
                differences(table, rows, Map.of(), differences);
            }
        });
        return differences;
    }

    private static void differences(String table, Map<String, Row> before, Map<String, Row> after, List<Difference> differences) {
        if (before == after) {
            return;
        }
        after.forEach((key, row) -> {
            Row old = before.get(key);
            if (old == null) {
                differences.add(new Difference(Change.ADDED, table, key, null, row));
            } else if (!old.values().equals(row.values())) {
                differences.add(new Difference(Change.CHANGED, table, key, old, row));
            }
        });
        before.forEach((key, row) -> {
            if (!after.containsKey(key)) {
                differences.add(new Difference(Change.REMOVED, table, key, row, null));
            }
        });
    }

    private static String report(String title, List<Difference> findings) {
        if (findings.isEmpty()) {
            return "";
        }
        Map<String, List<Difference>> byHeading = new TreeMap<>();
        findings.forEach(finding -> byHeading.computeIfAbsent(
                finding.table() + " " + finding.change().name().toLowerCase(Locale.ROOT), heading -> new ArrayList<>()).add(finding));
        StringBuilder report = new StringBuilder(title);
        byHeading.forEach((heading, rows) -> {
            report.append("\n  ").append(heading).append(": ").append(rows.size());
            rows.stream().limit(ROWS_PER_HEADING).forEach(row -> report.append("\n    ").append(row.describe()));
        });
        return report.toString();
    }

    private static void writeLog() {
        try {
            Path directory = Path.of("target/test-perf");
            Files.createDirectories(directory);
            Files.write(directory.resolve("shared-database-guard-" + ProcessHandle.current().pid() + ".tsv"), LOG);
        } catch (IOException e) {
            System.err.println("SharedDatabaseGuard: could not write its log: " + e.getMessage());
        }
    }
}
