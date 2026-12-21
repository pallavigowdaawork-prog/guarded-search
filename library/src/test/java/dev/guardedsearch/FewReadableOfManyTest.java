package dev.guardedsearch;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Array;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Someone who may read 5 of 4000 passages still gets all 5. A vector index alone only hands back its nearest 40
 * candidates, so with the permission filter on top it would return almost nothing.
 */
class FewReadableOfManyTest {

    private static final int TOTAL = 4000;
    private static final int READABLE = 5;
    private static final String QUERY = "what is the budget";

    @Test
    void whenPostgresChoosesTheReadersIndexTheAnswerIsStillComplete() {
        try (HikariDataSource database = Postgres.newDatabase()) {
            assertComplete(database, false);
        }
    }

    @Test
    void whenPostgresWalksTheVectorIndexIterativeScansKeepTheAnswerComplete() {
        // Switching off bitmap and sequential scans makes the planner prefer the HNSW index, the case iterative scans exist for.
        try (HikariDataSource database = Postgres.newDatabase("SET enable_bitmapscan = off; SET enable_seqscan = off")) {
            assertComplete(database, true);
        }
    }

    private static void assertComplete(HikariDataSource database, boolean vectorIndexExpected) {
        {
            GuardedSearch search = Postgres.searchOn(database);
            for (int i = 0; i < TOTAL; i++) {
                List<Reader> readers = i < READABLE ? List.of(Reader.group("few")) : List.of(Reader.group("everyone"));
                search.index(new Document("doc" + i, "passage number " + i), readers);
            }
            JdbcTemplate jdbc = new JdbcTemplate(database);
            jdbc.execute("ANALYZE gs_chunk");
            Person reader = new Person("rita", Set.of("few"));

            if (vectorIndexExpected) {
                assertThat(plan(database, reader)).as("the HNSW index answers the query").contains("gs_chunk_embedding");
                assertThat(rowsWith(database, "off", reader)).as("index alone, filter on top").hasSizeLessThan(READABLE);
            }

            List<Hit> hits = search.search(reader, QUERY, READABLE);
            assertThat(hits).hasSize(READABLE);
            assertThat(hits).extracting(Hit::documentId).allMatch(id -> Integer.parseInt(id.substring(3)) < READABLE);
            assertThat(search.search(reader, QUERY, 50)).as("asking for more than exists").hasSize(READABLE);
            assertThat(search.search(new Person("nobody", Set.of()), QUERY, READABLE)).isEmpty();
        }
    }

    private static List<String> rowsWith(HikariDataSource database, String iterativeScan, Person person) {
        return inTransaction(database, iterativeScan, "", person);
    }

    private static String plan(HikariDataSource database, Person person) {
        return String.join("\n", inTransaction(database, "strict_order", "EXPLAIN ", person));
    }

    private static List<String> inTransaction(HikariDataSource database, String iterativeScan, String prefix, Person person) {
        JdbcTemplate jdbc = new JdbcTemplate(database);
        float[] vector = FakeEmbeddings.vector(QUERY);
        String literal = java.util.Arrays.toString(vector).replace(" ", "");
        return new TransactionTemplate(new DataSourceTransactionManager(database)).execute(status -> {
            jdbc.execute("SET LOCAL hnsw.iterative_scan = " + iterativeScan);
            return jdbc.query(con -> {
                var ps = con.prepareStatement(prefix + ChunkStore.SEARCH);
                ps.setString(1, literal);
                List<String> keys = new ArrayList<>();
                person.readers().forEach(reader -> keys.add(reader.key()));
                Array array = con.createArrayOf("text", keys.toArray());
                ps.setArray(2, array);
                ps.setString(3, literal);
                ps.setInt(4, READABLE);
                return ps;
            }, (rs, i) -> rs.getString(1));
        });
    }
}
