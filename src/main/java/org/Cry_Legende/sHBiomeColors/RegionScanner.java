package org.Cry_Legende.sHBiomeColors;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * /shbiomecolors scan : compte les chunks qui utilisent chaque biome qui n'est pas un biome du jeu.
 *
 * <p>Les fichiers de région sont lus hors du fil principal, en priorité basse et avec un débit plafonné : ceux des mondes
 * chargés, et tous ceux que le dossier du serveur contient (mondes pas chargés, mondes de fête rangés par un plugin). Un
 * biome utilisé là seulement passerait sinon pour inutile. Les chunks chargés en mémoire, qui peuvent être plus récents que
 * leur fichier, sont ensuite relus depuis le jeu, quelques-uns par tick.</p>
 */
final class RegionScanner {

    /** Utilisation d'un biome : chunks par monde et quelques positions (x z d'un bloc au centre du chunk). */
    record Usage(int chunks, Map<String, Integer> perWorld, List<String> examples) {
    }

    /** Résultat d'un scan terminé. {@code unread} : les premiers fichiers où quelque chose n'a pas pu être lu. */
    record Result(long started, long finished, Map<String, Usage> usage, int files, long chunks, int errors, int oldFormat,
                  List<String> unread) {

        Usage of(String id) {
            return usage.getOrDefault(id, new Usage(0, Map.of(), List.of()));
        }
    }

    /** Gros dossiers qui ne contiennent jamais de monde : pas parcourus. */
    private static final Set<String> SANS_REGION = Set.of("entities", "poi", "logs", "libraries", "cache", "versions", "playerdata");

    private final SHBiomeColors plugin;
    private volatile Result last;
    private volatile boolean running;
    private ExecutorService executor;
    private BukkitTask memoryTask;

    RegionScanner(SHBiomeColors plugin) {
        this.plugin = plugin;
    }

    Result last() {
        return last;
    }

    void stop() {
        running = false;
        if (memoryTask != null) {
            memoryTask.cancel();
            memoryTask = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    /** Lance un scan ; faux si un scan tourne déjà. */
    boolean start(CommandSender sender) {
        if (running) {
            return false;
        }
        running = true;
        UUID requester = sender instanceof Player player ? player.getUniqueId() : null;
        boolean console = !(sender instanceof Player);
        long started = System.currentTimeMillis();

        Map<String, Path> regions = new TreeMap<>();
        for (World world : Bukkit.getWorlds()) {
            regions.put(world.getName(), world.getWorldPath().resolve("region"));
        }
        Path server = plugin.getDataFolder().toPath().toAbsolutePath().normalize().getParent().getParent();
        int threads = Math.max(1, plugin.config().getInt("scan.fils", 1));
        long bytesPerSecond = Math.max(1, plugin.config().getLong("scan.mo-par-seconde", 40)) * 1024L * 1024L;
        long progressMillis = Math.max(1, plugin.config().getLong("scan.avancement-secondes", 30)) * 1000L;
        AtomicInteger seq = new AtomicInteger();
        executor = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "SHBiomeColors-scan-" + seq.incrementAndGet());
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        });
        ExecutorService pool = executor;

        // monde → chunk → biomes autres que ceux du jeu (seuls les chunks concernés sont gardés)
        Map<String, Map<Long, Set<String>>> found = new ConcurrentHashMap<>();
        AtomicInteger files = new AtomicInteger();
        AtomicLong chunks = new AtomicLong();
        AtomicInteger errors = new AtomicInteger();
        AtomicInteger oldFormat = new AtomicInteger();
        List<String> unread = Collections.synchronizedList(new ArrayList<>());
        Thread.ofPlatform().daemon().name("SHBiomeColors-scan").priority(Thread.MIN_PRIORITY).start(() -> {
            List<Path[]> todo = new ArrayList<>();
            try {
                addStored(server, regions);
            } catch (IOException e) {
                failed(errors, unread, server, e.getMessage());
            }
            for (Map.Entry<String, Path> entry : regions.entrySet()) {
                if (!Files.isDirectory(entry.getValue())) {
                    continue;
                }
                try (Stream<Path> list = Files.list(entry.getValue())) {
                    for (Path p : list.sorted().toList()) {
                        if (RegionReader.regionOf(p) != null) {
                            todo.add(new Path[] {Path.of(entry.getKey()), p});
                        } else if (RegionReader.otherFormat(p)) {
                            failed(errors, unread, p, "format de région inconnu");
                        }
                    }
                } catch (IOException e) {
                    failed(errors, unread, entry.getValue(), e.getMessage());
                }
            }
            sendLater(requester, console, "scan-debut", "{fichiers}", String.valueOf(todo.size()));
            RateLimiter limiter = new RateLimiter(bytesPerSecond);
            long[] lastProgress = {System.currentTimeMillis()};
            List<Future<?>> futures = new ArrayList<>();
            for (Path[] item : todo) {
                futures.add(pool.submit(() -> {
                    if (!running) {
                        return;
                    }
                    String world = item[0].toString();
                    try {
                        limiter.acquire(Files.size(item[1]));
                        RegionReader.Counts counts = RegionReader.read(item[1], (x, z, biomes) -> {
                            Set<String> custom = custom(biomes);
                            if (!custom.isEmpty()) {
                                found.computeIfAbsent(world, w -> new ConcurrentHashMap<>()).put(key(x, z), custom);
                            }
                        });
                        chunks.addAndGet(counts.chunks);
                        oldFormat.addAndGet(counts.oldFormat);
                        if (counts.errors > 0) {
                            failed(errors, unread, item[1], counts.errors + " chunk(s)");
                            errors.addAndGet(counts.errors - 1);
                        }
                    } catch (IOException e) {
                        failed(errors, unread, item[1], e.getMessage());
                    }
                    int done = files.incrementAndGet();
                    long now = System.currentTimeMillis();
                    synchronized (lastProgress) {
                        if (now - lastProgress[0] >= progressMillis) {
                            lastProgress[0] = now;
                            sendLater(requester, console, "scan-avancement", "{faits}", String.valueOf(done), "{fichiers}", String.valueOf(todo.size()));
                        }
                    }
                }));
            }
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (Exception e) {
                    if (!running) {
                        return;
                    }
                }
            }
            if (!running) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> scanMemory(found, pool, () -> finish(requester, console, started, found,
                files.get(), chunks.get(), errors.get(), oldFormat.get(), List.copyOf(unread))));
        });
        return true;
    }

    /** Ce qui n'a pas pu être lu : compté, et les premiers sont nommés. */
    private static void failed(AtomicInteger errors, List<String> unread, Path file, String why) {
        errors.incrementAndGet();
        if (unread.size() < 5) {
            unread.add(file + " (" + why + ")");
        }
    }

    /**
     * Ajoute les dossiers « region » du dossier du serveur qui ne sont pas à un monde chargé, sous leur chemin depuis ce dossier
     * ({@code spawn/dimensions/minecraft/christmas}).
     */
    static void addStored(Path server, Map<String, Path> regions) throws IOException {
        Set<Path> known = new HashSet<>();
        regions.values().forEach(p -> known.add(p.toAbsolutePath().normalize()));
        Files.walkFileTree(server, Set.of(), 9, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                String name = String.valueOf(dir.getFileName());
                if (name.equals("region")) {
                    if (!known.contains(dir.toAbsolutePath().normalize())) {
                        regions.put(server.relativize(dir.getParent()).toString().replace('\\', '/'), dir);
                    }
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return SANS_REGION.contains(name) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Relit les chunks chargés, quelques-uns par tick ; leurs biomes remplacent ceux lus dans les fichiers. */
    private void scanMemory(Map<String, Map<Long, Set<String>>> found, ExecutorService pool, Runnable then) {
        Deque<Chunk> chunks = new ArrayDeque<>();
        for (World world : Bukkit.getWorlds()) {
            Collections.addAll(chunks, world.getLoadedChunks());
        }
        int perTick = Math.max(1, plugin.config().getInt("scan.chunks-charges-par-tick", 50));
        List<Future<?>> futures = new ArrayList<>();
        memoryTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!running) {
                return;
            }
            for (int i = 0; i < perTick && !chunks.isEmpty(); i++) {
                Chunk chunk = chunks.poll();
                if (!chunk.isLoaded()) {
                    continue;
                }
                World world = chunk.getWorld();
                ChunkSnapshot snapshot = chunk.getChunkSnapshot(false, true, false);
                int minY = world.getMinHeight();
                int maxY = world.getMaxHeight();
                String name = world.getName();
                futures.add(pool.submit(() -> {
                    Set<String> custom = custom(biomesOf(snapshot, minY, maxY));
                    Map<Long, Set<String>> map = found.computeIfAbsent(name, w -> new ConcurrentHashMap<>());
                    long key = key(snapshot.getX(), snapshot.getZ());
                    if (custom.isEmpty()) {
                        map.remove(key);
                    } else {
                        map.put(key, custom);
                    }
                }));
            }
            if (chunks.isEmpty()) {
                memoryTask.cancel();
                memoryTask = null;
                Thread.ofPlatform().daemon().start(() -> {
                    for (Future<?> future : futures) {
                        try {
                            future.get();
                        } catch (Exception ignored) {
                            // arrêt du scan
                        }
                    }
                    if (running) {
                        Bukkit.getScheduler().runTask(plugin, then);
                    }
                });
            }
        }, 1L, 1L);
    }

    private static Set<String> biomesOf(ChunkSnapshot snapshot, int minY, int maxY) {
        Registry<Biome> registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME);
        Set<Biome> seen = new HashSet<>();
        for (int x = 0; x < 16; x += 4) {
            for (int z = 0; z < 16; z += 4) {
                for (int y = minY; y < maxY; y += 4) {
                    seen.add(snapshot.getBiome(x, y, z));
                }
            }
        }
        Set<String> ids = new HashSet<>();
        for (Biome biome : seen) {
            NamespacedKey key = registry.getKey(biome);
            if (key != null) {
                ids.add(key.toString());
            }
        }
        return ids;
    }

    private static Set<String> custom(Set<String> biomes) {
        Set<String> custom = new HashSet<>();
        for (String id : biomes) {
            if (!id.startsWith("minecraft:")) {
                custom.add(id);
            }
        }
        return custom;
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private void finish(UUID requester, boolean console, long started, Map<String, Map<Long, Set<String>>> found,
                        int files, long chunks, int errors, int oldFormat, List<String> unread) {
        executor.shutdown();
        executor = null;
        int examples = Math.max(0, plugin.config().getInt("scan.exemples", 3));
        Map<String, int[]> counts = new TreeMap<>();
        Map<String, Map<String, Integer>> perWorld = new TreeMap<>();
        Map<String, List<String>> places = new TreeMap<>();
        for (Map.Entry<String, Map<Long, Set<String>>> world : new TreeMap<>(found).entrySet()) {
            for (Map.Entry<Long, Set<String>> chunk : world.getValue().entrySet()) {
                int x = (int) (chunk.getKey() >> 32);
                int z = (int) (long) chunk.getKey();
                for (String id : chunk.getValue()) {
                    counts.computeIfAbsent(id, k -> new int[1])[0]++;
                    perWorld.computeIfAbsent(id, k -> new TreeMap<>()).merge(world.getKey(), 1, Integer::sum);
                    List<String> list = places.computeIfAbsent(id, k -> new ArrayList<>());
                    if (list.size() < examples) {
                        list.add(world.getKey() + " " + ((x << 4) + 8) + " " + ((z << 4) + 8));
                    }
                }
            }
        }
        Map<String, Usage> usage = new TreeMap<>();
        counts.forEach((id, count) -> usage.put(id, new Usage(count[0], perWorld.get(id), places.get(id))));
        last = new Result(started, System.currentTimeMillis(), usage, files, chunks, errors, oldFormat, unread);
        running = false;
        plugin.scanFinished(last, requester, console);
    }

    private void sendLater(UUID requester, boolean console, String key, String... replacements) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            CommandSender sender = requester != null ? Bukkit.getPlayer(requester) : console ? Bukkit.getConsoleSender() : null;
            if (sender != null) {
                plugin.send(sender, key, replacements);
            }
        });
    }

    /** Débit de lecture plafonné, partagé par les fils du scan. */
    private static final class RateLimiter {
        private final long bytesPerSecond;
        private long nextFree = System.nanoTime();

        RateLimiter(long bytesPerSecond) {
            this.bytesPerSecond = bytesPerSecond;
        }

        void acquire(long bytes) {
            long wait;
            synchronized (this) {
                long now = System.nanoTime();
                long start = Math.max(now, nextFree);
                nextFree = start + bytes * 1_000_000_000L / bytesPerSecond;
                wait = start - now;
            }
            if (wait > 0) {
                try {
                    Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
