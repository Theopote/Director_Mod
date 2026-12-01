package com.director.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class WorldIdentifierTest {
    @Test
    void preservesLegacyAsciiIdentifiers() {
        assertEquals("04_fourth", WorldIdentifier.identifierForTesting("04_fourth"));
        assertEquals("world-name_2", WorldIdentifier.identifierForTesting("world-name_2"));
    }

    @Test
    void distinctUnsafeAndUnicodeNamesCannotCollapseToTheSameIdentifier() {
        String first = WorldIdentifier.identifierForTesting("杨宾是一条狗");
        String second = WorldIdentifier.identifierForTesting("第四期零件");
        String asciiCollision = WorldIdentifier.identifierForTesting("世界");
        assertNotEquals(first, second);
        assertNotEquals(first, asciiCollision);
        assertNotEquals("_", first);
        assertEquals(first, WorldIdentifier.identifierForTesting("杨宾是一条狗"));
    }

    @Test
    void normalizesEquivalentUnicodeBeforeHashing() {
        assertEquals(
            WorldIdentifier.identifierForTesting("ＡＢ"),
            WorldIdentifier.identifierForTesting("AB")
        );
    }
}
