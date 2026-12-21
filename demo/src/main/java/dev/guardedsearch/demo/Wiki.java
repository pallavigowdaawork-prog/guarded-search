package dev.guardedsearch.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.guardedsearch.Document;
import dev.guardedsearch.GuardedSearch;
import dev.guardedsearch.Person;
import dev.guardedsearch.Reader;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The invented company: who is in which group (the application's job, not the library's) and which wiki
 * pages each group or person may read. Pages are indexed again on every start.
 */
@Component
class Wiki implements ApplicationRunner {

    record Page(Document document, Reader reader, String title) {

        boolean readableBy(Person person) {
            return reader.kind() == Reader.Kind.USER ? reader.name().equals(person.user()) : person.groups().contains(reader.name());
        }

        String group() {
            return reader.kind() == Reader.Kind.USER ? "personal" : reader.name();
        }

        /** Why this person may read the page, in words. */
        String reason(Person person) {
            if (!readableBy(person)) {
                return "not shared with " + person.user();
            }
            return reader.kind() == Reader.Kind.USER ? "shared with you personally" : "shared with " + reader.name();
        }
    }

    static final Map<String, Person> PEOPLE = new LinkedHashMap<>();

    static {
        PEOPLE.put("asha", new Person("asha", Set.of("all-staff", "engineering")));
        PEOPLE.put("bilal", new Person("bilal", Set.of("all-staff", "finance")));
        PEOPLE.put("chitra", new Person("chitra", Set.of("all-staff", "hr")));
    }

    private final GuardedSearch search;
    private final JdbcTemplate jdbc;
    private final List<Page> pages = load();

    Wiki(GuardedSearch search, JdbcTemplate jdbc) {
        this.search = search;
        this.jdbc = jdbc;
    }

    /** Pages removed from wiki.txt since the last start are deleted, so the database matches the file. */
    @Override
    public void run(ApplicationArguments args) {
        Set<String> current = pages.stream().map(page -> page.document().id()).collect(Collectors.toSet());
        jdbc.queryForList("SELECT DISTINCT document_id FROM gs_chunk", String.class).stream()
                .filter(id -> !current.contains(id)).forEach(search::delete);
        pages.forEach(page -> search.index(page.document(), List.of(page.reader())));
    }

    List<Page> pages() {
        return pages;
    }

    private static List<Page> load() {
        try (var in = new ClassPathResource("wiki.txt").getInputStream()) {
            String text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            return java.util.Arrays.stream(text.split("\\R===\\R")).map(Wiki::parse).toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read wiki.txt", e);
        }
    }

    private static Page parse(String block) {
        String[] header = block.strip().split("\\R", 2)[0].split("\\|");
        String body = block.strip().split("\\R", 2)[1];
        String title = body.lines().findFirst().orElse("").replaceFirst("^#\\s*", "");
        String[] reader = header[1].strip().split(":", 2);
        Reader who = reader[0].equals("user") ? Reader.user(reader[1]) : Reader.group(reader[1]);
        return new Page(new Document(header[0].strip(), body), who, title);
    }
}
