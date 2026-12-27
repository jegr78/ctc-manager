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
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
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
 * Fails every test class that leaves the shared in-memory database different from how it found it.
 * What a Spring context writes while it starts counts as seed data. A {@code @Nested} class belongs to its outer class.
 */
public class SharedDatabaseGuard
        implements TestExecutionListener, ApplicationContextInitializer<ConfigurableApplicationContext>, Ordered {

    private static final int ROWS_PER_HEADING = 5;

    private static final List<String> LOG = new CopyOnWriteArrayList<>();

    private static OpenClass open;

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(SharedDatabaseGuard::writeLog, "SharedDatabaseGuard-shutdown"));
    }

    private static final class OpenClass {
        private final Class<?> type;
        private final Map<String, Map<String, Row>> expected;
        private long nanos;

        private OpenClass(Class<?> type, Map<String, Map<String, Row>> expected) {
            this.type = type;
            this.expected = expected;
        }
    }

    private enum Change { ADDED, REMOVED, CHANGED }

    private record Difference(Change change, String table, String key, Row before, Row after) {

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
        open = new OpenClass(type, new HashMap<>(SharedDatabaseSnapshot.read().tables()));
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
        List<Difference> findings = differences(finished.expected, now.tables());
        long micros = (finished.nanos + System.nanoTime() - start) / 1000;
        LOG.add(finished.type.getName() + "\t" + now.size() + "\t" + micros + "\t" + findings.size());
        if (!findings.isEmpty()) {
            throw new AssertionError(message(finished.type, findings));
        }
    }

    /** The class may start its context late, so the seed data is taken over at the end of the start. */
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        var beforeStart = SharedDatabaseSnapshot.read().tables();
        context.addApplicationListener(new ApplicationListener<AvailabilityChangeEvent<?>>() {
            @Override
            public void onApplicationEvent(AvailabilityChangeEvent<?> event) {
                if (open != null && event.getState() == ReadinessState.ACCEPTING_TRAFFIC && event.getSource() == context) {
                    acceptAsSeed(differences(beforeStart, SharedDatabaseSnapshot.read().tables()));
                }
            }
        });
    }

    private static void acceptAsSeed(List<Difference> changes) {
        Map<String, List<Difference>> byTable = new HashMap<>();
        changes.forEach(change -> byTable.computeIfAbsent(change.table(), table -> new ArrayList<>()).add(change));
        byTable.forEach((table, rows) -> {
            Map<String, Row> expected = new HashMap<>(open.expected.getOrDefault(table, Map.of()));
            for (Difference row : rows) {
                if (row.after() == null) {
                    expected.remove(row.key());
                } else {
                    expected.put(row.key(), row.after());
                }
            }
            open.expected.put(table, expected);
        });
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

    private static String message(Class<?> type, List<Difference> findings) {
        Map<String, List<Difference>> byHeading = new TreeMap<>();
        findings.forEach(finding -> byHeading.computeIfAbsent(
                finding.table() + " " + finding.change().name().toLowerCase(Locale.ROOT), heading -> new ArrayList<>()).add(finding));
        StringBuilder message = new StringBuilder(type.getName())
                .append(" changed the shared test database and did not restore it, so later classes in this JVM would trip over it."
                        + " Use @Transactional, or remove created rows and restore seeded rows in @AfterEach"
                        + " (.planning/codebase/TESTING.md, \"Shared database guard\").");
        byHeading.forEach((heading, rows) -> {
            message.append("\n  ").append(heading).append(": ").append(rows.size());
            rows.stream().limit(ROWS_PER_HEADING).forEach(row -> message.append("\n    ").append(row.describe()));
        });
        return message.toString();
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
