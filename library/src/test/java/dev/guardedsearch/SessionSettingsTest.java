package dev.guardedsearch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** What a search does to the database session it borrows. One connection, so every statement sees the same one. */
class SessionSettingsTest {

    private final Person reader = new Person("x", Set.of("half"));

    @Test
    void postgresNeverSwitchesTheSearchToAGenericPlan() {
        try (HikariDataSource database = oneConnection()) {
            GuardedSearch search = Postgres.searchOn(database);
            for (int i = 0; i < 500; i++) {
                search.index(new Document("doc" + i, "passage " + i),
                        List.of(Reader.group(i % 2 == 0 ? "half" : "other")));
            }
            JdbcTemplate jdbc = new JdbcTemplate(database);
            jdbc.execute("VACUUM ANALYZE gs_chunk");
            // The driver prepares on the server after 5 calls; Postgres considers a generic plan after 5 more.
            for (int i = 0; i < 25; i++) {
                search.search(reader, "question " + i, 10);
            }

            Map<String, Object> plans = jdbc.queryForMap(
                    "SELECT generic_plans, custom_plans FROM pg_prepared_statements WHERE statement LIKE '%readers &&%'");
            assertThat((Long) plans.get("custom_plans")).isPositive();
            assertThat((Long) plans.get("generic_plans")).isZero();
        }
    }

    @Test
    void theExactRetryPutsIndexScansBackAsItFoundThem() {
        try (HikariDataSource database = oneConnection()) {
            GuardedSearch search = Postgres.searchOn(database);
            search.index(new Document("only", "one readable passage"), List.of(Reader.group("half")));
            JdbcTemplate jdbc = new JdbcTemplate(database);
            TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(database));

            for (String before : List.of("on", "off")) {
                transaction.executeWithoutResult(status -> {
                    jdbc.execute("SET LOCAL enable_indexscan = " + before);
                    long retries = search.store.exactRetries.sum();
                    assertThat(search.search(reader, "question", 10)).hasSize(1);
                    assertThat(search.store.exactRetries.sum()).as("the retry ran").isEqualTo(retries + 1);
                    assertThat(indexScan(jdbc)).as("inside the caller's transaction").isEqualTo(before);
                });
                assertThat(indexScan(jdbc)).as("on the connection afterwards").isEqualTo("on");
            }
            assertThat(search.search(reader, "question", 10)).hasSize(1);
            assertThat(indexScan(jdbc)).isEqualTo("on");
        }
    }

    private static String indexScan(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SHOW enable_indexscan", String.class);
    }

    private static HikariDataSource oneConnection() {
        HikariDataSource database = Postgres.newDatabase();
        database.setMaximumPoolSize(1);
        return database;
    }
}
