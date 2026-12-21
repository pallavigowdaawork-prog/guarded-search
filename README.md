# guarded-search

An AI assistant that searches company documents must not answer from a page the person asking cannot open. Searching everything and filtering afterwards is the usual shortcut, and it comes back short when the nearest passages are hidden ones. guarded-search is a small Spring Boot library that puts the permission check inside the vector search: search never returns a document, or a count of documents, that the person may not read.

![The demo's compare view. Three shelves of the same 15 wiki pages, for Asha, Bilal and Chitra, asking about raises. Pages a person may not read show only their page edges; Bilal and Chitra each have two different books pulled forward as answers, and Asha has none.](docs/compare.jpg)

## Run

Needs Java 21 and Docker.

```
sh mvnw test            # Testcontainers starts pgvector itself
docker compose up       # demo at http://localhost:8103, Postgres on 5433; both reachable from this machine only
docker compose down -v
```

The first `docker compose up` builds the jar and downloads the local embedding model (all-MiniLM-L6-v2, about 90 MB, from huggingface.co) and PyTorch's native library (from publish.djl.ai) into a volume. Allow a few minutes; later starts take seconds.

The demo is one page, "the shelf": 15 invented wiki pages stand as books, coloured by the group that may read them. It opens on all three people asking the same question, one shelf each: the pages a person may not read show only their page edges, and the books that answer come forward, numbered in order. Choose Asha, Bilal or Chitra for the passages, each with the reason it is readable. A match further than cosine distance 0.75 is listed as weak, not as an answer; that cut is the demo's own, tuned by eye on these pages, and the library returns everything up to the limit. The choice and the question are in the URL. Turned books come from a demo-only endpoint (`/api/demo/shelf`) that reads every page's permissions; search results never include or mention a page the person cannot read. The line about what a search that filters afterwards would have lost is also computed from hidden pages, so it is demo-only too.

## Use in an application

Java 21, Spring Boot 4.2.0, Spring AI 2.1.0, Postgres 18 with pgvector 1.0.0 (image `pgvector/pgvector:1.0.0-pg18`).

Not published anywhere yet. Install it into your local Maven repository, then depend on it:

```
sh mvnw -pl library -am install -DskipTests
```

```xml
<dependency>
  <groupId>dev.guardedsearch</groupId>
  <artifactId>guarded-search</artifactId>
  <version>0.1.0</version>
</dependency>
```

```java
search.index(new Document("salary-bands", text), List.of(Reader.group("hr"), Reader.user("asha")));
search.grant("salary-bands", Reader.group("finance"));
search.revoke("salary-bands", Reader.user("asha"));
List<Hit> hits = search.search(new Person("bilal", Set.of("finance", "all-staff")), "raises", 5);
search.delete("salary-bands");
```

A reader is a user or a group; a user and a group with the same name are different readers. The caller passes the person together with their current groups; looking up membership is the application's job. `GuardedSearch` is auto-configured from the application's `DataSource` and any Spring AI `EmbeddingModel`, and creates its table and indexes on start (`CREATE EXTENSION vector` must be allowed).

## How it works

- Documents are split into passages (blank-line paragraphs, at most 800 characters) and each is embedded. One table, `gs_chunk`, holds the passage, its vector and the keys of everyone who may read its document.
- Every SQL statement is in `library/.../ChunkStore.java`. The permission check is the `WHERE readers && ?` of the one search query: unreadable rows are never returned, and nothing is filtered afterwards. The vector index still visits hidden rows on its walk and drops them; that costs time, not correctness. Hits carry only the document id, the passage and the cosine distance.
- Grant, revoke, delete and re-index are plain SQL under one advisory lock per document, so they cannot interleave. Once they commit, the next search sees them. No queue, no cache.
- A vector index plus a strict filter can come back short, so search runs with pgvector's iterative scan on and no scan limit. If it still returns fewer than `limit` rows, it asks again in the same transaction without the index (exact, slower), so the count is right, then puts that setting back.
- Results are passages, not documents: one document can appear more than once. Ranking by the index is approximate; the exact retry is only used when the index came back short.

## Things a caller should know

- A re-index that is still embedding when a revoke commits puts the old reader list back, because `index` carries its own list of readers. Serialise `index` with permission changes for the same document, or call `revoke` again afterwards.
- Search joins a transaction the caller already has. In a REPEATABLE READ transaction it sees that transaction's snapshot, so it will not see later revokes. Its pgvector scan settings and `plan_cache_mode` (and the per-document locks of index, grant, revoke and delete) last until the caller's transaction ends.
- To change several documents inside one transaction, take them in a fixed order (by id, say). Two transactions taking the same documents in opposite orders deadlock, and Postgres aborts one of them.
- Response time can depend on passages the searcher may not read. With 500 to 2,000 identical hidden passages near the question, a search took a median of 8.4 to 10.8 ms, against 4.0 ms without them; a second setup showed no difference.
- Names are compared exactly: no trimming, case folding or Unicode normalisation. NUL characters and unpaired surrogates are rejected, because Postgres would store the latter as `?` and different names would collide.
- `grant` and `revoke` on an unknown document throw `no such document`, so they tell an administrator whether a document exists. Do not expose them to searchers.
- Bad input throws `IllegalArgumentException`: blank names, a blank query, `limit < 1`, text with no content.
- Above 2,000 embedding dimensions the library does not start: pgvector cannot build an HNSW index that wide.
- With no scan limit, someone who can read very little can make a search walk the whole index before the exact retry.
- Deleting or revoking is immediate, but a search already running when it commits may still return the document: it started first.
- The embedding model is a trusted component: queries are sent to it.
- Postgres 18 rejects the legacy zone name `Asia/Calcutta`, which some JVMs report as their default. The test build and the demo image force `-Duser.timezone=UTC`; an application on such a JVM needs the same.

## Tests

They use a deterministic fake `EmbeddingModel` and a real Postgres; Docker is needed, and the image on first use.

- `RandomisedLeakTest`: random indexes, grants, revokes, deletes and searches against an in-memory model of who may see what. It prints its seeds; repeat one with `sh mvnw test -Dleak.seed=N`.
- `ConcurrentRevokeTest`, `ConcurrentChangesTest`: searches racing a revoke or delete; grant, revoke, delete and re-index racing on one document; two instances starting together.
- `FewReadableOfManyTest`, `RecallTest`: 5 readable of 4000, 400 identical hidden passages next to the question, 21,000 hidden passages in front of 5 readable, ordering, many searches on one connection.
- `SessionSettingsTest`: Postgres keeps planning the search for its actual readers after repeated calls; `enable_indexscan` is put back after the exact retry.
- `OddInputsTest`: same-name user and group, near-miss names (`hr`, `HR`, ` hr`), empty groups, punctuation and SQL in names, limits of zero or less, unpaired surrogates, error text.
