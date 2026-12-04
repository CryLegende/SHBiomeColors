package org.Cry_Legende.sHBiomeColors;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.DeflaterOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RegionReaderTest {

    /** Chunk minimal : quelques balises à sauter, puis deux sections avec leur palette de biomes. */
    private static byte[] chunk(List<String> first, List<String> second) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(3);
            out.writeUTF("DataVersion");
            out.writeInt(5023);
            out.writeByte(12);
            out.writeUTF("Heightmaps");
            out.writeInt(2);
            out.writeLong(1);
            out.writeLong(2);
            out.writeByte(9);
            out.writeUTF("sections");
            out.writeByte(10);
            out.writeInt(2);
            for (List<String> palette : List.of(first, second)) {
                out.writeByte(10);
                out.writeUTF("block_states");
                out.writeByte(9);
                out.writeUTF("palette");
                out.writeByte(10);
                out.writeInt(1);
                out.writeByte(8);
                out.writeUTF("Name");
                out.writeUTF("minecraft:stone");
                out.writeByte(0);
                out.writeByte(0);
                out.writeByte(10);
                out.writeUTF("biomes");
                out.writeByte(9);
                out.writeUTF("palette");
                out.writeByte(8);
                out.writeInt(palette.size());
                for (String biome : palette) {
                    out.writeUTF(biome);
                }
                out.writeByte(12);
                out.writeUTF("data");
                out.writeInt(1);
                out.writeLong(0);
                out.writeByte(0);
                out.writeByte(0);
            }
            out.writeByte(0);
        }
        return bytes.toByteArray();
    }

    private static byte[] region(Map<Integer, byte[]> chunks) {
        int sectors = 2;
        Map<Integer, Integer> offsets = new HashMap<>();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (Map.Entry<Integer, byte[]> entry : chunks.entrySet()) {
            byte[] data = entry.getValue();
            int length = data.length + 1;
            int size = (length + 4 + 4095) / 4096;
            byte[] block = new byte[size * 4096];
            block[0] = (byte) (length >>> 24);
            block[1] = (byte) (length >>> 16);
            block[2] = (byte) (length >>> 8);
            block[3] = (byte) length;
            block[4] = 2;
            System.arraycopy(data, 0, block, 5, data.length);
            offsets.put(entry.getKey(), (sectors << 8) | size);
            sectors += size;
            body.writeBytes(block);
        }
        byte[] header = new byte[8192];
        offsets.forEach((index, location) -> {
            header[index * 4] = (byte) (location >>> 24);
            header[index * 4 + 1] = (byte) (location >>> 16);
            header[index * 4 + 2] = (byte) (location >>> 8);
            header[index * 4 + 3] = (byte) (int) location;
        });
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.writeBytes(header);
        all.writeBytes(body.toByteArray());
        return all.toByteArray();
    }

    @Test
    void readsTheBiomePalettesOfEveryChunk() throws IOException {
        byte[] region = region(Map.of(
            0, chunk(List.of("minecraft:plains"), List.of("cbc:0x2ovede", "minecraft:plains")),
            33, chunk(List.of("cbc:lagon"), List.of("minecraft:the_void"))));
        Map<String, Set<String>> seen = new HashMap<>();
        RegionReader.Counts counts = RegionReader.read(region, -1, 2, null, (x, z, biomes) -> seen.put(x + " " + z, biomes));
        assertEquals(2, counts.chunks);
        assertEquals(0, counts.errors);
        assertEquals(Set.of("minecraft:plains", "cbc:0x2ovede"), seen.get("-32 64"));
        assertEquals(Set.of("cbc:lagon", "minecraft:the_void"), seen.get("-31 65"));
    }

    @Test
    void aBrokenChunkIsCountedNotFatal() throws IOException {
        byte[] good = chunk(List.of("cbc:lagon"), List.of());
        byte[] region = region(Map.of(0, good, 1, new byte[] {1, 2, 3}));
        RegionReader.Counts counts = RegionReader.read(region, 0, 0, null, (x, z, biomes) -> { });
        assertEquals(1, counts.chunks);
        assertEquals(1, counts.errors);
    }
}
