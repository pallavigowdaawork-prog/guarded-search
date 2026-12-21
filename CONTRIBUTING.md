# Contributing

Issues and pull requests are welcome. For anything larger than a fix, open an issue first.

## Set up

Needs Java 21 and Docker (the tests start Postgres themselves).

```
./mvnw verify
```

## Rules for this project

- The permission check stays inside the search query. Nothing is filtered afterwards.
- Anything that touches `ChunkStore.java` must pass `RandomisedLeakTest`; quote the seed if it fails.
- A search result or error message may never include or count a document the person cannot read. Response time can still depend on hidden passages; the README says so.

## Pull requests

Branch from `main`, keep one change per pull request, and say how you checked it. `main` takes changes only through pull requests with a green `ci` check.
