package dev.guardedsearch;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Who is searching. The application looks up the groups; this library never does. */
public record Person(String user, Set<String> groups) {

    public Person {
        Reader.requireName(user, "user");
        if (groups == null) {
            throw new IllegalArgumentException("groups must not be null (use an empty set for none)");
        }
        groups.forEach(group -> Reader.requireName(group, "group name"));
        groups = Set.copyOf(groups);
    }

    List<Reader> readers() {
        List<Reader> readers = new ArrayList<>();
        readers.add(Reader.user(user));
        groups.forEach(group -> readers.add(Reader.group(group)));
        return readers;
    }
}
