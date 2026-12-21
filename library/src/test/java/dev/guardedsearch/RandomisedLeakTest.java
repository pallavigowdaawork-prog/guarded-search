package dev.guardedsearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

/**
 * Random index/grant/revoke/delete/search steps against a plain in-memory model of who may see what.
 * Names are shared between users and groups on purpose. Repeat a failure with -Dleak.seed=N.
 */
class RandomisedLeakTest {

    private static final List<String> NAMES = List.of("a", "b", "c", "d", "e");
    private static final List<String> WORDS = List.of("alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf",
            "hotel", "india", "juliet", "kilo", "lima", "mike", "november", "oscar", "papa", "quebec", "romeo");

    /** What the model believes: document id to its passages and its readers. */
    private record Stored(List<String> passages, Set<Reader> readers) {
    }

    @Test
    void searchNeverReturnsWhatTheModelSaysIsHidden() {
        long baseSeed = Long.getLong("leak.seed", System.nanoTime());
        for (int round = 0; round < 3; round++) {
            long seed = baseSeed + round;
            System.out.println("RandomisedLeakTest seed=" + seed + " (repeat with -Dleak.seed=" + seed + ", one round)");
            try (HikariDataSource database = Postgres.newDatabase()) {
                runRound(Postgres.searchOn(database), new Random(seed), seed);
            }
            if (System.getProperty("leak.seed") != null) {
                break;
            }
        }
    }

    private void runRound(GuardedSearch search, Random random, long seed) {
        Map<String, Stored> model = new HashMap<>();
        int searches = 0;
        for (int step = 0; step < 600; step++) {
            String context = "seed=" + seed + " step=" + step;
            String id = "doc" + random.nextInt(25);
            switch (random.nextInt(10)) {
                case 0, 1, 2 -> index(search, model, random, id);
                case 3 -> {
                    Reader reader = randomReader(random);
                    if (model.containsKey(id)) {
                        search.grant(id, reader);
                        model.get(id).readers().add(reader);
                    } else {
                        assertThatThrownBy(() -> search.grant(id, reader)).isInstanceOf(IllegalArgumentException.class);
                    }
                }
                case 4, 5 -> {
                    Reader reader = randomReader(random);
                    if (model.containsKey(id)) {
                        search.revoke(id, reader);
                        model.get(id).readers().remove(reader);
                    } else {
                        assertThatThrownBy(() -> search.revoke(id, reader)).isInstanceOf(IllegalArgumentException.class);
                    }
                }
                case 6 -> {
                    search.delete(id);
                    model.remove(id);
                }
                default -> {
                    checkSearch(search, model, random, context);
                    searches++;
                }
            }
        }
        assertThat(searches).as("the run should have searched a lot").isGreaterThan(100);
    }

    private void index(GuardedSearch search, Map<String, Stored> model, Random random, String id) {
        String text = randomText(random, 1 + random.nextInt(4));
        Set<Reader> readers = new HashSet<>();
        for (int i = random.nextInt(4); i > 0; i--) {
            readers.add(randomReader(random));
        }
        search.index(new Document(id, text), readers);
        model.put(id, new Stored(Chunker.split(text), readers));
    }

    private void checkSearch(GuardedSearch search, Map<String, Stored> model, Random random, String context) {
        Person person = new Person(NAMES.get(random.nextInt(NAMES.size())), randomGroups(random));
        String query = randomText(random, 1);
        int limit = 1 + random.nextInt(12);
        List<Reader> identities = person.readers();

        Map<String, Double> readable = new HashMap<>();
        model.forEach((id, stored) -> {
            if (stored.readers().stream().anyMatch(identities::contains)) {
                stored.passages().forEach(passage -> readable.put(id + "|" + passage, FakeEmbeddings.distance(query, passage)));
            }
        });

        List<Hit> hits = search.search(person, query, limit);

        assertThat(hits).as("%s: hits for %s", context, person).hasSize(Math.min(limit, readable.size()));
        for (Hit hit : hits) {
            Double expected = readable.get(hit.documentId() + "|" + hit.passage());
            assertThat(expected).as("%s: %s is hidden from %s", context, hit.documentId(), person).isNotNull();
            assertThat(hit.distance()).as(context).isCloseTo(expected, org.assertj.core.data.Offset.offset(1e-4));
        }
        for (int i = 1; i < hits.size(); i++) {
            assertThat(hits.get(i).distance()).as(context + " ordering").isGreaterThanOrEqualTo(hits.get(i - 1).distance() - 1e-6);
        }
    }

    private static Reader randomReader(Random random) {
        String name = NAMES.get(random.nextInt(NAMES.size()));
        return random.nextBoolean() ? Reader.user(name) : Reader.group(name);
    }

    private static Set<String> randomGroups(Random random) {
        Set<String> groups = new HashSet<>();
        for (int i = random.nextInt(3); i > 0; i--) {
            groups.add(NAMES.get(random.nextInt(NAMES.size())));
        }
        return groups;
    }

    private static String randomText(Random random, int paragraphs) {
        List<String> parts = new ArrayList<>();
        for (int p = 0; p < paragraphs; p++) {
            StringBuilder paragraph = new StringBuilder();
            for (int w = 3 + random.nextInt(60); w > 0; w--) {
                paragraph.append(WORDS.get(random.nextInt(WORDS.size()))).append(' ');
            }
            parts.add(paragraph.toString().strip() + " " + random.nextInt(1_000_000));
        }
        return String.join("\n\n", parts);
    }
}
