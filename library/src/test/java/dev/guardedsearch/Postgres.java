package dev.guardedsearch;

import java.util.concurrent.atomic.AtomicInteger;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** One real Postgres with pgvector for the whole test run; every test gets its own empty database. */
final class Postgres {

    static final String IMAGE = "pgvector/pgvector:1.0.0-pg18";
    private static final PostgreSQLContainer CONTAINER =
            new PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"));
    private static final AtomicInteger DATABASES = new AtomicInteger();

    static {
        CONTAINER.start();
    }

    private Postgres() {
    }

    static HikariDataSource newDatabase() {
        return newDatabase(null);
    }

    static HikariDataSource newDatabase(String connectionInitSql) {
        String name = "test_" + DATABASES.incrementAndGet();
        try (HikariDataSource admin = pool(CONTAINER.getJdbcUrl(), 1)) {
            new JdbcTemplate(admin).execute("CREATE DATABASE " + name);
        }
        HikariDataSource database = pool(CONTAINER.getJdbcUrl().replace("/" + CONTAINER.getDatabaseName(), "/" + name), 16);
        database.setConnectionInitSql(connectionInitSql);
        return database;
    }

    static GuardedSearch searchOn(HikariDataSource database) {
        return searchOn(database, new FakeEmbeddings());
    }

    static GuardedSearch searchOn(HikariDataSource database, org.springframework.ai.embedding.EmbeddingModel model) {
        return new GuardedSearch(model, new JdbcTemplate(database), new DataSourceTransactionManager(database));
    }

    private static HikariDataSource pool(String url, int size) {
        HikariDataSource pool = new HikariDataSource();
        pool.setJdbcUrl(url);
        pool.setUsername(CONTAINER.getUsername());
        pool.setPassword(CONTAINER.getPassword());
        pool.setMaximumPoolSize(size);
        return pool;
    }
}
