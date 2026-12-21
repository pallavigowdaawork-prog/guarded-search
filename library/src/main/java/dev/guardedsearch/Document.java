package dev.guardedsearch;

public record Document(String id, String text) {

    public Document {
        Reader.requireName(id, "document id");
        if (text == null || text.isBlank() || !Reader.storable(text)) {
            throw new IllegalArgumentException("document text must be non-blank, without NUL characters or unpaired surrogates");
        }
    }
}
