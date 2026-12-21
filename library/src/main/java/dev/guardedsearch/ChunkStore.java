package dev.guardedsearch;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Every SQL statement of the library, and the only place permissions are enforced.
 *
 * <p>Each chunk row carries the keys of everyone allowed to read its document ({@link Reader#key()}).
 * The search below requires an overlap between those keys and the searcher's keys in its WHERE clause,
 * so an unreadable row is never returned and never takes one of the {@code limit} places. The index walk
 * still visits such rows before dropping them, so the time a search takes can depend on them. Grant,
 * revoke, delete and replace are plain UPDATE/DELETE/INSERT statements, each under the same per-document
 * advisory lock so they cannot interleave: once they commit, the next statement sees them.
 */
final class ChunkStore {

    static final String SEARCH = """
            SELECT document_id, passage, embedding <=> ?::vector AS distance
            FROM gs_chunk
            WHERE readers && ?
            ORDER BY embedding <=> ?::vector
            LIMIT ?
            """;
    private static final String GRANT = """
            UPDATE gs_chunk SET readers = ARRAY(SELECT DISTINCT r FROM unnest(readers || ?::text) AS r)
            WHERE document_id = ?
            """;
    private static final String REVOKE = "UPDATE gs_chunk SET readers = array_remove(readers, ?) WHERE document_id = ?";
    private static final String DELETE = "DELETE FROM gs_chunk WHERE document_id = ?";
    private static final String LOCK = "SELECT pg_advisory_xact_lock(hashtext(?))";
    private static final String INSERT =
            "INSERT INTO gs_chunk (document_id, ordinal, passage, embedding, readers) VALUES (?, ?, ?, ?::vector, ?)";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    /** How many searches needed the exact second pass; the index walk alone should almost never fall short. */
    final LongAdder exactRetries = new LongAdder();

    ChunkStore(JdbcTemplate jdbc, TransactionTemplate transaction, int dimensions) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        transaction.executeWithoutResult(status -> {
            lock("guarded-search schema");
            jdbc.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS gs_chunk (
                        document_id text NOT NULL,
                        ordinal int NOT NULL,
                        passage text NOT NULL,
                        embedding vector(%d) NOT NULL,
                        readers text[] NOT NULL,
                        PRIMARY KEY (document_id, ordinal))""".formatted(dimensions));
            jdbc.execute("CREATE INDEX IF NOT EXISTS gs_chunk_readers ON gs_chunk USING gin (readers)");
            jdbc.execute("CREATE INDEX IF NOT EXISTS gs_chunk_embedding ON gs_chunk USING hnsw (embedding vector_cosine_ops)");
        });
    }

    void replace(String documentId, List<String> passages, List<float[]> vectors, Collection<Reader> readers) {
        String[] keys = keys(readers);
        transaction.executeWithoutResult(status -> {
            lock(documentId);
            jdbc.update(DELETE, documentId);
            for (int i = 0; i < passages.size(); i++) {
                insert(documentId, i, passages.get(i), literal(vectors.get(i)), keys);
            }
        });
    }

    void delete(String documentId) {
        change(DELETE, documentId, documentId);
    }

    void grant(String documentId, Reader reader) {
        requireDocument(change(GRANT, documentId, reader.key(), documentId), documentId);
    }

    void revoke(String documentId, Reader reader) {
        requireDocument(change(REVOKE, documentId, reader.key(), documentId), documentId);
    }

    List<Hit> search(float[] query, List<Reader> searcher, int limit) {
        String vector = literal(query);
        String[] keys = keys(searcher);
        return transaction.execute(status -> {
            // SET LOCAL only lasts for this transaction. Without iterative scans the index stops after ef_search
            // candidates, and a strict filter then leaves too few rows. The scan limits are raised so the walk does
            // not stop early, and custom plans keep Postgres from switching to a slow generic plan after a few calls.
            jdbc.query("SELECT set_config('hnsw.iterative_scan', 'strict_order', true),"
                    + " set_config('hnsw.max_scan_tuples', '2147483647', true),"
                    + " set_config('hnsw.scan_mem_multiplier', '1000', true),"
                    + " set_config('plan_cache_mode', 'force_custom_plan', true)", rs -> { });
            List<Hit> hits = run(vector, keys, limit);
            if (hits.size() < limit) {
                // The index walk can still miss readable rows (it visits hidden ones and drops them, and many
                // near-identical hidden rows can crowd the graph). Ask again without the index: slower, exact.
                exactRetries.increment();
                String before = jdbc.queryForObject("SELECT current_setting('enable_indexscan')", String.class);
                setIndexScan("off");
                hits = run(vector, keys, limit);
                // The transaction may be the caller's, so their later queries need the index back. Not in a finally
                // block: a failed query aborts the transaction (which undoes the setting), and a second statement
                // would only replace the real error with "transaction is aborted".
                setIndexScan(before);
            }
            return hits;
        });
    }

    private List<Hit> run(String vector, String[] keys, int limit) {
        return jdbc.query(con -> prepare(con.prepareStatement(SEARCH), vector, keys, limit),
                (rs, i) -> new Hit(rs.getString(1), rs.getString(2), rs.getDouble(3)));
    }

    private void setIndexScan(String value) {
        jdbc.query("SELECT set_config('enable_indexscan', ?, true)", rs -> { }, value);
    }

    private void lock(String key) {
        jdbc.query(LOCK, rs -> { }, key);
    }

    private int change(String sql, String documentId, Object... arguments) {
        return transaction.execute(status -> {
            lock(documentId);
            return jdbc.update(sql, arguments);
        });
    }

    /** One statement per passage, and a message without the server's detail lines: those can quote the row. */
    private void insert(String documentId, int ordinal, String passage, String vector, String[] keys) {
        try {
            jdbc.update(INSERT, ps -> {
                ps.setString(1, documentId);
                ps.setInt(2, ordinal);
                ps.setString(3, passage);
                ps.setString(4, vector);
                ps.setArray(5, textArray(ps, keys));
            });
        } catch (DataAccessException e) {
            String reason = String.valueOf(e.getMostSpecificCause().getMessage()).lines().findFirst().orElse("");
            throw new IllegalStateException("could not store passage " + ordinal + " of document " + documentId + ": " + reason);
        }
    }

    private static PreparedStatement prepare(PreparedStatement ps, String vector, String[] keys, int limit)
            throws SQLException {
        ps.setString(1, vector);
        ps.setArray(2, textArray(ps, keys));
        ps.setString(3, vector);
        ps.setInt(4, limit);
        return ps;
    }

    private static Array textArray(PreparedStatement ps, String[] keys) throws SQLException {
        return ps.getConnection().createArrayOf("text", keys);
    }

    private static String[] keys(Collection<Reader> readers) {
        return readers.stream().map(Reader::key).distinct().toArray(String[]::new);
    }

    private static String literal(float[] vector) {
        StringBuilder text = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            text.append(i == 0 ? "" : ",").append(vector[i]);
        }
        return text.append(']').toString();
    }

    private static void requireDocument(int chunksChanged, String documentId) {
        if (chunksChanged == 0) {
            throw new IllegalArgumentException("no such document: " + documentId);
        }
    }
}
