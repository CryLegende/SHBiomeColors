package org.Cry_Legende.sHBiomeColors;

import com.google.gson.JsonObject;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import org.Cry_Legende.sHBiomeColors.CustomBiome.ColorType;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.stream.Collectors;

/**
 * /shbiomecolors et ses sous-commandes.
 */
final class AdminCommand implements BasicCommand {

    /** Sous-commandes, dans l'ordre d'affichage. */
    private static final List<String> SUBCOMMANDS = List.of("set", "get", "list", "info", "pending", "name", "scan", "remove", "reload");
    private static final String ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789_-";

    private final SHBiomeColors plugin;
    private final Random random = new SecureRandom();

    AdminCommand(SHBiomeColors plugin) {
        this.plugin = plugin;
    }

    private List<String> usable(CommandSender sender) {
        List<String> usable = new ArrayList<>();
        for (String sub : SUBCOMMANDS) {
            if (sender.hasPermission("shbiomecolors.admin." + sub)) {
                usable.add(sub);
            }
        }
        return usable;
    }

    // Visible dès qu'une sous-commande est permise : un délégué qui n'a qu'admin.reload doit y accéder
    @Override
    public boolean canUse(CommandSender sender) {
        return !usable(sender).isEmpty();
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        List<String> usable = usable(sender);
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        if (!usable.contains(sub)) {
            plugin.send(sender, "usage", "{sous-commandes}", String.join("|", usable));
            return;
        }
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        switch (sub) {
            case "set" -> set(sender, rest);
            case "get" -> get(sender);
            case "list" -> list(sender);
            case "info" -> info(sender, rest);
            case "pending" -> pending(sender);
            case "name" -> name(sender, rest);
            case "scan" -> {
                if (!plugin.scanner().start(sender)) {
                    plugin.send(sender, "scan-deja");
                }
            }
            case "remove" -> remove(sender, rest);
            default -> reload(sender);
        }
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        int index = Math.max(0, args.length - 1);
        String typed = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        if (index == 0) {
            return filter(usable(sender), typed);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (!sender.hasPermission("shbiomecolors.admin." + sub)) {
            return List.of();
        }
        return switch (sub) {
            case "set" -> switch (index) {
                case 1 -> filter(Arrays.stream(ColorType.values()).map(t -> t.argument).toList(), typed);
                case 2 -> filter(List.of("#", "default"), typed);
                case 3 -> filter(biomeNames(), typed);
                default -> List.of();
            };
            case "info", "name", "remove" -> index == 1 ? filter(biomeNames(), typed) : List.of();
            default -> List.of();
        };
    }

    private static List<String> filter(Collection<String> values, String typed) {
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(typed)).toList();
    }

    /** Noms lisibles puis identifiants. */
    private List<String> biomeNames() {
        List<String> names = new ArrayList<>();
        List<CustomBiome> all = plugin.store().all();
        all.stream().filter(b -> b.name != null).forEach(b -> names.add(b.name));
        all.forEach(b -> names.add(b.id));
        return names;
    }

    // ------------------------------------------------------------------ set

    private void set(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.send(sender, "usage-set");
            return;
        }
        ColorType type = ColorType.fromArgument(args[0]);
        if (type == null) {
            plugin.send(sender, "type-invalide");
            return;
        }
        int color;
        try {
            color = CustomBiome.parse(args[1]);
        } catch (IllegalArgumentException e) {
            plugin.send(sender, "couleur-invalide");
            return;
        }
        String biomeArg = args.length >= 3 ? args[2] : null;
        CustomBiome existing = biomeArg != null ? plugin.store().find(biomeArg) : null;
        String newId = null;
        if (biomeArg != null && existing == null) {
            newId = normalizeId(biomeArg);
            if (newId == null) {
                plugin.send(sender, "id-invalide");
                return;
            }
        }
        if (!(sender instanceof Player player)) {
            if (existing == null) {
                plugin.send(sender, biomeArg == null ? "console-biome-requis" : "inconnu", "{biome}", String.valueOf(biomeArg));
                return;
            }
            recolor(sender, existing, type, color);
            return;
        }

        Zone zone = selection(player);
        if (zone == null) {
            return;
        }
        CustomBiome biome;
        if (existing != null) {
            biome = recolor(sender, existing, type, color);
        } else {
            biome = create(player, zone, newId != null ? newId : randomId(), type, color);
        }
        if (biome == null) {
            return;
        }
        paint(player, zone.withBiome(biome.id), biome.id);
    }

    /** Change une couleur d'un biome existant ; null si l'enregistrement a échoué. */
    private CustomBiome recolor(CommandSender sender, CustomBiome existing, ColorType type, int color) {
        CustomBiome biome = existing.copy();
        biome.set(type, color);
        if (!commit(sender, biome, null)) {
            return null;
        }
        plugin.send(sender, "modifie", "{biome}", plugin.display(biome.id), "{couleur}", plugin.colorName(type), "{valeur}", CustomBiome.hex(color));
        plugin.send(sender, "redemarrage");
        return biome;
    }

    /**
     * Nouveau biome : toutes les propriétés du biome au centre de la zone, seule la couleur demandée change.
     */
    private CustomBiome create(Player player, Zone zone, String id, ColorType type, int color) {
        World world = player.getWorld();
        String baseId = SHBiomeColors.keyOf(world.getBiome((zone.minX() + zone.maxX()) >> 1, (zone.minY() + zone.maxY()) >> 1,
            (zone.minZ() + zone.maxZ()) >> 1));
        CustomBiome base = plugin.store().get(baseId);
        JsonObject template = base != null ? plugin.store().template(baseId) : BiomeJson.gameBiome(baseId);
        if (template == null) {
            plugin.send(player, "base-introuvable", "{base}", baseId);
            template = BiomeJson.fallbackTemplate();
        }
        CustomBiome biome = new CustomBiome(id);
        biome.base = baseId;
        biome.setColors(base != null ? base.colors() : BiomeJson.colors(template));
        biome.set(type, color);
        if (!commit(player, biome, template)) {
            return null;
        }
        plugin.send(player, "cree", "{biome}", id, "{base}", baseId, "{couleur}", plugin.colorName(type), "{valeur}", CustomBiome.hex(color));
        plugin.send(player, "redemarrage");
        return biome;
    }

    private boolean commit(CommandSender sender, CustomBiome biome, JsonObject template) {
        try {
            plugin.store().commit(biome, template);
        } catch (IOException e) {
            plugin.getLogger().severe("Enregistrement de " + biome.id + " impossible : " + e.getMessage());
            plugin.send(sender, "erreur-enregistrement", "{erreur}", String.valueOf(e.getMessage()));
            return false;
        }
        if (plugin.sync() != null) {
            plugin.sync().publish(biome);
        }
        return true;
    }

    /** La zone reçoit le biome tout de suite s'il est chargé, sinon au prochain démarrage. */
    private void paint(Player player, Zone zone, String id) {
        try {
            plugin.store().addPending(zone);
        } catch (IOException e) {
            plugin.getLogger().severe("Zone non enregistrée dans en-attente.yml : " + e.getMessage());
            plugin.send(player, "erreur-enregistrement", "{erreur}", String.valueOf(e.getMessage()));
            return;
        }
        Biome loaded = SHBiomeColors.loaded(id);
        if (loaded == null) {
            plugin.send(player, "pose-attente", "{biome}", plugin.display(id));
            return;
        }
        int before = plugin.applier().enqueue(zone, player.getWorld(), loaded, player);
        plugin.send(player, "pose-file", "{biome}", plugin.display(id), "{chunks}", String.valueOf(zone.chunkCount()),
            "{avant}", String.valueOf(before));
    }

    /** Sélection du joueur, vérifiée ; son biome est fixé ensuite par {@link Zone#withBiome}. */
    private Zone selection(Player player) {
        if (!Bukkit.getPluginManager().isPluginEnabled("FastAsyncWorldEdit") && !Bukkit.getPluginManager().isPluginEnabled("WorldEdit")) {
            plugin.send(player, "worldedit-absent");
            return null;
        }
        int[] box = WorldEditHook.selection(player);
        if (box == null) {
            plugin.send(player, "selection-requise");
            return null;
        }
        Zone zone = new Zone(player.getWorld().getName(), "", box[0], box[1], box[2], box[3], box[4], box[5]);
        long max = plugin.config().getLong("volume-max", 8_000_000L);
        if (zone.volume() > max) {
            plugin.send(player, "selection-trop-grande", "{volume}", String.valueOf(zone.volume()), "{max}", String.valueOf(max));
            return null;
        }
        String[] refusal = plugin.hostRefusal(player.getWorld(), zone);
        if (refusal != null) {
            plugin.send(player, refusal[0], Arrays.copyOfRange(refusal, 1, refusal.length));
            return null;
        }
        return zone;
    }

    /** "rouge" devient "cbc:rouge" ; null si l'identifiant est invalide. */
    private static String normalizeId(String raw) {
        String id = raw.toLowerCase(Locale.ROOT);
        if (!id.contains(":")) {
            id = CustomBiome.NAMESPACE + ":" + id;
        }
        return CustomBiome.isValidId(id) ? id : null;
    }

    private String randomId() {
        int length = Math.max(4, plugin.config().getInt("identifiant-longueur", 8));
        String id;
        do {
            StringBuilder sb = new StringBuilder(CustomBiome.NAMESPACE).append(':');
            for (int i = 0; i < length; i++) {
                sb.append(ID_CHARS.charAt(random.nextInt(ID_CHARS.length())));
            }
            id = sb.toString();
        } while (plugin.store().get(id) != null || SHBiomeColors.loaded(id) != null);
        return id;
    }

    // ------------------------------------------------------------------ get, list, info, pending

    private void get(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            plugin.send(sender, "joueur-seulement");
            return;
        }
        String id = SHBiomeColors.keyOf(player.getLocation().getBlock().getBiome());
        CustomBiome custom = plugin.store().get(id);
        int[] colors;
        if (custom != null) {
            plugin.send(player, "get-biome", "{biome}", plugin.display(id));
            colors = custom.colors();
        } else {
            JsonObject json = BiomeJson.gameBiome(id);
            if (json == null) {
                plugin.send(player, "get-jeu-inconnu", "{biome}", id);
                return;
            }
            plugin.send(player, "get-jeu", "{biome}", id);
            colors = BiomeJson.colors(json);
        }
        for (ColorType type : ColorType.values()) {
            plugin.send(player, "ligne-couleur", "{couleur}", plugin.colorName(type), "{valeur}", CustomBiome.hex(colors[type.ordinal()]));
        }
    }

    private void list(CommandSender sender) {
        List<CustomBiome> all = plugin.store().all();
        if (all.isEmpty()) {
            plugin.send(sender, "liste-vide");
            return;
        }
        String names = all.stream().map(b -> plugin.display(b.id)).collect(Collectors.joining("&7, &e"));
        plugin.send(sender, "liste", "{nombre}", String.valueOf(all.size()), "{biomes}", names);
    }

    private void info(CommandSender sender, String[] args) {
        if (args.length < 1) {
            plugin.send(sender, "usage-info");
            return;
        }
        CustomBiome biome = plugin.store().find(args[0]);
        if (biome == null) {
            plugin.send(sender, "inconnu", "{biome}", args[0]);
            return;
        }
        plugin.send(sender, "info-entete", "{biome}", biome.id);
        if (biome.name != null) {
            plugin.send(sender, "info-nom", "{nom}", biome.name);
        }
        if (biome.base != null) {
            plugin.send(sender, "info-base", "{base}", biome.base);
        }
        for (ColorType type : ColorType.values()) {
            plugin.send(sender, "ligne-couleur", "{couleur}", plugin.colorName(type), "{valeur}", CustomBiome.hex(biome.get(type)));
        }
        plugin.send(sender, SHBiomeColors.loaded(biome.id) != null ? "info-charge" : "info-redemarrage");
        long zones = plugin.store().pending().stream().filter(z -> z.biome().equals(biome.id)).count();
        if (zones > 0) {
            plugin.send(sender, "info-zones", "{nombre}", String.valueOf(zones));
        }
        RegionScanner.Result scan = plugin.scanner().last();
        if (scan == null) {
            plugin.send(sender, "info-scan-aucun");
        } else {
            RegionScanner.Usage usage = scan.of(biome.id);
            plugin.send(sender, "info-scan", "{minutes}", String.valueOf((System.currentTimeMillis() - scan.finished()) / 60_000),
                "{chunks}", String.valueOf(usage.chunks()), "{mondes}", places(usage));
        }
    }

    /** « (superiorworld 12, spawn 3 ; ex. superiorworld 1208 -536) » ou rien. */
    private static String places(RegionScanner.Usage usage) {
        if (usage.chunks() == 0) {
            return "";
        }
        String worlds = usage.perWorld().entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).collect(Collectors.joining(", "));
        String examples = usage.examples().isEmpty() ? "" : " ; ex. " + String.join(", ", usage.examples());
        return "(" + worlds + examples + ")";
    }

    private void pending(CommandSender sender) {
        List<Zone> zones = plugin.store().pending();
        ZoneApplier.Job job = plugin.applier().current();
        if (zones.isEmpty() && job == null) {
            plugin.send(sender, "pending-vide");
            return;
        }
        plugin.send(sender, "pending-entete", "{nombre}", String.valueOf(zones.size()));
        for (Zone zone : zones) {
            plugin.send(sender, "pending-ligne", "{monde}", zone.world(), "{biome}", plugin.display(zone.biome()),
                "{min}", zone.minX() + " " + zone.minY() + " " + zone.minZ(), "{max}", zone.maxX() + " " + zone.maxY() + " " + zone.maxZ());
        }
        if (job != null) {
            plugin.send(sender, "pending-en-cours", "{biome}", plugin.display(job.zone.biome()), "{pourcent}", String.valueOf(job.percent()),
                "{faits}", String.valueOf(job.chunksDone), "{chunks}", String.valueOf(job.totalChunks), "{file}", String.valueOf(plugin.applier().queued()));
        }
    }

    // ------------------------------------------------------------------ name, remove, scan

    private void name(CommandSender sender, String[] args) {
        if (args.length < 2) {
            plugin.send(sender, "usage-name");
            return;
        }
        CustomBiome biome = plugin.store().find(args[0]);
        if (biome == null) {
            plugin.send(sender, "inconnu", "{biome}", args[0]);
            return;
        }
        String name = args[1];
        if (!CustomBiome.isValidName(name)) {
            plugin.send(sender, "nom-invalide");
            return;
        }
        CustomBiome other = plugin.store().find(name);
        if (other != null && !other.id.equals(biome.id)) {
            plugin.send(sender, "nom-pris", "{nom}", name, "{biome}", other.id);
            return;
        }
        try {
            plugin.store().rename(biome.id, name);
        } catch (IOException e) {
            plugin.getLogger().severe("Nom de " + biome.id + " non enregistré : " + e.getMessage());
            plugin.send(sender, "erreur-enregistrement", "{erreur}", String.valueOf(e.getMessage()));
            return;
        }
        plugin.send(sender, "nom-fait", "{biome}", biome.id, "{nom}", name);
    }

    private void remove(CommandSender sender, String[] args) {
        if (args.length < 1) {
            plugin.send(sender, "usage-remove");
            return;
        }
        CustomBiome biome = plugin.store().find(args[0]);
        if (biome == null) {
            plugin.send(sender, "inconnu", "{biome}", args[0]);
            return;
        }
        if (plugin.applier().uses(biome.id) || plugin.store().pending().stream().anyMatch(z -> z.biome().equals(biome.id))) {
            plugin.send(sender, "remove-attente", "{biome}", plugin.display(biome.id));
            return;
        }
        RegionScanner.Result scan = plugin.scanner().last();
        long validity = Math.max(1, plugin.config().getLong("scan.validite-minutes", 30)) * 60_000L;
        if (scan == null || System.currentTimeMillis() - scan.finished() > validity || scan.started() <= plugin.lastPainted(biome.id)) {
            plugin.send(sender, "remove-scan-requis");
            return;
        }
        int chunks = scan.of(biome.id).chunks();
        if (chunks > 0) {
            plugin.send(sender, "remove-utilise", "{biome}", plugin.display(biome.id), "{chunks}", String.valueOf(chunks));
            return;
        }
        String shown = plugin.display(biome.id);
        try {
            plugin.store().remove(biome.id);
        } catch (IOException e) {
            plugin.getLogger().severe("Retrait de " + biome.id + " impossible : " + e.getMessage());
            plugin.send(sender, "erreur-enregistrement", "{erreur}", String.valueOf(e.getMessage()));
            return;
        }
        plugin.getLogger().info("Biome " + biome.id + " retiré par " + sender.getName() + " (aucun chunk au scan) : disparaît au prochain redémarrage.");
        plugin.send(sender, "remove-fait", "{biome}", shown);
    }

    /** Résumé d'un scan terminé, dans la console et pour celui qui l'a lancé. */
    static void reportScan(SHBiomeColors plugin, RegionScanner.Result result, CommandSender sender) {
        String seconds = String.valueOf((result.finished() - result.started()) / 1000);
        plugin.getLogger().info("Scan terminé en " + seconds + " s : " + result.files() + " fichiers, " + result.chunks() + " chunks lus, "
            + result.errors() + " illisibles, " + result.oldFormat() + " d'avant 1.18.");
        List<String> unused = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (CustomBiome biome : plugin.store().all()) {
            RegionScanner.Usage usage = result.of(biome.id);
            if (usage.chunks() == 0) {
                unused.add(plugin.display(biome.id));
            } else {
                lines.add(biome.id);
            }
            plugin.getLogger().info("  " + plugin.display(biome.id) + " : " + usage.chunks() + " chunks " + places(usage));
        }
        List<String> unknown = result.usage().keySet().stream().filter(id -> plugin.store().get(id) == null).toList();
        if (!unknown.isEmpty()) {
            plugin.getLogger().warning("Biomes trouvés dans les mondes mais absents de biomes.yml : " + String.join(", ", unknown));
        }
        if (sender == null) {
            return;
        }
        if (sender != Bukkit.getConsoleSender()) {
            plugin.send(sender, "scan-fin", "{secondes}", seconds, "{chunks}", String.valueOf(result.chunks()), "{erreurs}", String.valueOf(result.errors()));
            for (String id : lines) {
                RegionScanner.Usage usage = result.of(id);
                String worlds = usage.perWorld().entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).collect(Collectors.joining(", "));
                plugin.send(sender, "scan-ligne", "{biome}", plugin.display(id), "{chunks}", String.valueOf(usage.chunks()), "{mondes}", "(" + worlds + ")");
            }
            if (!unused.isEmpty()) {
                plugin.send(sender, "scan-inutilises", "{nombre}", String.valueOf(unused.size()), "{biomes}", String.join("&7, &e", unused));
            }
            if (!unknown.isEmpty()) {
                plugin.send(sender, "scan-inconnus", "{biomes}", String.join(", ", unknown));
            }
        }
    }

    // ------------------------------------------------------------------ reload

    /** Fichier invalide et cause (« fichier|cause »), ou null si config.yml et messages.yml se lisent. */
    private String checkFiles() {
        for (String name : new String[] {"config.yml", "messages.yml"}) {
            File file = new File(plugin.getDataFolder(), name);
            if (!file.exists()) {
                continue;
            }
            try {
                new YamlConfiguration().load(file);
            } catch (IOException | InvalidConfigurationException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                String text = String.valueOf(cause.getMessage()).replaceAll("\\s+", " ").trim();
                return name + "|" + (text.length() > 200 ? text.substring(0, 200) + "..." : text);
            }
        }
        return null;
    }

    /**
     * config.yml et messages.yml sont d'abord lus en mode strict, puis biomes.yml et en-attente.yml (lus avant de
     * toucher à l'état). Au moindre fichier invalide rien n'est remplacé. Les définitions du datapack qui changent
     * sont réécrites (effet au prochain démarrage) ; aucune n'est retirée.
     */
    private void reload(CommandSender sender) {
        String error = checkFiles();
        if (error == null) {
            try {
                plugin.store().load();
                int[] format = BiomeJson.serverPackFormat(Bukkit.getMinecraftVersion(), plugin.getLogger()::warning);
                plugin.store().writeDatapack(format);
            } catch (IOException e) {
                error = "biomes.yml|" + e.getMessage();
            }
        }
        if (error != null) {
            String[] parts = error.split("\\|", 2);
            plugin.getLogger().warning("Rechargement refusé, configuration précédente gardée (" + parts[0] + " : " + parts[1] + ").");
            plugin.send(sender, "reload-erreur", "{fichier}", parts[0], "{erreur}", parts[1]);
            return;
        }
        try {
            plugin.reloadConfigFiles();
        } catch (IOException | InvalidConfigurationException e) {
            plugin.getLogger().warning("Fichiers relus avec erreur : " + e.getMessage());
        }
        plugin.store().warnings.forEach(plugin.getLogger()::warning);
        plugin.scheduleZoneRetry();
        Bukkit.getWorlds().forEach(world -> plugin.queuePending(world, true));
        plugin.send(sender, "recharge", "{nombre}", String.valueOf(plugin.store().all().size()));
        plugin.send(sender, "recharge-reseau");
    }
}
