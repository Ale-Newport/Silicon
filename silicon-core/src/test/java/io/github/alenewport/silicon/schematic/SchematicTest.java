package io.github.alenewport.silicon.schematic;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class SchematicTest {
    static Part not(String id) { return new Part(id, "NOT", new Point(0, 0)); }

    @Test
    void addingManyPartsOneAtATimeIsFast() {
        Schematic s = new Schematic("big");
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            for (int i = 0; i < 100_000; i++) s.add(not("g" + i));
            for (int i = 0; i < 100_000; i++) s.add(not(s.newId("n")));
        });
        assertEquals(200_000, s.parts().size());
        assertEquals("n100000", s.parts().getLast().id());
        assertThrows(IllegalArgumentException.class, () -> s.add(not("g99999")));
    }

    @Test
    void idsFollowChangesMadeThroughTheList() {
        Schematic s = new Schematic("s");
        for (String id : List.of("t1", "t2", "t3", "x")) s.add(not(id));
        assertEquals("t4", s.newId("t"));
        s.parts().remove(s.part("t2"));
        assertNull(s.part("t2"));
        assertEquals("t2", s.newId("t"), "smallest free number");
        s.parts().set(0, not("y")); // t1 replaced
        assertEquals("t1", s.newId("t"));
        assertThrows(IllegalArgumentException.class, () -> s.add(not("y")));
        s.parts().removeIf(p -> p.id().equals("y"));
        s.add(not("y"));
        s.parts().subList(0, 2).clear(); // t3, x
        s.add(not("x"));
        s.parts().add(not("z"));
        assertThrows(IllegalArgumentException.class, () -> s.add(not("z")));
        assertEquals(List.of("y", "x", "z"), s.parts().stream().map(Part::id).toList());
    }
}
