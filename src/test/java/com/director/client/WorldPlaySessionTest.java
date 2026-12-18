package com.director.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorldPlaySessionTest {

    @Test
    void bumpInvalidatesPriorGeneration() {
        long before = WorldPlaySession.currentGeneration();
        WorldPlaySession.bump();
        long after = WorldPlaySession.currentGeneration();
        assertNotEquals(before, after);
    }
}
