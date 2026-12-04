package org.Cry_Legende.sHBiomeColors;

import com.google.gson.JsonObject;
import org.Cry_Legende.sHBiomeColors.CustomBiome.ColorType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BiomeStoreTest {

    private static final int[] FORMAT = {121, 0};

    @TempDir
    Path dir;

    /** Définition au format des biomes créés avant les biomes hérités (modèle fixe, couleurs dans l'ordre d'écriture). */
    private static final String LEGACY = """
        {
          "attributes": {
            "minecraft:visual/sky_color": "#b32727",
            "minecraft:visual/fog_color": "#330303",
            "minecraft:visual/water_fog_color": "#050533"
          },
          "carvers": [],
          "downfall": 0.8,
          "effects": {
            "water_color": "#000000",
            "foliage_color": "#126146"
          },
          "features": [
            [],
            []
          ],
          "has_precipitation": true,
          "spawn_costs": {},
          "spawners": {
            "ambient": []
          },
          "temperature": 0.7
        }""";

    private static final String LEGACY_YAML = """
        biomes:
        - id: cbc:0x2ovede
          herbe: defaut
          feuillage: '#126146'
          eau: '#000000'
          brouillard-eau: '#050533'
          ciel: '#b32727'
          brouillard: '#330303'
        """;

    private BiomeStore legacyStore() throws IOException {
        Files.writeString(dir.resolve("biomes.yml"), LEGACY_YAML);
        Path file = dir.resolve("datapack/data/cbc/worldgen/biome/0x2ovede.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, LEGACY);
        BiomeStore store = new BiomeStore(dir);
        store.load();
        return store;
    }

    private BiomeStore reopened() throws IOException {
        BiomeStore store = new BiomeStore(dir);
        store.load();
        return store;
    }

    @Test
    void existingDefinitionIsKeptByteForByte() throws IOException {
        BiomeStore store = legacyStore();
        assertEquals(1, store.writeDatapack(FORMAT), "seul pack.mcmeta est écrit");
        assertEquals(LEGACY, Files.readString(dir.resolve("datapack/data/cbc/worldgen/biome/0x2ovede.json")));
        assertEquals(0, store.writeDatapack(FORMAT), "rien ne change : rien n'est réécrit");
    }

    @Test
    void biomeRemovedByHandStaysInThePackAndComesBack() throws IOException {
        legacyStore();
        Files.writeString(dir.resolve("biomes.yml"), "biomes: []\n");
        BiomeStore store = new BiomeStore(dir);
        List<String> adopted = store.load();
        assertEquals(List.of("cbc:0x2ovede"), adopted);
        CustomBiome back = store.get("cbc:0x2ovede");
        assertEquals(0x000000, back.get(ColorType.WATER));
        assertEquals(0x126146, back.get(ColorType.FOLIAGE));
        assertEquals(CustomBiome.DEFAULT, back.get(ColorType.GRASS));
        assertTrue(Files.readString(dir.resolve("biomes.yml")).contains("cbc:0x2ovede"));
        store.writeDatapack(FORMAT);
        assertEquals(LEGACY, Files.readString(dir.resolve("datapack/data/cbc/worldgen/biome/0x2ovede.json")));
    }

    @Test
    void recolorTouchesOnlyThatColor() throws IOException {
        BiomeStore store = legacyStore();
        CustomBiome biome = store.get("cbc:0x2ovede").copy();
        biome.set(ColorType.WATER, 0x3f76e4);
        store.commit(biome, null);
        String json = Files.readString(dir.resolve("datapack/data/cbc/worldgen/biome/0x2ovede.json"));
        assertEquals(LEGACY.replace("\"water_color\": \"#000000\"", "\"water_color\": \"#3f76e4\""), json);
        assertEquals(0x3f76e4, reopened().get("cbc:0x2ovede").get(ColorType.WATER));
    }

    @Test
    void failedSaveLeavesMemoryAndPackAsTheyWere() throws IOException {
        BiomeStore store = legacyStore();
        // biomes.yml remplacé par un dossier : son écriture échoue
        Files.delete(dir.resolve("biomes.yml"));
        Files.createDirectories(dir.resolve("biomes.yml").resolve("bloque"));
        CustomBiome biome = new CustomBiome("cbc:nouveau");
        biome.set(ColorType.SKY, 0x123456);
        assertThrows(IOException.class, () -> store.commit(biome, BiomeJson.fallbackTemplate()));
        assertNull(store.get("cbc:nouveau"));
        assertFalse(Files.exists(dir.resolve("datapack/data/cbc/worldgen/biome/nouveau.json")));

        CustomBiome recolored = store.get("cbc:0x2ovede").copy();
        recolored.set(ColorType.SKY, 0x000000);
        assertThrows(IOException.class, () -> store.commit(recolored, null));
        assertEquals(0xb32727, store.get("cbc:0x2ovede").get(ColorType.SKY));
        assertEquals(LEGACY, Files.readString(dir.resolve("datapack/data/cbc/worldgen/biome/0x2ovede.json")));
    }

    @Test
    void newBiomeKeepsEverythingOfItsBase() throws IOException {
        BiomeStore store = legacyStore();
        JsonObject plains = BiomeJson.parse("""
            {"attributes": {"minecraft:gameplay/natural_mob_spawns": {"argument": {}, "modifier": "overlay"},
              "minecraft:visual/sky_color": "#78a7ff"},
             "carvers": ["minecraft:cave"], "downfall": 0.4, "effects": {"water_color": "#3f76e4"},
             "features": [[], ["minecraft:lake_lava_underground"]], "has_precipitation": true, "temperature": 0.8}""");
        CustomBiome biome = new CustomBiome("cbc:lagon");
        biome.base = "minecraft:plains";
        biome.setColors(BiomeJson.colors(plains));
        assertEquals(0x78a7ff, biome.get(ColorType.SKY));
        assertEquals(CustomBiome.DEFAULT, biome.get(ColorType.FOG));
        biome.set(ColorType.FOG, 0x112233);
        store.commit(biome, plains);
        JsonObject written = BiomeJson.parse(Files.readString(dir.resolve("datapack/data/cbc/worldgen/biome/lagon.json")));
        assertEquals("#112233", written.getAsJsonObject("attributes").get("minecraft:visual/fog_color").getAsString());
        assertEquals("#78a7ff", written.getAsJsonObject("attributes").get("minecraft:visual/sky_color").getAsString());
        assertNotNull(written.getAsJsonObject("attributes").get("minecraft:gameplay/natural_mob_spawns"));
        assertEquals(0.8, written.get("temperature").getAsDouble());
        assertEquals("minecraft:lake_lava_underground", written.getAsJsonArray("features").get(1).getAsJsonArray().get(0).getAsString());
        // au démarrage suivant, la définition est son propre modèle : rien ne bouge
        assertEquals(1, reopened().writeDatapack(FORMAT), "seul pack.mcmeta est écrit");
    }

    @Test
    void removeTakesTheBiomeOutOfBothFiles() throws IOException {
        BiomeStore store = legacyStore();
        store.remove("cbc:0x2ovede");
        assertNull(store.get("cbc:0x2ovede"));
        assertFalse(Files.exists(dir.resolve("datapack/data/cbc/worldgen/biome/0x2ovede.json")));
        assertTrue(reopened().all().isEmpty());
    }

    @Test
    void pendingZonesSurviveAReload() throws IOException {
        BiomeStore store = legacyStore();
        Zone zone = new Zone("superiorworld", "cbc:0x2ovede", -10, 60, 5, 30, 90, 40);
        store.addPending(zone);
        BiomeStore again = new BiomeStore(dir);
        again.load();
        assertEquals(List.of(zone), again.pending());
        again.removePending(zone);
        assertTrue(reopened().pending().isEmpty());
        assertFalse(Files.list(dir).anyMatch(p -> p.toString().endsWith(".tmp")));
        assertTrue(Files.readString(dir.resolve("en-attente.yml"), StandardCharsets.UTF_8).contains("zones"));
    }
}
