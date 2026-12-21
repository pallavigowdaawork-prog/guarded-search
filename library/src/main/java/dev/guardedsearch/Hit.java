package dev.guardedsearch;

/** One matching passage. Distance is cosine distance, smaller is closer. */
public record Hit(String documentId, String passage, double distance) {
}
