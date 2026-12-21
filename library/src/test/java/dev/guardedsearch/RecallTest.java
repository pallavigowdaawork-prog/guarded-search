package dev.guardedsearch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** The answer must be complete and in order however the hidden documents are arranged around the readable ones. */
class RecallTest {

    private static final String FORCE_VECTOR_INDEX = "SET enable_bitmapscan = off; SET enable_seqscan = off";

    @Test
    void manyIdenticalHiddenPassagesNextToTheQuestionDoNotEmptyTheResults() {
        ClusteredEmbeddings model = new ClusteredEmbeddings(384, 40);
        try (HikariDataSource database = Postgres.newDatabase()) {
            GuardedSearch search = Postgres.searchOn(database, model);
            for (int i = 0; i < 1500; i++) {
                search.index(new Document("open" + i, "readable passage " + i), List.of(Reader.group("staff")));
            }
            for (int i = 0; i < 400; i++) {
                search.index(new Document("board" + i, "the hidden twin"), List.of(Reader.group("board")));
            }
            new JdbcTemplate(database).execute("VACUUM ANALYZE gs_chunk");

            List<Hit> hits = search.search(new Person("sam", Set.of("staff")), "the hidden twin", 10);

            assertThat(hits).hasSize(10).allSatisfy(hit -> assertThat(hit.documentId()).startsWith("open"));
            assertThat(search.search(new Person("sam", Set.of("board")), "the hidden twin", 10)).hasSize(10)
                    .allSatisfy(hit -> assertThat(hit.distance()).isLessThan(1e-4));
        }
    }

    @Test
    void manySearchesOnOneConnectionStayCorrect() {
        try (HikariDataSource database = Postgres.newDatabase()) {
            database.setMaximumPoolSize(1);
            GuardedSearch search = Postgres.searchOn(database);
            for (int i = 0; i < 300; i++) {
                search.index(new Document("doc" + i, "passage " + i), List.of(Reader.group(i < 30 ? "few" : "many")));
            }
            for (int call = 0; call < 40; call++) {
                assertThat(search.search(new Person("sam", Set.of("few")), "question " + call, 10)).hasSize(10);
            }
        }
    }

    @Test
    void theIndexWalkAloneFindsReadablePassagesBehindTwentyOneThousandHiddenOnes() {
        FakeEmbeddings model = new FakeEmbeddings();
        try (HikariDataSource database = Postgres.newDatabase(FORCE_VECTOR_INDEX)) {
            GuardedSearch search = Postgres.searchOn(database, model);
            JdbcTemplate jdbc = new JdbcTemplate(database);
            String question = "the question";
            float[] near = FakeEmbeddings.vector(question);
            SplittableRandom random = new SplittableRandom(3);
            List<Object[]> rows = new ArrayList<>();
            for (int i = 0; i < 21_000; i++) {
                rows.add(row("hidden" + i, noisy(near, random, 0.05), "{group:board}"));
            }
            for (int i = 0; i < 5; i++) {
                rows.add(row("open" + i, noisy(near, random, 3.0), "{group:staff}"));
            }
            jdbc.batchUpdate("INSERT INTO gs_chunk (document_id, ordinal, passage, embedding, readers) VALUES (?, 0, 'x', ?::vector, ?::text[])", rows);
            jdbc.execute("VACUUM ANALYZE gs_chunk");
            long retriesBefore = search.store.exactRetries.sum();

            List<Hit> hits = search.search(new Person("sam", Set.of("staff")), question, 5);

            assertThat(hits).hasSize(5);
            assertThat(search.store.exactRetries.sum() - retriesBefore)
                    .as("the index walk, not the exact second pass, found them").isZero();
        }
    }

    @Test
    void resultsComeBackClosestFirstWhenTheIndexWalksInBatches() {
        ClusteredEmbeddings model = new ClusteredEmbeddings(32, 10);
        try (HikariDataSource database = Postgres.newDatabase(FORCE_VECTOR_INDEX)) {
            GuardedSearch search = Postgres.searchOn(database, model);
            JdbcTemplate jdbc = new JdbcTemplate(database);
            List<Object[]> rows = new ArrayList<>();
            for (int i = 0; i < 3000; i++) {
                String text = "passage " + i;
                rows.add(new Object[] {"doc" + i, text, literal(model.vector(text)), i % 10 == 0 ? "{group:few}" : "{group:rest}"});
            }
            jdbc.batchUpdate("INSERT INTO gs_chunk (document_id, ordinal, passage, embedding, readers) VALUES (?, 0, ?, ?::vector, ?::text[])", rows);
            jdbc.execute("VACUUM ANALYZE gs_chunk");

            for (int q = 0; q < 30; q++) {
                List<Hit> hits = search.search(new Person("sam", Set.of("few")), "question " + q, 30);
                assertThat(hits).hasSize(30);
                for (int i = 1; i < hits.size(); i++) {
                    assertThat(hits.get(i).distance()).as("question %d, position %d", q, i)
                            .isGreaterThanOrEqualTo(hits.get(i - 1).distance());
                }
            }
        }
    }

    private static Object[] row(String id, float[] vector, String readers) {
        return new Object[] {id, literal(vector), readers};
    }

    private static float[] noisy(float[] center, SplittableRandom random, double spread) {
        float[] vector = center.clone();
        for (int i = 0; i < vector.length; i++) {
            vector[i] += (float) (random.nextGaussian() * spread);
        }
        return vector;
    }

    private static String literal(float[] vector) {
        return java.util.Arrays.toString(vector).replace(" ", "");
    }
}
