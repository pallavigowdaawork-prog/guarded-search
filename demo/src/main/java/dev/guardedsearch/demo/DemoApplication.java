package dev.guardedsearch.demo;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.guardedsearch.GuardedSearch;
import dev.guardedsearch.Hit;
import dev.guardedsearch.Person;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@SpringBootApplication
public class DemoApplication {

    public static void main(String[] args) {
        SpringApplication.run(DemoApplication.class, args);
    }

    /** One book on the demo shelf. Drawing turned-away books needs the real ACLs, which only this demo reads. */
    record Book(String id, String title, String group, String sharedWith, boolean readable) {
    }

    record Shown(String documentId, String title, String group, String passage, double distance, String reason) {
    }

    record Answer(List<Shown> hits, int filteredAfterwards) {
    }

    @RestController
    static class Api {
        private final GuardedSearch search;
        private final EmbeddingModel embeddings;
        private final JdbcTemplate jdbc;
        private final Wiki wiki;

        Api(GuardedSearch search, EmbeddingModel embeddings, JdbcTemplate jdbc, Wiki wiki) {
            this.search = search;
            this.embeddings = embeddings;
            this.jdbc = jdbc;
            this.wiki = wiki;
        }

        /** The README the page links to. As a plain static file it would download instead of opening. */
        @GetMapping("/README.md")
        ResponseEntity<Resource> readme() {
            return ResponseEntity.ok().contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                    .body(new ClassPathResource("static/README.md"));
        }

        @GetMapping("/api/people")
        Map<String, Person> people() {
            return Wiki.PEOPLE;
        }

        /** Demo only. Search results never include or mention an unreadable page; this endpoint reads the ACLs itself. */
        @GetMapping("/api/demo/shelf")
        List<Book> shelf(@RequestParam String as) {
            Person person = person(as);
            return wiki.pages().stream().map(page -> new Book(page.document().id(), page.title(),
                    page.group(),
                    page.reader().kind() == dev.guardedsearch.Reader.Kind.USER ? "only " + page.reader().name() : page.reader().name(),
                    page.readableBy(person))).toList();
        }

        @GetMapping("/api/search")
        Answer search(@RequestParam String as, @RequestParam String q, @RequestParam(defaultValue = "5") int limit) {
            Person person = person(as);
            Map<String, Wiki.Page> pages = wiki.pages().stream().collect(Collectors.toMap(page -> page.document().id(), page -> page));
            List<Shown> hits = search.search(person, q, limit).stream().map(hit -> shown(hit, pages.get(hit.documentId()), person)).toList();
            return new Answer(hits, filteringAfterwards(person, q, limit));
        }

        private static Shown shown(Hit hit, Wiki.Page page, Person person) {
            return new Shown(hit.documentId(), page.title(), page.group(), hit.passage(), hit.distance(), page.reason(person));
        }

        private static Person person(String name) {
            Person person = Wiki.PEOPLE.get(name);
            if (person == null) {
                throw new IllegalArgumentException("unknown person: " + name + ". Choose one of " + Set.copyOf(Wiki.PEOPLE.keySet()));
            }
            return person;
        }

        /**
         * Demo only, and itself a leak: the naive way (take the nearest passages of everything, then drop what the
         * person may not read) is run here so the page can show how much it loses. A real application must not
         * expose this number, because it reveals that hidden documents match the query.
         */
        private int filteringAfterwards(Person person, String query, int limit) {
            String vector = Arrays.toString(embeddings.embed(query)).replace(" ", "");
            List<String> nearest = jdbc.queryForList(
                    "SELECT document_id FROM gs_chunk ORDER BY embedding <=> ?::vector LIMIT ?", String.class, vector, limit);
            Set<String> readable = wiki.pages().stream().filter(page -> page.readableBy(person))
                    .map(page -> page.document().id()).collect(Collectors.toSet());
            return (int) nearest.stream().filter(readable::contains).count();
        }
    }

    @RestControllerAdvice
    static class Errors {
        @ExceptionHandler(IllegalArgumentException.class)
        @ResponseStatus(HttpStatus.BAD_REQUEST)
        Map<String, String> badRequest(IllegalArgumentException e) {
            return Map.of("error", e.getMessage());
        }
    }
}
