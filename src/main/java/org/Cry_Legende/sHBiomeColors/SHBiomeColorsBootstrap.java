package org.Cry_Legende.sHBiomeColors;

import io.papermc.paper.ServerBuildInfo;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Exécuté avant le chargement des datapacks et des mondes : sans ça, les chunks utilisant un biome personnalisé
 * seraient chargés en plaines et réenregistrés ainsi (perte définitive).
 */
public class SHBiomeColorsBootstrap implements PluginBootstrap {

    @Override
    public void bootstrap(BootstrapContext context) {
        var log = context.getLogger();
        BiomeStore store = new BiomeStore(context.getDataDirectory());
        String version = minecraftVersion();
        try {
            BiomeJson.learnPlaces(BiomeJson::gameBiome);
            List<String> adopted = store.load();
            if (store.refusedBy(version)) {
                log.warn("Le démarrage précédent en {} s'est arrêté avant les mondes : {} définition(s) de biome refaite(s) à partir de celles"
                    + " du jeu, couleurs gardées.", version, store.rebuild(BiomeJson::gameBiome));
            }
            int[] format = packFormat(version, context.getDataDirectory(), log::warn);
            int written = store.writeDatapack(format);
            store.warnings.forEach(log::warn);
            if (!adopted.isEmpty()) {
                log.warn("{} biome(s) du datapack absent(s) de biomes.yml, repris : {}", adopted.size(), String.join(", ", adopted));
            }
            log.info("{} biomes personnalisés dans le datapack (format {}.{}), {} fichier(s) réécrit(s).",
                store.all().size(), format[0], format[1], written);
        } catch (IOException | RuntimeException | LinkageError e) {
            log.error("Datapack SHBiomeColors impossible à mettre à jour : {}", e.toString());
            // Rien ne sort d'ici : le serveur se passerait du plugin. Le datapack déjà sur disque reste chargé, sans lui les chunks à
            // biome personnalisé repasseraient en plaines
            if (!Files.exists(store.packDir().resolve("pack.mcmeta"))) {
                return;
            }
        }

        context.getLifecycleManager().registerEventHandler(LifecycleEvents.DATAPACK_DISCOVERY, event -> {
            try {
                event.registrar().discoverPack(store.packDir(), "biomes", c -> c.autoEnableOnServerStart(true));
            } catch (IOException e) {
                log.error("Datapack SHBiomeColors non chargé : {}", e.getMessage());
            }
        });
    }

    /** « 26.4 », ou null si le serveur ne le dit pas : le premier version.json qui donne un format sert alors. */
    static String minecraftVersion() {
        try {
            return ServerBuildInfo.buildInfo().minecraftVersionId();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * Format des datapacks du serveur (version.json du jar), sinon datapack.format-secours de config.yml.
     */
    private static int[] packFormat(String version, Path dataDir, java.util.function.Consumer<String> warn) {
        int[] format = BiomeJson.serverPackFormat(version, warn);
        if (format != null) {
            return format;
        }
        String fallback = readFallback(dataDir);
        format = BiomeJson.parseFormat(fallback);
        warn.accept("Format des datapacks du serveur introuvable : datapack.format-secours (" + fallback + ") utilisé.");
        return format != null ? format : new int[] {129, 0};
    }

    private static String readFallback(Path dataDir) {
        YamlConfiguration jar = new YamlConfiguration();
        try (InputStream in = SHBiomeColorsBootstrap.class.getResourceAsStream("/config.yml")) {
            if (in != null) {
                jar.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (IOException | InvalidConfigurationException ignored) {
            // valeur du code en dernier recours
        }
        Path file = dataDir.resolve("config.yml");
        if (Files.isRegularFile(file)) {
            try {
                YamlConfiguration server = new YamlConfiguration();
                server.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
                server.setDefaults(jar);
                return server.getString("datapack.format-secours");
            } catch (IOException | InvalidConfigurationException ignored) {
                // config.yml cassé : valeur du jar
            }
        }
        return jar.getString("datapack.format-secours");
    }
}
