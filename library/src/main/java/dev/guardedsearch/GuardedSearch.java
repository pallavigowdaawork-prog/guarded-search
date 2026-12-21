package dev.guardedsearch;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Vector search over documents where a person only ever sees what they are allowed to read. */
public class GuardedSearch {

    private final EmbeddingModel embeddings;
    final ChunkStore store;

    public GuardedSearch(EmbeddingModel embeddings, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.embeddings = embeddings;
        this.store = new ChunkStore(jdbc, new TransactionTemplate(transactions), embeddings.dimensions());
    }

    /** Adds the document, or replaces it and its readers if the id is already indexed. */
    public void index(Document document, Collection<Reader> readers) {
        if (document == null || readers == null || readers.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("document and readers are required, and no reader may be null");
        }
        List<String> passages = Chunker.split(document.text());
        if (passages.isEmpty()) {
            throw new IllegalArgumentException("document text has no content to index");
        }
        List<float[]> vectors = embeddings.embed(passages);
        if (vectors.size() != passages.size()) {
            throw new IllegalStateException("embedding model returned " + vectors.size() + " vectors for "
                    + passages.size() + " passages");
        }
        store.replace(document.id(), passages, vectors, Set.copyOf(readers));
    }

    public void delete(String documentId) {
        Reader.requireName(documentId, "document id");
        store.delete(documentId);
    }

    public void grant(String documentId, Reader reader) {
        Reader.requireName(documentId, "document id");
        store.grant(documentId, requireReader(reader));
    }

    public void revoke(String documentId, Reader reader) {
        Reader.requireName(documentId, "document id");
        store.revoke(documentId, requireReader(reader));
    }

    /** The {@code limit} closest passages among those the person may read, closest first. */
    public List<Hit> search(Person person, String query, int limit) {
        if (person == null) {
            throw new IllegalArgumentException("person is required");
        }
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query must not be blank");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be at least 1, was " + limit);
        }
        return store.search(embeddings.embed(query), person.readers(), limit);
    }

    private static Reader requireReader(Reader reader) {
        if (reader == null) {
            throw new IllegalArgumentException("reader is required");
        }
        return reader;
    }
}
