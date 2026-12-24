package org.Cry_Legende.sHBiomeColors;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.Cry_Legende.socle.Ecriture;
import org.Cry_Legende.socle.FichierConfig;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * biomes.yml, en-attente.yml et datapack. Sert au bootstrap (avant les mondes) et au plugin.
 *
 * <p>Le datapack ne fait que grandir : un biome n'en sort que par {@link #remove}. Un fichier de biome présent
 * dans le datapack mais absent de biomes.yml est repris dans biomes.yml. Chaque fichier est écrit dans un
 * fichier temporaire puis renommé, et seulement si son contenu change. Une écriture qui échoue laisse la
 * mémoire telle qu'elle était.</p>
 */
final class BiomeStore {

    private static final List<String> HEADER = List.of(
        "Biomes personnalisés (id, nom lisible, biome d'origine, six couleurs en #rrggbb ou defaut).",
        "Les autres propriétés de chaque biome sont dans datapack/data/<espace>/worldgen/biome/<id>.json.",
        "Modifiable à la main : les changements s'appliquent au prochain redémarrage. Retirer un biome d'ici ne",
        "le retire pas du serveur : /shbiomecolors remove le fait après avoir vérifié qu'aucun chunk ne l'utilise.");

    private final Path dataDir;
    private final Map<String, CustomBiome> biomes = new LinkedHashMap<>();
    private final List<Zone> pending = new ArrayList<>();
    final List<String> warnings = new ArrayList<>();
    // Faux tant qu'une lecture n'a pas abouti : on ne réécrit pas un fichier qu'on n'a pas pu lire
    private boolean loaded;

    BiomeStore(Path dataDir) {
        this.dataDir = dataDir;
    }

    Path packDir() {
        return dataDir.resolve("datapack");
    }

    private Path biomesFile() {
        return dataDir.resolve("biomes.yml");
    }

    private Path pendingFile() {
        return dataDir.resolve("en-attente.yml");
    }

    Path biomeFile(String id) {
        String[] parts = id.split(":", 2);
        return packDir().resolve("data").resolve(parts[0]).resolve("worldgen").resolve("biome").resolve(parts[1] + ".json");
    }

    // ------------------------------------------------------------------ lecture

    /**
     * Charge biomes.yml et en-attente.yml, puis reprend les biomes du datapack absents de biomes.yml (biomes.yml
     * est alors réécrit). Au premier démarrage, crée un biomes.yml vide.
     *
     * @return les biomes repris du datapack
     */
    synchronized List<String> load() throws IOException {
        Files.createDirectories(dataDir);
        // Lecture stricte avant de toucher à l'état : un YAML cassé ne doit vider ni les biomes ni le datapack
        YamlConfiguration pendingYaml = read(pendingFile());
        YamlConfiguration biomesYaml = Files.exists(biomesFile()) ? read(biomesFile()) : null;

        biomes.clear();
        pending.clear();
        warnings.clear();
        loaded = true;
        if (biomesYaml != null) {
            for (Map<?, ?> map : biomesYaml.getMapList("biomes")) {
                CustomBiome biome = CustomBiome.fromYaml(map, warnings);
                if (biome == null) {
                    warnings.add("Biome sans id valide ignoré : " + map);
                } else {
                    biomes.put(biome.id, biome);
                }
            }
        }
        for (Map<?, ?> map : pendingYaml.getMapList("zones")) {
            Zone zone = Zone.fromYaml(map);
            if (zone == null) {
                warnings.add("Zone en attente incomplète ignorée : " + map);
            } else {
                pending.add(zone);
            }
        }

        List<String> adopted = new ArrayList<>();
        for (String id : packIds()) {
            if (!biomes.containsKey(id)) {
                CustomBiome biome = new CustomBiome(id);
                try {
                    biome.setColors(BiomeJson.colors(BiomeJson.parse(Files.readString(biomeFile(id), StandardCharsets.UTF_8))));
                } catch (IOException | RuntimeException e) {
                    warnings.add("Définition de " + id + " illisible (" + e.getMessage() + ") : couleurs par défaut.");
                }
                biomes.put(id, biome);
                adopted.add(id);
            }
        }
        if (biomesYaml == null || !adopted.isEmpty()) {
            writeBiomes(biomes.values());
        }
        return adopted;
    }

    /** Identifiants des biomes présents dans le datapack, triés. */
    synchronized Collection<String> packIds() throws IOException {
        TreeSet<String> ids = new TreeSet<>();
        Path data = packDir().resolve("data");
        if (!Files.isDirectory(data)) {
            return ids;
        }
        try (Stream<Path> namespaces = Files.list(data)) {
            for (Path namespace : namespaces.toList()) {
                Path root = namespace.resolve("worldgen").resolve("biome");
                if (!Files.isDirectory(root)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(root)) {
                    for (Path file : files.filter(p -> p.toString().endsWith(".json") && Files.isRegularFile(p)).toList()) {
                        String path = root.relativize(file).toString().replace('\\', '/');
                        String id = namespace.getFileName() + ":" + path.substring(0, path.length() - ".json".length());
                        if (CustomBiome.isValidId(id)) {
                            ids.add(id);
                        }
                    }
                }
            }
        }
        return ids;
    }

    /** Lit un YAML en échouant s'il est invalide, avec l'erreur en français. */
    private static YamlConfiguration read(Path file) throws IOException {
        try {
            return FichierConfig.lire(file);
        } catch (InvalidConfigurationException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ version du jeu

    private Path versionFile() {
        return dataDir.resolve("version-du-jeu.txt");
    }

    /**
     * À appeler avant de donner le datapack au serveur. Vrai si le démarrage précédent avec cette version du jeu ne s'est jamais
     * rendu jusqu'aux mondes, alors que la version d'avant chargeait ces biomes : elle refuse sans doute leurs définitions.
     */
    synchronized boolean refusedBy(String version) throws IOException {
        List<String> lines = Files.isRegularFile(versionFile()) ? Files.readAllLines(versionFile()) : List.of();
        if (lines.isEmpty() || version == null || lines.getFirst().equals(version)) {
            return false;
        }
        if (lines.size() > 1 && lines.get(1).equals(version)) {
            return true;
        }
        Ecriture.ecrire(versionFile(), lines.getFirst() + "\n" + version + "\n");
        return false;
    }

    /** Le serveur a chargé tous les biomes avec cette version du jeu. */
    synchronized void acceptedBy(String version) throws IOException {
        writeIfChanged(versionFile(), version + "\n");
    }

    /**
     * Refait chaque définition à partir d'un biome de cette version du jeu : son biome d'origine, sinon le biome vide (aucun mob,
     * aucune décoration). Les couleurs, la température et la pluie sont gardées.
     *
     * @return nombre de définitions refaites
     */
    synchronized int rebuild(Function<String, JsonObject> game) throws IOException {
        int rebuilt = 0;
        for (CustomBiome biome : biomes.values()) {
            JsonObject model = origin(biome, game);
            if (model == null) {
                continue;
            }
            JsonObject old = template(biome.id);
            for (String key : List.of("temperature", "downfall", "has_precipitation")) {
                if (sameKind(model.get(key), old.get(key))) {
                    model.add(key, old.get(key));
                }
            }
            if (writeIfChanged(biomeFile(biome.id), BiomeJson.text(BiomeJson.apply(model, biome)))) {
                rebuilt++;
            }
        }
        return rebuilt;
    }

    /** Deux nombres, ou deux vrai/faux : l'ancienne valeur a encore sa place dans la définition refaite. */
    private static boolean sameKind(JsonElement a, JsonElement b) {
        return a instanceof JsonPrimitive x && b instanceof JsonPrimitive y
                && (x.isNumber() && y.isNumber() || x.isBoolean() && y.isBoolean());
    }

    /** Un biome peut venir d'un autre biome du plugin, qui vient lui-même d'un biome du jeu. */
    private JsonObject origin(CustomBiome biome, Function<String, JsonObject> game) {
        CustomBiome from = biome;
        for (int i = 0; i < 8 && from != null && from.base != null; i++) {
            JsonObject json = game.apply(from.base);
            if (json != null) {
                return json;
            }
            from = biomes.get(from.base);
        }
        JsonObject empty = game.apply("minecraft:the_void");
        if (empty != null) {
            // Il porte une décoration, la plateforme de départ d'un monde vide : ses étapes sont vidées, où que le jeu les range
            for (Map.Entry<String, JsonElement> field : empty.entrySet()) {
                if (field.getValue() instanceof JsonArray steps) {
                    for (int i = 0; i < steps.size(); i++) {
                        if (steps.get(i).isJsonArray()) {
                            steps.set(i, new JsonArray());
                        }
                    }
                }
            }
        }
        return empty;
    }

    // ------------------------------------------------------------------ écriture

    private void checkWritable() throws IOException {
        if (!loaded) {
            throw new IOException("biomes.yml n'a pas pu être lu : écriture refusée pour ne pas l'écraser");
        }
    }

    /** Écrit le fichier seulement si son contenu change. @return vrai s'il a été écrit */
    static boolean writeIfChanged(Path target, String content) throws IOException {
        if (Files.isRegularFile(target) && Files.readString(target, StandardCharsets.UTF_8).equals(content)) {
            return false;
        }
        Ecriture.ecrire(target, content);
        return true;
    }

    private void writeBiomes(Collection<CustomBiome> list) throws IOException {
        checkWritable();
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(HEADER);
        yaml.set("biomes", list.stream().map(CustomBiome::toYaml).toList());
        writeIfChanged(biomesFile(), yaml.saveToString());
    }

    private void writePending(List<Zone> zones) throws IOException {
        checkWritable();
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("zones", zones.stream().map(Zone::toYaml).toList());
        writeIfChanged(pendingFile(), yaml.saveToString());
    }

    /**
     * Écrit la définition de chaque biome connu et pack.mcmeta, seulement ceux qui changent. Le modèle d'un biome est
     * sa définition actuelle ; sans définition lisible, le modèle commun ({@link BiomeJson#fallbackTemplate()}).
     * Aucun fichier n'est jamais supprimé ici.
     *
     * @return nombre de fichiers écrits
     */
    synchronized int writeDatapack(int[] format) throws IOException {
        int written = 0;
        if (format != null && writeIfChanged(packDir().resolve("pack.mcmeta"), BiomeJson.packMeta(format))) {
            written++;
        }
        for (CustomBiome biome : biomes.values()) {
            if (writeIfChanged(biomeFile(biome.id), BiomeJson.text(BiomeJson.apply(template(biome.id), biome)))) {
                written++;
            }
        }
        return written;
    }

    /** Définition actuelle du biome, ou le modèle commun. */
    JsonObject template(String id) {
        Path file = biomeFile(id);
        if (Files.isRegularFile(file)) {
            try {
                return BiomeJson.parse(Files.readString(file, StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException e) {
                warnings.add("Définition de " + id + " illisible (" + e.getMessage() + ") : réécrite depuis le modèle commun.");
            }
        }
        return BiomeJson.fallbackTemplate();
    }

    /**
     * Enregistre un biome nouveau ou modifié : sa définition (modèle donné pour un nouveau biome, sinon l'actuelle),
     * puis biomes.yml. En cas d'échec, la définition d'avant est remise et la mémoire ne change pas.
     */
    synchronized void commit(CustomBiome biome, JsonObject newTemplate) throws IOException {
        checkWritable();
        Path file = biomeFile(biome.id);
        String before = Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
        JsonObject template = newTemplate != null ? newTemplate : template(biome.id);
        writeIfChanged(file, BiomeJson.text(BiomeJson.apply(template, biome)));
        Map<String, CustomBiome> next = new LinkedHashMap<>(biomes);
        next.put(biome.id, biome);
        try {
            writeBiomes(next.values());
        } catch (IOException e) {
            try {
                if (before == null) {
                    Files.deleteIfExists(file);
                } else {
                    writeIfChanged(file, before);
                }
            } catch (IOException ignored) {
                // la définition reste, biomes.yml la reprendra au prochain démarrage
            }
            throw e;
        }
        biomes.put(biome.id, biome);
    }

    /** Change seulement le nom lisible. */
    synchronized void rename(String id, String name) throws IOException {
        CustomBiome current = biomes.get(id);
        if (current == null) {
            return;
        }
        CustomBiome renamed = current.copy();
        renamed.name = name;
        Map<String, CustomBiome> next = new LinkedHashMap<>(biomes);
        next.put(id, renamed);
        writeBiomes(next.values());
        biomes.put(id, renamed);
    }

    /**
     * Retire le biome de biomes.yml puis du datapack. À n'appeler qu'après avoir vérifié qu'aucun chunk ne l'utilise.
     */
    synchronized void remove(String id) throws IOException {
        Map<String, CustomBiome> next = new LinkedHashMap<>(biomes);
        if (next.remove(id) == null) {
            return;
        }
        writeBiomes(next.values());
        biomes.remove(id);
        Files.deleteIfExists(biomeFile(id));
    }

    synchronized void addPending(Zone zone) throws IOException {
        List<Zone> next = new ArrayList<>(pending);
        next.add(zone);
        writePending(next);
        pending.add(zone);
    }

    synchronized void removePending(Zone zone) throws IOException {
        List<Zone> next = new ArrayList<>(pending);
        if (!next.remove(zone)) {
            return;
        }
        writePending(next);
        pending.remove(zone);
    }

    // ------------------------------------------------------------------ lecture en mémoire

    synchronized CustomBiome get(String id) {
        return id == null ? null : biomes.get(id);
    }

    /** Par identifiant (« lagon » vaut « cbc:lagon ») ou par nom lisible, sans tenir compte de la casse. */
    synchronized CustomBiome find(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        CustomBiome byId = biomes.get(lower.contains(":") ? lower : CustomBiome.NAMESPACE + ":" + lower);
        if (byId != null) {
            return byId;
        }
        for (CustomBiome biome : biomes.values()) {
            if (biome.name != null && biome.name.equalsIgnoreCase(raw)) {
                return biome;
            }
        }
        return null;
    }

    synchronized List<CustomBiome> all() {
        return new ArrayList<>(biomes.values());
    }

    synchronized List<Zone> pending() {
        return new ArrayList<>(pending);
    }
}
