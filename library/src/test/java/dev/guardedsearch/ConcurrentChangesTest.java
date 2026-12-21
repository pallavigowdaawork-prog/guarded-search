package dev.guardedsearch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Index, grant, revoke and delete on one document at the same moment must not fail, deadlock or half-apply. */
class ConcurrentChangesTest {

    private static final String DOC = "doc";

    @Test
    void permissionChangesRacingReindexesAllSucceedAndLeaveOneWholeVersion() throws Exception {
        try (HikariDataSource database = Postgres.newDatabase()) {
            GuardedSearch search = Postgres.searchOn(database);
            search.index(new Document(DOC, text("start")), List.of(Reader.user("boss")));
            List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
            List<Runnable> jobs = new ArrayList<>();
            for (int t = 0; t < 2; t++) {
                int version = t;
                jobs.add(() -> repeat(failures, 60, i -> search.index(new Document(DOC, text("v" + version + "-" + i)), List.of(Reader.user("boss")))));
            }
            for (int t = 0; t < 6; t++) {
                Reader reader = Reader.user("user" + t);
                jobs.add(() -> repeat(failures, 60, i -> {
                    search.grant(DOC, reader);
                    search.revoke(DOC, reader);
                }));
            }
            runTogether(jobs);

            assertThat(failures).as("every call succeeds").isEmpty();
            JdbcTemplate jdbc = new JdbcTemplate(database);
            assertThat(jdbc.queryForList("SELECT passage FROM gs_chunk WHERE document_id = ?", String.class, DOC))
                    .as("one whole version, not a mixture").hasSize(3);
            assertThat(jdbc.queryForList("SELECT DISTINCT split_part(passage, ' ', 1) FROM gs_chunk", String.class)).hasSize(1);
        }
    }

    @Test
    void deleteRacingEverythingElseOnlyEverFailsWithNoSuchDocument() throws Exception {
        try (HikariDataSource database = Postgres.newDatabase()) {
            GuardedSearch search = Postgres.searchOn(database);
            List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
            List<Runnable> jobs = new ArrayList<>();
            jobs.add(() -> repeat(failures, 80, i -> search.delete(DOC)));
            jobs.add(() -> repeat(failures, 80, i -> search.index(new Document(DOC, text("v" + i)), List.of(Reader.user("boss")))));
            for (int t = 0; t < 4; t++) {
                Reader reader = Reader.user("user" + t);
                jobs.add(() -> repeat(failures, 80, i -> {
                    try {
                        search.grant(DOC, reader);
                        search.revoke(DOC, reader);
                    } catch (IllegalArgumentException e) {
                        assertThat(e).hasMessage("no such document: " + DOC);
                    }
                }));
            }
            runTogether(jobs);

            assertThat(failures).isEmpty();
        }
    }

    @Test
    void aReaderOfAReindexedDocumentNeverSeesItMissingInTheMiddle() throws Exception {
        try (HikariDataSource database = Postgres.newDatabase()) {
            GuardedSearch search = Postgres.searchOn(database);
            search.index(new Document(DOC, text("start")), List.of(Reader.group("all")));
            AtomicBoolean done = new AtomicBoolean();
            List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
            List<Runnable> jobs = new ArrayList<>();
            jobs.add(() -> {
                repeat(failures, 150, i -> search.index(new Document(DOC, text("v" + i)), List.of(Reader.group("all"))));
                done.set(true);
            });
            for (int t = 0; t < 3; t++) {
                jobs.add(() -> repeat(failures, Integer.MAX_VALUE, i -> {
                    if (done.get()) {
                        throw new StopSearching();
                    }
                    assertThat(search.search(new Person("sam", Set.of("all")), "anything", 10))
                            .as("the document is replaced in one step").hasSize(3);
                }));
            }
            runTogether(jobs);

            assertThat(failures).isEmpty();
        }
    }

    @Test
    void twoInstancesStartingTogetherOnAnEmptyDatabaseBothStart() throws Exception {
        for (int round = 0; round < 8; round++) {
            try (HikariDataSource database = Postgres.newDatabase()) {
                List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
                runTogether(List.of(() -> repeat(failures, 1, i -> Postgres.searchOn(database)),
                        () -> repeat(failures, 1, i -> Postgres.searchOn(database))));
                assertThat(failures).isEmpty();
            }
        }
    }

    private static String text(String version) {
        return version + " " + "x".repeat(780) + "\n\n" + version + " " + "y".repeat(780) + "\n\n" + version + " " + "z".repeat(780);
    }

    private interface Step {
        void run(int i) throws Exception;
    }

    private static class StopSearching extends RuntimeException {
    }

    private static void repeat(List<Throwable> failures, int times, Step step) {
        try {
            for (int i = 0; i < times; i++) {
                step.run(i);
            }
        } catch (StopSearching stop) {
            // the re-indexing thread finished
        } catch (Throwable e) {
            failures.add(e);
        }
    }

    private static void runTogether(List<Runnable> jobs) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(jobs.size());
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> running = new ArrayList<>();
            for (Runnable job : jobs) {
                running.add(pool.submit(() -> {
                    start.await();
                    job.run();
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : running) {
                future.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
