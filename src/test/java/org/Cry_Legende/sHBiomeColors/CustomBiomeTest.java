package org.Cry_Legende.sHBiomeColors;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomBiomeTest {

    @Test
    void identifiersCannotLeaveTheDatapack() {
        assertTrue(CustomBiome.isValidId("cbc:0x2ovede"));
        assertTrue(CustomBiome.isValidId("cbc:0nj0eqx-.0"));
        assertTrue(CustomBiome.isValidId("cbc:iles/lagon_bleu"));
        assertFalse(CustomBiome.isValidId("cbc:../../../server.properties"));
        assertFalse(CustomBiome.isValidId("cbc:a/../b"));
        assertFalse(CustomBiome.isValidId("cbc:a..b"));
        assertFalse(CustomBiome.isValidId("cbc:/racine"));
        assertFalse(CustomBiome.isValidId("cbc:fin/"));
        assertFalse(CustomBiome.isValidId("cbc:a//b"));
        assertFalse(CustomBiome.isValidId("cbc:Majuscule"));
        assertFalse(CustomBiome.isValidId("cbc:espace ici"));
        assertFalse(CustomBiome.isValidId("sans-espace-de-noms"));
    }

    @Test
    void namesAreOneReadableWord() {
        assertTrue(CustomBiome.isValidName("Lagon"));
        assertTrue(CustomBiome.isValidName("Forêt_rouge-2"));
        assertFalse(CustomBiome.isValidName("deux mots"));
        assertFalse(CustomBiome.isValidName("a/b"));
        assertFalse(CustomBiome.isValidName(""));
    }
}
