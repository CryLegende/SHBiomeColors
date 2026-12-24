package org.Cry_Legende.sHBiomeColors;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.Cry_Legende.socle.FichierConfig;
import org.apache.logging.log4j.LogManager;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class SHBiomeColors extends JavaPlugin implements Listener {

    private BiomeStore store;
    private Messages messages;
    private ZoneApplier applier;
    private RegionScanner scanner;
    // config.yml lu par FichierConfig : complété des options nouvelles du jar, valeurs du jar par défaut
    private volatile YamlConfiguration config = new YamlConfiguration();
    // Fin de la dernière pose de chaque biome depuis le démarrage : un scan plus ancien ne permet pas de le retirer
    private final Map<String, Long> painted = new ConcurrentHashMap<>();

    // ------------------------------------------------------------------ démarrage

    /**
     * Appelé avant le chargement des mondes (le datapack est déjà lu) : chaque biome de biomes.yml et du datapack
     * doit être dans le registre du serveur, sinon les chunks qui l'utilisent passeraient en plaines.
     */
    @Override
    public void onLoad() {
        readConfigOrJar();
        Set<String> ids = new TreeSet<>();
        BiomeStore check = new BiomeStore(getDataFolder().toPath());
        try {
            check.load();
            check.all().forEach(biome -> ids.add(biome.id));
        } catch (IOException e) {
            getLogger().severe("biomes.yml illisible, seuls les biomes du datapack sont vérifiés : " + e.getMessage());
        }
        try {
            ids.addAll(check.packIds());
        } catch (IOException e) {
            getLogger().severe("Datapack illisible : " + e.getMessage());
        }
        List<String> missing;
        try {
            missing = missingFromRegistry(ids);
        } catch (RuntimeException e) {
            getLogger().warning("Registre des biomes pas encore lisible, vérification refaite à l'activation : " + e.getMessage());
            return;
        }
        if (missing.isEmpty()) {
            getLogger().info(ids.size() + " biomes personnalisés chargés par le serveur.");
            return;
        }
        // Chargement à chaud, mondes déjà là : les biomes créés depuis le démarrage manquent normalement, rien à arrêter
        boolean startup = Bukkit.getWorlds().isEmpty();
        if (!startup) {
            return;
        }
        boolean stop = config.getBoolean("demarrage.arret-si-biome-manquant", true);
        reportMissing(missing, stop);
        if (stop) {
            // Aucun plugin n'est encore activé et aucun monde chargé : rien à enregistrer. On laisse la console
            // écrire le message avant de couper (System.exit attendrait le fil principal, bloqué ici).
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            LogManager.shutdown();
            Runtime.getRuntime().halt(1);
        }
    }

    private void reportMissing(List<String> missing, boolean stop) {
        String line = "=".repeat(78);
        getLogger().severe(line);
        if (stop) {
            getLogger().severe("ARRÊT DU SERVEUR AVANT LE CHARGEMENT DES MONDES.");
        }
        getLogger().severe(missing.size() + " biome(s) personnalisé(s) MANQUENT au serveur : " + String.join(", ", missing));
        getLogger().severe("Leurs chunks deviendraient des plaines au chargement et seraient enregistrés ainsi.");
        getLogger().severe("Cause probable : mise à jour de Minecraft (format du datapack refusé, voir les erreurs plus haut)");
        getLogger().severe("ou datapack plugins/SHBiomeColors/datapack non chargé.");
        if (stop) {
            getLogger().severe("Pour démarrer quand même et perdre ces biomes : demarrage.arret-si-biome-manquant: false dans config.yml.");
        } else {
            getLogger().severe("demarrage.arret-si-biome-manquant est à false : le serveur démarre et ces biomes sont perdus.");
        }
        getLogger().severe(line);
    }

    private static List<String> missingFromRegistry(Set<String> ids) {
        Registry<Biome> registry = biomes();
        List<String> missing = new ArrayList<>();
        for (String id : ids) {
            NamespacedKey key = NamespacedKey.fromString(id);
            if (key == null || registry.get(key) == null) {
                missing.add(id);
            }
        }
        return missing;
    }

    @Override
    public void onEnable() {
        declarePermissions();
        readConfigOrJar();
        messages = new Messages(this);
        try {
            messages.load();
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().severe("messages.yml illisible, textes du jar utilisés : " + e.getMessage());
            messages.useJar();
        }
        store = new BiomeStore(getDataFolder().toPath());
        try {
            store.load();
        } catch (IOException e) {
            getLogger().severe("Lecture de biomes.yml impossible : " + e.getMessage());
        }
        store.warnings.forEach(getLogger()::warning);
        List<String> missing = missingFromRegistry(new TreeSet<>(store.all().stream().map(b -> b.id).toList()));
        if (!missing.isEmpty()) {
            getLogger().warning(missing.size() + " biome(s) pas encore chargé(s), actifs au prochain redémarrage : " + String.join(", ", missing));
        }
        applier = new ZoneApplier(this);
        scanner = new RegionScanner(this);
        getServer().getPluginManager().registerEvents(this, this);
        AdminCommand command = new AdminCommand(this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
            event -> event.registrar().register("shbiomecolors", "Biomes aux couleurs personnalisées", List.of(), command));
        // Après le démarrage complet : tous les mondes sont là
        Bukkit.getScheduler().runTask(this, () -> Bukkit.getWorlds().forEach(world -> queuePending(world, false)));
    }

    @Override
    public void onDisable() {
        if (applier != null) {
            applier.stop();
        }
        if (scanner != null) {
            scanner.stop();
        }
    }

    /** Déclare les permissions de paper-plugin.yml qui manquent (premier chargement à chaud). */
    private void declarePermissions() {
        PluginManager manager = getServer().getPluginManager();
        for (Permission permission : getPluginMeta().getPermissions()) {
            if (manager.getPermission(permission.getName()) == null) {
                manager.addPermission(permission);
            }
        }
    }

    private void readConfigOrJar() {
        try {
            config = FichierConfig.charger(this, "config.yml");
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().severe("config.yml illisible, valeurs par défaut utilisées : " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ zones

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        if (store != null) {
            queuePending(event.getWorld(), false);
        }
    }

    /**
     * Met en file les zones en attente de ce monde dont le biome est chargé.
     *
     * @param silent vrai pour un passage répété : les zones gardées ne sont pas signalées à chaque fois
     */
    void queuePending(World world, boolean silent) {
        for (Zone zone : store.pending()) {
            if (!world.getName().equals(zone.world()) || applier.isQueued(zone)) {
                continue;
            }
            Biome biome = loaded(zone.biome());
            if (biome == null) {
                if (!silent) {
                    getLogger().warning("Zone en attente non posée dans " + world.getName() + " : biome " + zone.biome() + " pas encore chargé.");
                }
                continue;
            }
            applier.enqueue(zone, world, biome, null);
        }
    }

    void markPainted(String biomeId) {
        painted.put(biomeId, System.currentTimeMillis());
    }

    long lastPainted(String biomeId) {
        return painted.getOrDefault(biomeId, 0L);
    }

    void scanFinished(RegionScanner.Result result, UUID requester, boolean console) {
        CommandSender sender = requester != null ? Bukkit.getPlayer(requester) : console ? Bukkit.getConsoleSender() : null;
        AdminCommand.reportScan(this, result, sender);
    }

    // ------------------------------------------------------------------ accès

    BiomeStore store() {
        return store;
    }

    YamlConfiguration config() {
        return config;
    }

    Messages messages() {
        return messages;
    }

    ZoneApplier applier() {
        return applier;
    }

    RegionScanner scanner() {
        return scanner;
    }

    void reloadConfigFiles() throws IOException, InvalidConfigurationException {
        config = FichierConfig.charger(this, "config.yml");
        messages.load();
    }

    static Registry<Biome> biomes() {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME);
    }

    /** Biome du registre du serveur, ou null s'il n'est pas (encore) chargé. */
    static Biome loaded(String id) {
        NamespacedKey key = NamespacedKey.fromString(id);
        return key == null ? null : biomes().get(key);
    }

    static String keyOf(Biome biome) {
        NamespacedKey key = biomes().getKey(biome);
        return key == null ? "?" : key.toString();
    }

    /** « nom (id) » si le biome a un nom, sinon l'identifiant. */
    String display(String id) {
        CustomBiome biome = store.get(id);
        return biome != null && biome.name != null ? biome.name + " (" + id + ")" : id;
    }

    /** Nom d'une couleur dans les messages (couleur-herbe, couleur-ciel... de messages.yml). */
    String colorName(CustomBiome.ColorType type) {
        return messages.get("couleur-" + type.label);
    }

    void send(CommandSender sender, String key, String... replacements) {
        String message = messages.get(key);
        if (message.isEmpty()) {
            return;
        }
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            message = message.replace(replacements[i], replacements[i + 1]);
        }
        sender.sendMessage(LegacyComponentSerializer.legacyAmpersand().deserialize(message));
    }
}
