package dev.guardedsearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import java.util.Set;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OddInputsTest {

    private static final String SECRET = "salary bands for next year";

    private HikariDataSource database;
    private GuardedSearch search;

    @BeforeEach
    void start() {
        database = Postgres.newDatabase();
        search = Postgres.searchOn(database);
    }

    @AfterEach
    void stop() {
        database.close();
    }

    @Test
    void aUserAndAGroupWithTheSameNameAreDifferentReaders() {
        search.index(new Document("for-group", SECRET), List.of(Reader.group("sam")));
        search.index(new Document("for-user", SECRET + " 2"), List.of(Reader.user("sam")));

        assertThat(ids(new Person("sam", Set.of()))).containsExactly("for-user");
        assertThat(ids(new Person("someone", Set.of("sam")))).containsExactly("for-group");
        assertThat(ids(new Person("sam", Set.of("sam")))).containsExactlyInAnyOrder("for-user", "for-group");
    }

    @Test
    void noGroupsAndNoReadersMeanNothingIsReadable() {
        search.index(new Document("nobody", SECRET), List.of());
        search.index(new Document("someone", SECRET + " 2"), List.of(Reader.group("hr")));

        assertThat(ids(new Person("sam", Set.of()))).isEmpty();
        assertThat(ids(new Person("sam", Set.of("hr")))).containsExactly("someone");
    }

    @Test
    void namesWithSqlAndArrayPunctuationAreMatchedExactly() {
        List<String> awkward = List.of("a,b", "x}", "{y", "\"quoted\"", "back\\slash", "it's", "'; DROP TABLE gs_chunk; --", "%", "_", "NULL", " padded ");
        for (int i = 0; i < awkward.size(); i++) {
            search.index(new Document("doc" + i, SECRET + " " + i), List.of(Reader.group(awkward.get(i))));
        }
        search.index(new Document("plain", SECRET), List.of(Reader.group("a")));

        for (int i = 0; i < awkward.size(); i++) {
            assertThat(ids(new Person("sam", Set.of(awkward.get(i))))).containsExactly("doc" + i);
        }
        assertThat(ids(new Person("sam", Set.of("a", "b")))).containsExactly("plain");
        assertThat(ids(new Person("%", Set.of()))).isEmpty();
    }

    @Test
    void anUnreadableDocumentIsInvisibleEvenToAnExactQueryForIt() {
        search.index(new Document("hr-only", SECRET), List.of(Reader.group("hr")));
        search.index(new Document("public", "lunch menu"), List.of(Reader.group("all")));

        List<Hit> others = search.search(new Person("sam", Set.of("all")), SECRET, 10);
        assertThat(others).extracting(Hit::documentId).containsExactly("public");
        assertThat(search.search(new Person("sam", Set.of()), SECRET, 10)).isEmpty();
    }

    @Test
    void whatSomeoneSeesDoesNotChangeWhenDocumentsTheyCannotReadComeAndGo() {
        Person sam = new Person("sam", Set.of("all"));
        search.index(new Document("public", "lunch menu"), List.of(Reader.group("all")));
        List<Hit> before = search.search(sam, SECRET, 10);

        search.index(new Document("hidden", SECRET), List.of(Reader.group("hr")));
        search.index(new Document("hidden2", "lunch menu for the board"), List.of(Reader.user("boss")));

        assertThat(search.search(sam, SECRET, 10)).isEqualTo(before);
        assertThat(search.search(sam, SECRET, 1)).isEqualTo(before);
    }

    @Test
    void revokeDeleteAndGrantTakeEffectImmediately() {
        Person sam = new Person("sam", Set.of("hr"));
        search.index(new Document("d", SECRET), List.of(Reader.group("hr")));
        assertThat(ids(sam)).containsExactly("d");

        search.revoke("d", Reader.group("hr"));
        search.revoke("d", Reader.group("hr"));
        assertThat(ids(sam)).isEmpty();

        search.grant("d", Reader.user("sam"));
        search.grant("d", Reader.user("sam"));
        assertThat(ids(sam)).containsExactly("d");

        search.delete("d");
        search.delete("d");
        assertThat(ids(sam)).isEmpty();
    }

    @Test
    void indexingAgainReplacesTheTextAndTheReaders() {
        search.index(new Document("d", SECRET), List.of(Reader.group("hr")));
        search.index(new Document("d", "something else entirely"), List.of(Reader.group("it")));

        assertThat(search.search(new Person("sam", Set.of("hr")), SECRET, 10)).isEmpty();
        assertThat(search.search(new Person("sam", Set.of("it")), SECRET, 10)).extracting(Hit::passage)
                .containsExactly("something else entirely");
    }

    @Test
    void aLimitBelowOneIsRejectedWithoutTouchingTheDatabase() {
        search.index(new Document("d", SECRET), List.of(Reader.group("hr")));
        Person sam = new Person("sam", Set.of("hr"));

        for (int limit : new int[] {0, -1, Integer.MIN_VALUE}) {
            assertThatThrownBy(() -> search.search(sam, SECRET, limit))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("limit must be at least 1")
                    .hasMessageNotContaining("salary");
        }
        assertThat(search.search(sam, SECRET, Integer.MAX_VALUE)).hasSize(1);
    }

    @Test
    void badInputIsRejectedWithMessagesThatNameOnlyTheInput() {
        assertThatThrownBy(() -> new Person("", Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("  ", Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person(null, Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("sam", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("sam", Set.of(""))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Reader.group(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Reader.user("a\0b")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Reader(null, "x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Document("", "text")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Document("id", " \n ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> search.search(null, "q", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> search.search(new Person("sam", Set.of()), " ", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> search.index(new Document("d", "t"), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> search.index(new Document("d", "t"), java.util.Arrays.asList(Reader.user("a"), null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> search.grant("d", null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void grantingOrRevokingOnAnUnknownDocumentFailsAndNamesOnlyTheCallersId() {
        search.index(new Document("exists", SECRET), List.of());

        assertThatThrownBy(() -> search.grant("missing", Reader.user("sam")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("no such document: missing");
        assertThatThrownBy(() -> search.revoke("missing", Reader.user("sam")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("no such document: missing");
    }

    @Test
    void namesThatDifferOnlyInCaseSpacingOrUnicodeFormAreDifferentReaders() {
        List<String> near = List.of("hr", "HR", "Hr", " hr", "hr ", "hr\t", "caf\u00e9", "cafe\u0301", "\uff48\uff52");
        for (int i = 0; i < near.size(); i++) {
            search.index(new Document("doc" + i, SECRET + " " + i), List.of(Reader.group(near.get(i))));
            search.index(new Document("user-doc" + i, SECRET + " " + i), List.of(Reader.user(near.get(i))));
        }
        for (int i = 0; i < near.size(); i++) {
            assertThat(ids(new Person("nobody", Set.of(near.get(i))))).containsExactly("doc" + i);
            assertThat(ids(new Person(near.get(i), Set.of()))).containsExactly("user-doc" + i);
        }
        search.revoke("doc0", Reader.group("HR"));
        assertThat(ids(new Person("nobody", Set.of("hr")))).containsExactly("doc0");
    }

    @Test
    void unpairedSurrogatesAreRejectedEverywhereBecausePostgresWouldStoreThemAsQuestionMarks() {
        String broken = "bad\ud800name";
        assertThatThrownBy(() -> Reader.user(broken)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Reader.group(broken)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person("sam", Set.of(broken))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Person(broken, Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Document(broken, "text")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Document("id", "text " + broken)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> search.delete(broken)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> search.grant(broken, Reader.user("sam"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(Reader.user("smile \ud83d\ude00").name()).isEqualTo("smile \ud83d\ude00");
    }

    @Test
    void textWithNothingToIndexIsRejectedAndTheOldVersionIsKept() {
        search.index(new Document("d", SECRET), List.of(Reader.group("hr")));

        assertThatThrownBy(() -> search.index(new Document("d", "\u0085\u0085"), List.of(Reader.group("hr"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no content");

        assertThat(ids(new Person("sam", Set.of("hr")))).containsExactly("d");
    }

    @Test
    void aFailedInsertNamesThePassageButNeverQuotesItAnywhereInTheStackTrace() {
        String confidential = "CONFIDENTIAL merger terms";
        GuardedSearch wrongSize = Postgres.searchOn(database, new ClusteredEmbeddings(16, 2));

        Throwable failure = catchThrowable(() -> wrongSize.index(new Document("d", confidential), List.of(Reader.user("sam"))));

        assertThat(failure).isInstanceOf(IllegalStateException.class).hasMessageContaining("expected 8 dimensions");
        java.io.StringWriter trace = new java.io.StringWriter();
        failure.printStackTrace(new java.io.PrintWriter(trace));
        assertThat(trace.toString()).doesNotContain("CONFIDENTIAL").doesNotContain("merger");
        assertThat(ids(new Person("sam", Set.of()))).isEmpty();
    }

    private List<String> ids(Person person) {
        return search.search(person, SECRET, 10).stream().map(Hit::documentId).distinct().toList();
    }
}
