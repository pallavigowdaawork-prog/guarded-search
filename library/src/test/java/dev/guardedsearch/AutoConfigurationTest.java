package dev.guardedsearch;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class AutoConfigurationTest {

    @Test
    void anApplicationWithAnEmbeddingModelAndADataSourceGetsAWorkingGuardedSearch() {
        try (HikariDataSource database = Postgres.newDatabase()) {
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class,
                            JdbcTemplateAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
                            GuardedSearchAutoConfiguration.class))
                    .withUserConfiguration(Application.class)
                    .withBean(javax.sql.DataSource.class, () -> database)
                    .run(context -> {
                        GuardedSearch search = context.getBean(GuardedSearch.class);
                        search.index(new Document("d", "hello"), List.of(Reader.user("sam")));
                        assertThat(search.search(new Person("sam", Set.of()), "hello", 3)).hasSize(1);
                    });
        }
    }

    @Configuration
    static class Application {
        @Bean
        EmbeddingModel embeddings() {
            return new FakeEmbeddings();
        }
    }
}
