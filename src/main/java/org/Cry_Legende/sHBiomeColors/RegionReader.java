package org.Cry_Legende.sHBiomeColors;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Lit les biomes de chaque chunk d'un fichier de région (r.X.Z.mca) sans passer par le serveur : seules les
 * palettes de biomes des sections sont décodées, le reste du chunk est sauté.
 */
final class RegionReader {

    private static final Pattern FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");

    private static final Pattern OTHER = Pattern.compile("r\\.-?\\d+\\.-?\\d+\\.(?!mca$)[a-z0-9]+");

    /** Reçoit chaque chunk lu : coordonnées de chunk et biomes de ses palettes. */
    interface Visitor {
        void chunk(int chunkX, int chunkZ, Set<String> biomes);
    }

    /** Totaux d'un fichier. */
    static final class Counts {
        int chunks;
        int errors;
        int oldFormat;
    }

    private RegionReader() {
    }

    /** Coordonnées de région tirées du nom du fichier, ou null si ce n'est pas un fichier de région. */
    static int[] regionOf(Path file) {
        Matcher matcher = FILE.matcher(file.getFileName().toString());
        return matcher.matches() ? new int[] {Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))} : null;
    }

    /** Vrai pour un fichier de région rangé dans un autre format (r.X.Z.linear) : ce qu'il contient n'est pas connu. */
    static boolean otherFormat(Path file) {
        return OTHER.matcher(file.getFileName().toString()).matches();
    }

    static Counts read(Path file, Visitor visitor) throws IOException {
        int[] region = regionOf(file);
        if (region == null) {
            throw new IOException("pas un fichier de région : " + file.getFileName());
        }
        return read(Files.readAllBytes(file), region[0], region[1], file.getParent(), visitor);
    }

    /**
     * @param externalDir dossier des chunks trop gros rangés à part (c.X.Z.mcc), ou null
     */
    static Counts read(byte[] data, int regionX, int regionZ, Path externalDir, Visitor visitor) {
        Counts counts = new Counts();
        if (data.length < 8192) {
            return counts;
        }
        for (int index = 0; index < 1024; index++) {
            int location = ((data[index * 4] & 0xFF) << 24) | ((data[index * 4 + 1] & 0xFF) << 16)
                | ((data[index * 4 + 2] & 0xFF) << 8) | (data[index * 4 + 3] & 0xFF);
            if (location == 0) {
                continue;
            }
            int chunkX = regionX * 32 + (index & 31);
            int chunkZ = regionZ * 32 + (index >> 5);
            try {
                int offset = (location >>> 8) * 4096;
                if (offset + 5 > data.length) {
                    counts.errors++;
                    continue;
                }
                int length = ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16)
                    | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
                int type = data[offset + 4] & 0xFF;
                InputStream raw;
                if ((type & 0x80) != 0) {
                    if (externalDir == null) {
                        counts.errors++;
                        continue;
                    }
                    raw = Files.newInputStream(externalDir.resolve("c." + chunkX + "." + chunkZ + ".mcc"));
                    type &= 0x7F;
                } else {
                    if (length < 1 || offset + 4 + length > data.length) {
                        counts.errors++;
                        continue;
                    }
                    raw = new ByteArrayInputStream(data, offset + 5, length - 1);
                }
                try (DataInputStream in = new DataInputStream(new BufferedInputStream(decompress(type, raw), 16384))) {
                    Set<String> biomes = new HashSet<>();
                    if (readChunk(in, biomes)) {
                        counts.chunks++;
                        visitor.chunk(chunkX, chunkZ, biomes);
                    } else {
                        counts.oldFormat++;
                    }
                }
            } catch (IOException | RuntimeException e) {
                counts.errors++;
            }
        }
        return counts;
    }

    private static InputStream decompress(int type, InputStream raw) throws IOException {
        return switch (type) {
            case 1 -> new GZIPInputStream(raw);
            case 2 -> new InflaterInputStream(raw);
            case 3 -> raw;
            case 4 -> lz4(raw);
            default -> throw new IOException("compression inconnue " + type);
        };
    }

    /** LZ4 : bibliothèque fournie par le serveur, quand elle est là. */
    private static InputStream lz4(InputStream raw) throws IOException {
        try {
            Class<?> type = Class.forName("net.jpountz.lz4.LZ4BlockInputStream");
            return (InputStream) type.getConstructor(InputStream.class).newInstance(raw);
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IOException("LZ4 indisponible", e);
        }
    }

    // ------------------------------------------------------------------ NBT

    /** Faux si le chunk n'a pas de liste « sections » (format d'avant 1.18). */
    private static boolean readChunk(DataInputStream in, Set<String> biomes) throws IOException {
        if (in.readByte() != 10) {
            return false;
        }
        in.readUTF();
        boolean sections = false;
        while (true) {
            int type = in.readByte();
            if (type == 0) {
                return sections;
            }
            String name = in.readUTF();
            if (type == 9 && name.equals("sections")) {
                sections = true;
                int elementType = in.readByte();
                int count = in.readInt();
                for (int i = 0; i < count; i++) {
                    if (elementType == 10) {
                        readSection(in, biomes);
                    } else {
                        skip(in, elementType);
                    }
                }
            } else {
                skip(in, type);
            }
        }
    }

    private static void readSection(DataInputStream in, Set<String> biomes) throws IOException {
        while (true) {
            int type = in.readByte();
            if (type == 0) {
                return;
            }
            String name = in.readUTF();
            if (type == 10 && name.equals("biomes")) {
                readBiomes(in, biomes);
            } else {
                skip(in, type);
            }
        }
    }

    private static void readBiomes(DataInputStream in, Set<String> biomes) throws IOException {
        while (true) {
            int type = in.readByte();
            if (type == 0) {
                return;
            }
            String name = in.readUTF();
            if (type == 9 && name.equals("palette")) {
                int elementType = in.readByte();
                int count = in.readInt();
                for (int i = 0; i < count; i++) {
                    if (elementType == 8) {
                        biomes.add(in.readUTF());
                    } else {
                        skip(in, elementType);
                    }
                }
            } else {
                skip(in, type);
            }
        }
    }

    private static void skip(DataInputStream in, int type) throws IOException {
        switch (type) {
            case 1 -> skipBytes(in, 1);
            case 2 -> skipBytes(in, 2);
            case 3, 5 -> skipBytes(in, 4);
            case 4, 6 -> skipBytes(in, 8);
            case 7 -> skipBytes(in, in.readInt());
            case 8 -> skipBytes(in, in.readUnsignedShort());
            case 9 -> {
                int elementType = in.readByte();
                int count = in.readInt();
                for (int i = 0; i < count; i++) {
                    skip(in, elementType);
                }
            }
            case 10 -> {
                while (true) {
                    int inner = in.readByte();
                    if (inner == 0) {
                        return;
                    }
                    skipBytes(in, in.readUnsignedShort());
                    skip(in, inner);
                }
            }
            case 11 -> skipBytes(in, (long) in.readInt() * 4);
            case 12 -> skipBytes(in, (long) in.readInt() * 8);
            case 0 -> {
                // TAG_End dans une liste vide
            }
            default -> throw new IOException("tag NBT inconnu " + type);
        }
    }

    private static void skipBytes(DataInputStream in, long count) throws IOException {
        if (count < 0) {
            throw new IOException("longueur NBT négative");
        }
        long left = count;
        while (left > 0) {
            long skipped = in.skip(left);
            if (skipped <= 0) {
                if (in.read() < 0) {
                    throw new EOFException();
                }
                skipped = 1;
            }
            left -= skipped;
        }
    }
}
