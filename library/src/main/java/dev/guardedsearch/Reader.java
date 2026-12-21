package dev.guardedsearch;

import java.nio.charset.StandardCharsets;

/** Someone or something that can be granted access: a user or a group. A user and a group may share a name. */
public record Reader(Kind kind, String name) {

    public enum Kind { USER, GROUP }

    public Reader {
        if (kind == null) {
            throw new IllegalArgumentException("reader kind is required");
        }
        requireName(name, kind + " name");
    }

    public static Reader user(String name) {
        return new Reader(Kind.USER, name);
    }

    public static Reader group(String name) {
        return new Reader(Kind.GROUP, name);
    }

    /** The stored form. The fixed prefix keeps user "x" and group "x" apart. */
    String key() {
        return (kind == Kind.USER ? "user:" : "group:") + name;
    }

    static void requireName(String name, String what) {
        if (name == null || name.isBlank() || !storable(name)) {
            throw new IllegalArgumentException(what + " must be non-blank text without NUL characters or unpaired surrogates");
        }
    }

    /** Postgres cannot store NUL, and turns an unpaired surrogate into "?", so two different names would collide. */
    static boolean storable(String text) {
        return text.indexOf('\0') < 0 && text.equals(new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
    }
}
