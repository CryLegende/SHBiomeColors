package org.Cry_Legende.sHBiomeColors;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pavé de blocs d'un monde qui doit recevoir un biome (en-attente.yml).
 */
record Zone(String world, String biome, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    Zone withBiome(String id) {
        return new Zone(world, id, minX, minY, minZ, maxX, maxY, maxZ);
    }

    long volume() {
        return (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
    }

    int minChunkX() {
        return minX >> 4;
    }

    int maxChunkX() {
        return maxX >> 4;
    }

    int minChunkZ() {
        return minZ >> 4;
    }

    int maxChunkZ() {
        return maxZ >> 4;
    }

    long chunkCount() {
        return (long) (maxChunkX() - minChunkX() + 1) * (maxChunkZ() - minChunkZ() + 1);
    }

    Map<String, Object> toYaml() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("monde", world);
        map.put("biome", biome);
        map.put("min", List.of(minX, minY, minZ));
        map.put("max", List.of(maxX, maxY, maxZ));
        return map;
    }

    /** null si la zone est incomplète. */
    static Zone fromYaml(Map<?, ?> map) {
        if (!(map.get("min") instanceof List<?> min) || !(map.get("max") instanceof List<?> max) || min.size() != 3
            || max.size() != 3 || map.get("monde") == null || map.get("biome") == null) {
            return null;
        }
        try {
            return new Zone(String.valueOf(map.get("monde")), String.valueOf(map.get("biome")),
                num(min, 0), num(min, 1), num(min, 2), num(max, 0), num(max, 1), num(max, 2));
        } catch (ClassCastException e) {
            return null;
        }
    }

    private static int num(List<?> list, int index) {
        return ((Number) list.get(index)).intValue();
    }
}
