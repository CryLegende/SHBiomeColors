package org.Cry_Legende.sHBiomeColors;

import net.kyori.adventure.text.TranslatableComponent;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.GameRules;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Pose des zones, une à la fois, chunk par chunk, étalée sur plusieurs ticks.
 *
 * <p>Les chunks sont chargés sans bloquer et gardés chargés le temps de leur pose. Dans chaque chunk, seules les
 * cellules (cubes de 4x4x4) qui n'ont pas encore le biome sont changées ; la dernière l'est par la commande du
 * jeu /fillbiome, qui renvoie aux joueurs les biomes du chunk seuls, comme pour une pose à la main. Si elle
 * échoue, le chunk entier est renvoyé.</p>
 *
 * <p>Une zone reste dans en-attente.yml jusqu'à la fin de sa pose : un arrêt du serveur en cours de route la
 * reprend au démarrage suivant, les cellules déjà posées étant sautées.</p>
 */
final class ZoneApplier {

    private final SHBiomeColors plugin;
    private final Deque<Job> queue = new ArrayDeque<>();
    private Job current;
    private BukkitTask task;

    ZoneApplier(SHBiomeColors plugin) {
        this.plugin = plugin;
    }

    /** Une pose en cours ou en file. */
    final class Job {
        final Zone zone;
        final World world;
        final Biome biome;
        final UUID requester;
        final boolean console;
        final int chunksX;
        final long totalChunks;
        long nextIndex;
        long chunksDone;
        long chunksFailed;
        long cells;
        int biomePackets;
        int fullResends;
        long started;
        long lastProgress;
        long maxTickNanos;
        final Map<Long, Chunk> ready = new LinkedHashMap<>();
        final Set<Long> loading = new HashSet<>();

        Job(Zone zone, World world, Biome biome, CommandSender requester) {
            this.zone = zone;
            this.world = world;
            this.biome = biome;
            this.requester = requester instanceof Player player ? player.getUniqueId() : null;
            this.console = requester != null && !(requester instanceof Player);
            this.chunksX = zone.maxChunkX() - zone.minChunkX() + 1;
            this.totalChunks = zone.chunkCount();
        }

        int percent() {
            return totalChunks == 0 ? 100 : (int) (chunksDone * 100 / totalChunks);
        }
    }

    // ------------------------------------------------------------------ file

    /** @return nombre de poses avant celle-ci */
    int enqueue(Zone zone, World world, Biome biome, CommandSender requester) {
        int before = queue.size() + (current != null ? 1 : 0);
        queue.add(new Job(zone, world, biome, requester));
        start();
        return before;
    }

    boolean isQueued(Zone zone) {
        if (current != null && current.zone.equals(zone)) {
            return true;
        }
        for (Job job : queue) {
            if (job.zone.equals(zone)) {
                return true;
            }
        }
        return false;
    }

    /** Vrai si une pose de ce biome est en cours ou en file. */
    boolean uses(String biomeId) {
        if (current != null && current.zone.biome().equals(biomeId)) {
            return true;
        }
        return queue.stream().anyMatch(job -> job.zone.biome().equals(biomeId));
    }

    Job current() {
        return current;
    }

    int queued() {
        return queue.size();
    }

    private void start() {
        if (task == null) {
            task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        }
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (current != null) {
            release(current);
        }
        current = null;
        queue.clear();
    }

    private void release(Job job) {
        for (Chunk chunk : job.ready.values()) {
            chunk.removePluginChunkTicket(plugin);
        }
        job.ready.clear();
    }

    // ------------------------------------------------------------------ travail par tick

    private void tick() {
        long start = System.nanoTime();
        if (current == null) {
            current = queue.poll();
            if (current == null) {
                task.cancel();
                task = null;
                return;
            }
            begin(current);
        }
        Job job = current;
        requestChunks(job);
        int budget = Math.max(64, plugin.config().getInt("pose.cellules-par-tick", 2048));
        long deadline = start + (long) (Math.max(0.5, plugin.config().getDouble("pose.ms-par-tick", 3)) * 1_000_000L);
        int used = 0;
        Iterator<Map.Entry<Long, Chunk>> it = job.ready.entrySet().iterator();
        while (it.hasNext() && used < budget && System.nanoTime() < deadline) {
            Map.Entry<Long, Chunk> entry = it.next();
            it.remove();
            Chunk chunk = entry.getValue();
            used += applyChunk(job, chunk.getX(), chunk.getZ());
            chunk.removePluginChunkTicket(plugin);
            job.chunksDone++;
        }
        job.maxTickNanos = Math.max(job.maxTickNanos, System.nanoTime() - start);
        progress(job);
        if (job.chunksDone >= job.totalChunks) {
            finish(job);
            current = null;
        }
    }

    private void begin(Job job) {
        job.started = System.currentTimeMillis();
        job.lastProgress = job.started;
        plugin.getLogger().info("Pose de " + job.zone.biome() + " dans " + job.world.getName() + " : " + job.totalChunks
            + " chunks (" + job.zone.minX() + " " + job.zone.minY() + " " + job.zone.minZ() + " à " + job.zone.maxX() + " "
            + job.zone.maxY() + " " + job.zone.maxZ() + ").");
    }

    /** Demande sans bloquer les chunks suivants, dans la limite des chargements simultanés. */
    private void requestChunks(Job job) {
        int max = Math.max(1, plugin.config().getInt("pose.chargements-simultanes", 8));
        while (job.nextIndex < job.totalChunks && job.loading.size() + job.ready.size() < max) {
            long index = job.nextIndex++;
            int cx = job.zone.minChunkX() + (int) (index % job.chunksX);
            int cz = job.zone.minChunkZ() + (int) (index / job.chunksX);
            long key = index;
            if (job.world.isChunkLoaded(cx, cz)) {
                Chunk chunk = job.world.getChunkAt(cx, cz);
                chunk.addPluginChunkTicket(plugin);
                job.ready.put(key, chunk);
                continue;
            }
            job.loading.add(key);
            job.world.getChunkAtAsync(cx, cz, true).whenComplete((chunk, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
                job.loading.remove(key);
                if (job != current) {
                    return;
                }
                if (chunk == null) {
                    plugin.getLogger().warning("Chunk " + cx + " " + cz + " de " + job.world.getName() + " non chargé : "
                        + (error != null ? error : "introuvable") + ".");
                    job.chunksDone++;
                    job.chunksFailed++;
                    return;
                }
                chunk.addPluginChunkTicket(plugin);
                job.ready.put(key, chunk);
            }));
        }
    }

    /**
     * Pose le biome dans la part de la zone qui tombe dans ce chunk.
     *
     * @return nombre de cellules examinées
     */
    private int applyChunk(Job job, int cx, int cz) {
        Zone zone = job.zone;
        World world = job.world;
        int x0 = Math.max(zone.minX(), cx << 4) >> 2;
        int x1 = Math.min(zone.maxX(), (cx << 4) + 15) >> 2;
        int z0 = Math.max(zone.minZ(), cz << 4) >> 2;
        int z1 = Math.min(zone.maxZ(), (cz << 4) + 15) >> 2;
        int y0 = Math.max(zone.minY(), world.getMinHeight()) >> 2;
        int y1 = Math.min(zone.maxY(), world.getMaxHeight() - 1) >> 2;
        List<int[]> changes = new ArrayList<>();
        int seen = 0;
        for (int qx = x0; qx <= x1; qx++) {
            for (int qz = z0; qz <= z1; qz++) {
                for (int qy = y0; qy <= y1; qy++) {
                    seen++;
                    if (!job.biome.equals(world.getBiome(qx << 2, qy << 2, qz << 2))) {
                        changes.add(new int[] {qx << 2, qy << 2, qz << 2});
                    }
                }
            }
        }
        if (changes.isEmpty()) {
            return seen;
        }
        for (int i = 0; i < changes.size() - 1; i++) {
            int[] cell = changes.get(i);
            world.setBiome(cell[0], cell[1], cell[2], job.biome);
        }
        int[] last = changes.getLast();
        if (fillBiome(world, last, job.zone.biome())) {
            job.biomePackets++;
        } else {
            world.setBiome(last[0], last[1], last[2], job.biome);
            world.refreshChunk(cx, cz);
            job.fullResends++;
        }
        job.cells += changes.size();
        return seen;
    }

    /**
     * /fillbiome du jeu sur une seule cellule : il la change et renvoie aux joueurs les biomes du chunk. Les retours
     * de la commande restent ici (rien dans la console ni chez les opérateurs).
     */
    private boolean fillBiome(World world, int[] cell, String biomeId) {
        Integer limit = world.getGameRuleValue(GameRules.MAX_BLOCK_MODIFICATIONS);
        if (limit == null || limit < 64) {
            return false;
        }
        boolean[] success = {false};
        CommandSender sender = Bukkit.createCommandSender(message -> {
            if (message instanceof TranslatableComponent translatable && translatable.key().startsWith("commands.fillbiome.success")) {
                success[0] = true;
            }
        });
        String command = "minecraft:execute in " + world.getKey() + " run fillbiome " + cell[0] + " " + cell[1] + " " + cell[2] + " "
            + (cell[0] + 3) + " " + (cell[1] + 3) + " " + (cell[2] + 3) + " " + biomeId;
        try {
            Bukkit.dispatchCommand(sender, command);
        } catch (RuntimeException e) {
            return false;
        }
        return success[0];
    }

    private void progress(Job job) {
        long interval = Math.max(1, plugin.config().getLong("pose.avancement-secondes", 5)) * 1000L;
        long now = System.currentTimeMillis();
        if (now - job.lastProgress < interval || job.chunksDone >= job.totalChunks) {
            return;
        }
        job.lastProgress = now;
        CommandSender sender = requester(job);
        if (sender != null) {
            plugin.send(sender, "pose-avancement", "{biome}", plugin.display(job.zone.biome()), "{pourcent}", String.valueOf(job.percent()),
                "{faits}", String.valueOf(job.chunksDone), "{chunks}", String.valueOf(job.totalChunks));
        }
    }

    private CommandSender requester(Job job) {
        if (job.requester != null) {
            return Bukkit.getPlayer(job.requester);
        }
        return job.console ? Bukkit.getConsoleSender() : null;
    }

    private void finish(Job job) {
        release(job);
        long millis = System.currentTimeMillis() - job.started;
        if (job.chunksFailed > 0) {
            // Monde déchargé ou chunk illisible : la zone reste en attente, reprise au prochain démarrage
            plugin.getLogger().warning("Pose de " + job.zone.biome() + " incomplète (" + job.chunksFailed
                + " chunks non chargés) : la zone reste en attente.");
        } else {
            try {
                plugin.store().removePending(job.zone);
            } catch (IOException e) {
                plugin.getLogger().severe("Zone posée mais en-attente.yml non mis à jour (elle sera reposée au prochain démarrage) : " + e.getMessage());
            }
        }
        plugin.markPainted(job.zone.biome());
        plugin.getLogger().info(String.format(java.util.Locale.ROOT,
            "Pose de %s terminée : %d cellules changées dans %d chunks en %.1f s (travail max par tick %.2f ms, %d renvois de biomes, %d renvois de chunks entiers).",
            job.zone.biome(), job.cells, job.totalChunks, millis / 1000.0, job.maxTickNanos / 1e6, job.biomePackets, job.fullResends));
        CommandSender sender = requester(job);
        if (sender != null) {
            plugin.send(sender, "pose-fin", "{biome}", plugin.display(job.zone.biome()), "{cellules}", String.valueOf(job.cells),
                "{secondes}", String.format(java.util.Locale.ROOT, "%.1f", millis / 1000.0));
        }
    }
}
