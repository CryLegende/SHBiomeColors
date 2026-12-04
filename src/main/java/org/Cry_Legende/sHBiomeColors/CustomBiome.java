package org.Cry_Legende.sHBiomeColors;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Biome personnalisé tel qu'il est écrit dans biomes.yml : identifiant, nom lisible, biome d'origine et six
 * couleurs. Les autres propriétés (température, sons, mobs...) sont dans son fichier du datapack.
 */
final class CustomBiome {

    /** Pas de couleur imposée : celle du biome d'origine ou du jeu. */
    static final int DEFAULT = -1;

    /** Espace de noms des biomes créés par le plugin. Ne change jamais : les chunks d'Opale le référencent. */
    static final String NAMESPACE = "cbc";

    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}_-]{1,32}");

    enum ColorType {
        GRASS("herbe", "grass"),
        FOLIAGE("feuillage", "foliage"),
        WATER("eau", "water"),
        WATER_FOG("brouillard-eau", "waterfog"),
        SKY("ciel", "sky"),
        FOG("brouillard", "fog");

        /** Clé dans biomes.yml et suffixe du nom dans messages.yml (couleur-herbe...). */
        final String label;
        /** Mot de /shbiomecolors set. */
        final String argument;

        ColorType(String label, String argument) {
            this.label = label;
            this.argument = argument;
        }

        static ColorType fromArgument(String raw) {
            for (ColorType type : values()) {
                if (type.argument.equalsIgnoreCase(raw)) {
                    return type;
                }
            }
            return null;
        }
    }

    final String id;
    /** Nom donné par le staff, ou null. */
    String name;
    /** Biome dont il a repris les propriétés à sa création, ou null (biomes plus anciens). */
    String base;
    private final int[] colors = new int[ColorType.values().length];

    CustomBiome(String id) {
        this.id = id;
        Arrays.fill(colors, DEFAULT);
    }

    int get(ColorType type) {
        return colors[type.ordinal()];
    }

    void set(ColorType type, int color) {
        colors[type.ordinal()] = color;
    }

    int[] colors() {
        return colors.clone();
    }

    void setColors(int[] values) {
        System.arraycopy(values, 0, colors, 0, colors.length);
    }

    CustomBiome copy() {
        CustomBiome biome = new CustomBiome(id);
        biome.name = name;
        biome.base = base;
        System.arraycopy(colors, 0, biome.colors, 0, colors.length);
        return biome;
    }

    boolean sameColors(CustomBiome other) {
        return Arrays.equals(colors, other.colors);
    }

    /** Nom lisible s'il existe, sinon l'identifiant. */
    String display() {
        return name != null ? name : id;
    }

    /**
     * Les six couleurs sur une ligne, dans l'ordre de {@link ColorType} : sert à comparer un biome d'un serveur à l'autre.
     */
    String signature() {
        StringBuilder sb = new StringBuilder();
        for (ColorType type : ColorType.values()) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(hex(get(type)));
        }
        return sb.toString();
    }

    /**
     * Identifiant utilisable comme chemin dans le datapack : minuscules, chiffres, {@code _ - . /}, jamais
     * {@code ..}, ni chemin vide, ni barre en tête, en fin ou doublée.
     */
    static boolean isValidId(String id) {
        if (id == null || !ID.matcher(id).matches() || id.contains("..")) {
            return false;
        }
        String path = id.substring(id.indexOf(':') + 1);
        return !path.startsWith("/") && !path.endsWith("/") && !path.contains("//");
    }

    static boolean isValidName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    static String hex(int color) {
        return color == DEFAULT ? "defaut" : String.format("#%06x", color & 0xFFFFFF);
    }

    /**
     * Accepte "#3f76e4", "3F76E4", "defaut" ou "default" ; lève IllegalArgumentException sinon.
     */
    static int parse(String raw) {
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.equals("defaut") || value.equals("default")) {
            return DEFAULT;
        }
        if (value.startsWith("#")) {
            value = value.substring(1);
        }
        if (!value.matches("[0-9a-f]{6}")) {
            throw new IllegalArgumentException(raw);
        }
        return Integer.parseInt(value, 16);
    }

    Map<String, Object> toYaml() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        if (name != null) {
            map.put("nom", name);
        }
        if (base != null) {
            map.put("base", base);
        }
        for (ColorType type : ColorType.values()) {
            map.put(type.label, hex(get(type)));
        }
        return map;
    }

    /**
     * Une couleur invalide reste « defaut » (avertissement) : ignorer le biome entier le ferait sortir de la liste
     * alors que des chunks l'utilisent encore.
     */
    static CustomBiome fromYaml(Map<?, ?> map, List<String> warnings) {
        Object id = map.get("id");
        if (id == null || !isValidId(id.toString())) {
            return null;
        }
        CustomBiome biome = new CustomBiome(id.toString());
        Object name = map.get("nom");
        if (name != null) {
            if (isValidName(name.toString())) {
                biome.name = name.toString();
            } else {
                warnings.add("Nom invalide dans biomes.yml (" + id + ") : " + name + ", ignoré.");
            }
        }
        Object base = map.get("base");
        if (base != null && isValidId(base.toString())) {
            biome.base = base.toString();
        }
        for (ColorType type : ColorType.values()) {
            Object raw = map.get(type.label);
            if (raw != null) {
                try {
                    biome.set(type, parse(raw.toString()));
                } catch (IllegalArgumentException e) {
                    warnings.add("Couleur " + type.label + " invalide dans biomes.yml (" + id + ") : " + e.getMessage()
                        + ", couleur par défaut gardée.");
                }
            }
        }
        return biome;
    }
}
