package dev.guardedsearch;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ChunkerTest {

    @Test
    void shortParagraphsArePackedTogetherAndLongOnesAreSliced() {
        assertThat(Chunker.split("one\n\ntwo\n\n\nthree")).containsExactly("one\n\ntwo\n\nthree");

        String long1 = "x".repeat(Chunker.MAX_CHARS * 2 + 5);
        assertThat(Chunker.split("intro\n\n" + long1)).allSatisfy(c -> assertThat(c.length()).isLessThanOrEqualTo(Chunker.MAX_CHARS))
                .hasSizeGreaterThanOrEqualTo(3);
    }

    @Test
    void nothingIsLostAndNoPassageIsBlank() {
        String text = "alpha beta\n\n   \n\n" + " ".repeat(2000) + "\n\ngamma";
        assertThat(Chunker.split(text)).allSatisfy(c -> assertThat(c).isNotBlank()).containsExactly("alpha beta\n\ngamma");
    }

    @Test
    void emojiIsNotCutInHalf() {
        String text = "a" + "😀".repeat(Chunker.MAX_CHARS);
        assertThat(Chunker.split(text)).allSatisfy(c -> assertThat(c).doesNotContain("�").matches(s -> !Character.isHighSurrogate(s.charAt(s.length() - 1))));
    }
}
