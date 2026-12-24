package org.Cry_Legende.sHBiomeColors;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.Cry_Legende.sHBiomeColors.CustomBiome.ColorType;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Fichiers JSON du datapack : où chaque couleur se trouve dans la définition d'un biome, modèle des biomes
 * sans définition, définitions des biomes du jeu et format du datapack.
 */
final class BiomeJson {

    static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** Eau d'un biome tempéré : water_color est obligatoire, « defaut » s'écrit ainsi. */
    static final int VANILLA_WATER = 0x3F76E4;

    private BiomeJson() {
    }

    /** Où une couleur est écrite dans la définition d'un biome : la section, et la clé dans cette section. */
    record Place(String section, String key) {
    }

    /** Places de Minecraft 26.4, quand le jeu ne les dit pas lui-même. */
    private static final Map<ColorType, Place> KNOWN = Map.of(
        ColorType.GRASS, new Place("effects", "grass_color"),
        ColorType.FOLIAGE, new Place("effects", "foliage_color"),
        ColorType.WATER, new Place("effects", "water_color"),
        ColorType.WATER_FOG, new Place("attributes", "minecraft:visual/water_fog_color"),
        ColorType.SKY, new Place("attributes", "minecraft:visual/sky_color"),
        ColorType.FOG, new Place("attributes", "minecraft:visual/fog_color"));
    /** Biomes du jeu qui portent, à eux tous, chacune des six couleurs. */
    private static final List<String> WITNESSES = List.of("plains", "badlands", "swamp", "nether_wastes", "cherry_grove", "the_end");

    private static volatile Map<ColorType, Place> places = KNOWN;

    /**
     * Cherche dans les biomes du jeu où cette version range chaque couleur (elles ont déjà changé de section une fois) : le plugin
     * suit sans mise à jour. Une couleur qu'aucun d'eux ne porte garde sa place connue.
     *
     * @param game définition d'un biome du jeu, null si le serveur ne l'a pas (voir {@link #gameBiome})
     */
    static Map<ColorType, Place> learnPlaces(Function<String, JsonObject> game) {
        Map<ColorType, Place> found = new EnumMap<>(KNOWN);
        for (ColorType type : ColorType.values()) {
            String name = shortKey(KNOWN.get(type).key());
            WITNESSES.stream().map(id -> game.apply("minecraft:" + id)).filter(Objects::nonNull)
                .flatMap(json -> json.entrySet().stream()).filter(section -> section.getValue().isJsonObject())
                .flatMap(section -> section.getValue().getAsJsonObject().entrySet().stream()
                    .filter(e -> shortKey(e.getKey()).equals(name) && plainColor(e.getValue()) != null)
                    .map(e -> new Place(section.getKey(), e.getKey())))
                .findFirst().ifPresent(place -> found.put(type, place));
        }
        places = found;
        return found;
    }

    /** « minecraft:visual/sky_color » donne « sky_color ». */
    private static String shortKey(String key) {
        return key.substring(Math.max(key.lastIndexOf('/'), key.lastIndexOf(':')) + 1);
    }

    private static String section(ColorType type) {
        return places.get(type).section();
    }

    private static String key(ColorType type) {
        return places.get(type).key();
    }

    /**
     * Copie du modèle avec les couleurs du biome. Une couleur « defaut » retire la clé, sauf l'eau (obligatoire,
     * bleu du jeu) ; une valeur qui n'est pas une simple couleur (objet avec modificateur) n'est jamais retirée.
     * Les clés déjà présentes gardent leur place : un fichier inchangé se réécrit à l'identique.
     */
    static JsonObject apply(JsonObject template, CustomBiome biome) {
        JsonObject json = template.deepCopy();
        for (ColorType type : ColorType.values()) {
            int color = biome.get(type);
            if (color == CustomBiome.DEFAULT && type == ColorType.WATER) {
                color = VANILLA_WATER;
            }
            JsonObject section = json.has(section(type)) && json.get(section(type)).isJsonObject()
                ? json.getAsJsonObject(section(type)) : null;
            if (color == CustomBiome.DEFAULT) {
                if (section != null && plainColor(section.get(key(type))) != null) {
                    section.remove(key(type));
                }
                continue;
            }
            if (section == null) {
                section = new JsonObject();
                json.add(section(type), section);
            }
            section.addProperty(key(type), CustomBiome.hex(color));
        }
        return json;
    }

    /** Les six couleurs écrites dans une définition ; « defaut » quand la clé manque ou n'est pas une simple couleur. */
    static int[] colors(JsonObject json) {
        int[] colors = new int[ColorType.values().length];
        for (ColorType type : ColorType.values()) {
            JsonElement section = json.get(section(type));
            Integer color = section != null && section.isJsonObject() ? plainColor(section.getAsJsonObject().get(key(type))) : null;
            colors[type.ordinal()] = color != null ? color : CustomBiome.DEFAULT;
        }
        return colors;
    }

    /** "#rrggbb" ou un entier ; null pour tout le reste. */
    private static Integer plainColor(JsonElement value) {
        if (value == null || !value.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        if (primitive.isNumber()) {
            return primitive.getAsInt() & 0xFFFFFF;
        }
        String text = primitive.getAsString();
        if (text.matches("#[0-9a-fA-F]{6}")) {
            return Integer.parseInt(text.substring(1), 16);
        }
        return null;
    }

    /**
     * Modèle d'un biome sans définition (ajouté à la main dans biomes.yml) : biome
     * tempéré sans génération ni mobs.
     */
    static JsonObject fallbackTemplate() {
        JsonArray features = new JsonArray();
        for (int i = 0; i < 11; i++) {
            features.add(new JsonArray());
        }
        JsonObject json = new JsonObject();
        json.add("attributes", new JsonObject());
        json.add("carvers", new JsonArray());
        json.addProperty("downfall", 0.8);
        json.add("effects", new JsonObject());
        json.add("features", features);
        json.addProperty("has_precipitation", true);
        json.addProperty("temperature", 0.7);
        return json;
    }

    static JsonObject parse(String text) {
        JsonElement element = JsonParser.parseString(text);
        if (!element.isJsonObject()) {
            throw new IllegalArgumentException("pas un objet JSON");
        }
        return element.getAsJsonObject();
    }

    static String text(JsonObject json) {
        return GSON.toJson(json);
    }

    /**
     * Définition d'un biome du jeu (data/minecraft/worldgen/biome/... du jar du serveur), ou null s'il n'y est pas
     * (biome d'un autre datapack).
     */
    static JsonObject gameBiome(String id) {
        String[] parts = id.split(":", 2);
        if (parts.length != 2 || !CustomBiome.isValidId(id)) {
            return null;
        }
        String path = "data/" + parts[0] + "/worldgen/biome/" + parts[1] + ".json";
        try (InputStream in = serverClassLoader().getResourceAsStream(path)) {
            return in == null ? null : parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static ClassLoader serverClassLoader() {
        return org.bukkit.Bukkit.class.getClassLoader();
    }

    /**
     * Format des datapacks du serveur, lu dans le version.json du jar du serveur : {majeur, mineur}, ou null s'il
     * est introuvable.
     */
    static int[] serverPackFormat(String minecraftVersion, Consumer<String> warn) {
        try {
            Enumeration<URL> urls = serverClassLoader().getResources("version.json");
            int[] first = null;
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                try (InputStream in = url.openStream()) {
                    JsonObject version = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    JsonObject pack = version.getAsJsonObject("pack_version");
                    if (pack == null || !pack.has("data_major")) {
                        continue;
                    }
                    int[] format = {pack.get("data_major").getAsInt(), pack.has("data_minor") ? pack.get("data_minor").getAsInt() : 0};
                    if (minecraftVersion != null && version.has("id") && minecraftVersion.equals(version.get("id").getAsString())) {
                        return format;
                    }
                    if (first == null) {
                        first = format;
                    }
                } catch (IOException | RuntimeException ignored) {
                    // un autre version.json du classpath : on continue
                }
            }
            return first;
        } catch (IOException | RuntimeException e) {
            warn.accept("version.json du serveur illisible : " + e.getMessage());
            return null;
        }
    }

    /** "121.0" ou "121" → {121, 0} ; null si invalide. */
    static int[] parseFormat(String raw) {
        if (raw == null) {
            return null;
        }
        String[] parts = raw.trim().split("\\.");
        try {
            return new int[] {Integer.parseInt(parts[0]), parts.length > 1 ? Integer.parseInt(parts[1]) : 0};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String packMeta(int[] format) {
        JsonArray version = new JsonArray();
        version.add(format[0]);
        version.add(format[1]);
        JsonObject meta = new JsonObject();
        meta.addProperty("description", "Biomes SkyHand (SHBiomeColors)");
        meta.add("min_format", version);
        meta.add("max_format", version.deepCopy());
        JsonObject root = new JsonObject();
        root.add("pack", meta);
        return GSON.toJson(root);
    }
}
