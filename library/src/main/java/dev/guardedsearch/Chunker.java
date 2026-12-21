package dev.guardedsearch;

import java.util.ArrayList;
import java.util.List;

/** Splits on blank lines, packs paragraphs up to a size, and slices any paragraph that is still too long. */
final class Chunker {

    static final int MAX_CHARS = 800;

    private Chunker() {
    }

    static List<String> split(String text) {
        List<String> passages = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String paragraph : text.split("\\R\\s*\\R")) {
            for (String piece : slice(paragraph.strip())) {
                if (piece.isBlank()) {
                    continue;
                }
                if (!current.isEmpty() && current.length() + piece.length() + 2 > MAX_CHARS) {
                    passages.add(current.toString());
                    current.setLength(0);
                }
                current.append(current.isEmpty() ? "" : "\n\n").append(piece);
            }
        }
        if (!current.isEmpty()) {
            passages.add(current.toString());
        }
        return passages;
    }

    private static List<String> slice(String paragraph) {
        List<String> pieces = new ArrayList<>();
        for (int start = 0; start < paragraph.length(); ) {
            int end = Math.min(paragraph.length(), start + MAX_CHARS);
            if (end < paragraph.length() && Character.isHighSurrogate(paragraph.charAt(end - 1))) {
                end--;
            }
            pieces.add(paragraph.substring(start, end));
            start = end;
        }
        return pieces;
    }
}
