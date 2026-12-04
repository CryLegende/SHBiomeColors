package org.Cry_Legende.sHBiomeColors;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.Cry_Legende.sHBiomeColors.network.HostGuard;
import org.Cry_Legende.sHBiomeColors.network.ShNetworkLink;
import org.Cry_Legende.sHBiomeColors.network.SkyBridgeHostGuard;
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
import org.bukkit.scheduler.BukkitTask;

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
    private BukkitTask zoneRetryTask;
    // Mode réseau : null tant que SHNetwork (partage des biomes) ou SHSkyBridge (hôte des îles) n'est pas là
    private BiomeSync sync;
    private HostGuard hostGuard;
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
        // Après le démarrage complet : SHNetwork et SHSkyBridge sont actifs, tous les mondes sont là
        Bukkit.getScheduler().runTask(this, () -> {
            openNetwork();
            Bukkit.getWorlds().forEach(world -> queuePending(world, false));
        });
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

    /**
     * Mode réseau : seulement si reseau.actif et si SHNetwork / SHSkyBridge sont chargés. Sans eux rien ne change.
     */
    private void openNetwork() {
        if (!config.getBoolean("reseau.actif", true)) {
            return;
        }
        var plugins = Bukkit.getPluginManager();
        if (plugins.isPluginEnabled("SHNetwork")) {
            try {
                sync = new BiomeSync(getLogger(), store, ShNetworkLink.open(), Math.max(1, config.getInt("reseau.biomes-par-message", 50)));
                sync.start();
                // Laisse le temps au bus de se connecter avant d'annoncer nos biomes
                Bukkit.getScheduler().runTaskLater(this, () -> sync.hello(), Math.max(1, config.getLong("reseau.annonce-secondes", 10)) * 20L);
                getLogger().info("Mode réseau : les biomes sont partagés avec les autres serveurs.");
            } catch (LinkageError | RuntimeException e) {
                sync = null;
                getLogger().warning("SHNetwork présent mais inutilisable, biomes non partagés : " + e);
            }
        }
        if (plugins.isPluginEnabled("SHSkyBridge") && plugins.isPluginEnabled("SuperiorSkyblock2")) {
            try {
                hostGuard = SkyBridgeHostGuard.open();
                getLogger().info("Mode réseau : seules les zones des îles hébergées par ce serveur sont modifiées.");
                scheduleZoneRetry();
            } catch (LinkageError | RuntimeException e) {
                hostGuard = null;
                getLogger().warning("SHSkyBridge présent mais inutilisable, hôte des îles non vérifié : " + e);
            }
        }
    }

    /**
     * Mode réseau avec SHSkyBridge : relance périodique des zones en attente. Appelé à l'activation et au reload,
     * qui annule le timer précédent pour prendre le nouvel intervalle.
     */
    void scheduleZoneRetry() {
        if (zoneRetryTask != null) {
            zoneRetryTask.cancel();
            zoneRetryTask = null;
        }
        if (hostGuard == null) {
            return;
        }
        int interval = config.getInt("reseau.relecture-zones", 60);
        if (interval > 0) {
            long ticks = interval * 20L;
            zoneRetryTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
                if (!store.pending().isEmpty()) {
                    Bukkit.getWorlds().forEach(world -> queuePending(world, true));
                }
            }, ticks, ticks);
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
     * @param silent vrai pour les passages répétés du mode réseau : les zones gardées ne sont pas signalées à chaque fois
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
            if (hostedHere(world, zone, silent)) {
                applier.enqueue(zone, world, biome, null);
            }
        }
    }

    /**
     * Mode réseau : une zone en attente n'est posée que dans une île hébergée ici (ailleurs, ses chunks ne sont
     * pas à jour). Sinon elle reste en attente, intacte, et sera revue au prochain passage.
     */
    private boolean hostedHere(World world, Zone zone, boolean silent) {
        if (hostGuard == null) {
            return true;
        }
        HostGuard.Result result = hostGuard.check(world, zone.minX(), zone.minY(), zone.minZ(), zone.maxX(), zone.maxY(), zone.maxZ());
        if (result.kind() == HostGuard.Kind.LOCAL) {
            return true;
        }
        if (!silent) {
            String reason = switch (result.kind()) {
                case REMOTE -> "île hébergée par " + result.host();
                case MIXED -> "zone à cheval sur plusieurs serveurs";
                default -> "île introuvable pour l'instant";
            };
            getLogger().info("Zone en attente gardée dans " + world.getName() + " : " + reason + ".");
        }
        return false;
    }

    /** Mode réseau : null si la sélection peut être modifiée ici, sinon le message à envoyer (clé et valeurs). */
    String[] hostRefusal(World world, Zone zone) {
        if (hostGuard == null) {
            return null;
        }
        HostGuard.Result result = hostGuard.check(world, zone.minX(), zone.minY(), zone.minZ(), zone.maxX(), zone.maxY(), zone.maxZ());
        return switch (result.kind()) {
            case REMOTE -> new String[] {"ile-autre-serveur", "{serveur}", result.host()};
            case MIXED -> new String[] {"selection-plusieurs-serveurs"};
            default -> null;
        };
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

    BiomeSync sync() {
        return sync;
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
