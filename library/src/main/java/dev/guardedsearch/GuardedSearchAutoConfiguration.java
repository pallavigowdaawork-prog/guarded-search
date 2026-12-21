package dev.guardedsearch;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@AutoConfiguration(after = {JdbcTemplateAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class})
public class GuardedSearchAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    GuardedSearch guardedSearch(EmbeddingModel embeddings, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new GuardedSearch(embeddings, jdbc, transactions);
    }
}
