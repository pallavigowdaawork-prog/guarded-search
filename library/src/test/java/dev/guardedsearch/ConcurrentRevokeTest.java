package dev.guardedsearch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

/** A search that starts after a revoke (or delete) has returned must never see the document. */
class ConcurrentRevokeTest {

    private static final String SECRET = "the merger price is forty two";
    private static final Person INSIDER = new Person("ines", Set.of("deals"));
    private static final int SEARCHERS = 8;

    @Test
    void searchesStartedAfterRevokeNeverReturnTheDocument() throws Exception {
        runRounds(search -> search.revoke("secret", Reader.group("deals")));
    }

    @Test
    void searchesStartedAfterDeleteNeverReturnTheDocument() throws Exception {
        runRounds(search -> search.delete("secret"));
    }

    private void runRounds(Consumer<GuardedSearch> removeAccess) throws Exception {
        ExecutorService searchers = Executors.newFixedThreadPool(SEARCHERS);
        try (HikariDataSource database = Postgres.newDatabase()) {
            GuardedSearch search = Postgres.searchOn(database);
            search.index(new Document("filler", "public note"), List.of(Reader.group("deals")));
            int seenWhileGranted = 0;
            for (int round = 0; round < 25; round++) {
                search.index(new Document("secret", SECRET), List.of(Reader.group("deals")));
                AtomicBoolean revoked = new AtomicBoolean();
                AtomicBoolean stop = new AtomicBoolean();
                AtomicInteger afterRevoke = new AtomicInteger();
                AtomicInteger beforeRevoke = new AtomicInteger();
                List<Future<Integer>> leaks = new ArrayList<>();
                for (int i = 0; i < SEARCHERS; i++) {
                    leaks.add(searchers.submit(() -> {
                        int leaked = 0;
                        while (!stop.get()) {
                            boolean revokedBeforeStart = revoked.get();
                            boolean found = search.search(INSIDER, SECRET, 5).stream()
                                    .anyMatch(hit -> hit.documentId().equals("secret"));
                            if (revokedBeforeStart) {
                                afterRevoke.incrementAndGet();
                                leaked += found ? 1 : 0;
                            } else if (found) {
                                beforeRevoke.incrementAndGet();
                            }
                        }
                        return leaked;
                    }));
                }
                while (beforeRevoke.get() < 5) {
                    Thread.sleep(2);
                }
                removeAccess.accept(search);
                revoked.set(true);
                while (afterRevoke.get() < 20) {
                    Thread.sleep(2);
                }
                stop.set(true);
                for (Future<Integer> leaked : leaks) {
                    assertThat(leaked.get()).as("searches that started after the commit and still found it").isZero();
                }
                seenWhileGranted += beforeRevoke.get();
            }
            assertThat(seenWhileGranted).as("the document really was findable until the revoke").isGreaterThan(100);
        } finally {
            searchers.shutdownNow();
        }
    }
}
