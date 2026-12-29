import static org.mockito.Mockito.when;

import dev.waterdog.waterdogpe.packs.PackManager;
import dev.waterdog.waterdogpe.packs.types.*;
import dev.waterdog.waterdogpe.transfer.TransferTestHarness;

import org.cloudburstmc.protocol.bedrock.packet.ResourcePackChunkDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackChunkRequestPacket;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

public class PackLifetime {
    static final UUID ID = new UUID(100L, 400L);
    static final List<Tracked> opened = new ArrayList<>();
    static int heldPackets;

    static void releaseAfterReload(Map<ResourcePackChunkDataPacket, byte[]> pending) {
        pending.forEach(
                (packet, expected) -> {
                    var data = packet.getData();
                    byte[] actual = new byte[data.readableBytes()];
                    data.getBytes(data.readerIndex(), actual);
                    if (!Arrays.equals(actual, expected))
                        throw new AssertionError("in-flight packet changed");
                    if (!packet.release() || data.refCnt() != 0)
                        throw new AssertionError("chunk release");
                    heldPackets++;
                });
        pending.clear();
    }

    public static final class Tracked extends ZipResourcePack {
        int closes;

        public Tracked(Path path) throws IOException {
            super(path);
            opened.add(this);
        }

        @Override
        public void saveToCache() throws IOException {
            if (getPackPath().getFileName().toString().equals("fail.zip"))
                throw new IOException("test cache read failure");
            super.saveToCache();
        }

        @Override
        public void close() throws IOException {
            closes++;
            super.close();
        }

        boolean stillOpen() {
            try {
                getZipEntry(Path.of("data.bin"));
                return true;
            } catch (IllegalStateException closed) {
                return false;
            }
        }
    }

    static void file(Path root, String name, int v) throws Exception {
        try (ZipOutputStream zip =
                new ZipOutputStream(Files.newOutputStream(root.resolve(name + ".zip")))) {
            zip.setLevel(0);
            if (v > 0) {
                zip.putNextEntry(new ZipEntry("manifest.json"));
                String info =
                        """
{"format_version":2,"header":{"name":"Pack","description":"Cache test","uuid":"%s","version":[%d,0,0],"min_engine_version":[1,20,0]},"modules":[{"type":"resources","uuid":"%s","version":[1,0,0]}]}
"""
                                .formatted(ID, v, new UUID(20L, v));
                zip.write(info.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry("data.bin"));
            zip.write(new byte[127 * 1024]);
            zip.closeEntry();
        }
    }

    static void run(TransferTestHarness h, String mode) throws Exception {
        Path parent = Files.createTempDirectory(Path.of("."), "lifetime-");
        Path root = Files.createDirectory(parent.resolve("packs"));
        PackManager manager =
                new PackManager(h.proxy) {
                    @Override
                    public Class<? extends ResourcePack> getPackLoader(Path path) {
                        return Tracked.class;
                    }
                };
        try {
            file(root, "a", 1);
            if (mode.equals("missing")) file(root, "invalid", 0);
            if (mode.equals("same")) file(root, "b", 1);
            if (mode.equals("revised")) file(root, "c", 2);
            if (mode.equals("cacheFailure")) file(root, "fail", 3);
            if (mode.equals("mixed")) {
                file(root, "b", 2);
                file(root, "c", 1);
            }
            manager.loadPacks(root);
            int visible = manager.getPacks().size(), byVersion = manager.getPacksByIdVer().size();
            int retained =
                    manager.getPacksByIdVer().values().stream()
                            .mapToInt(p -> p.getCachedPack().capacity())
                            .sum();
            if (visible != 1
                    || byVersion != ((mode.equals("revised") || mode.equals("mixed")) ? 2 : 1))
                throw new AssertionError("maps");
            Map<ResourcePackChunkDataPacket, byte[]> pending = new IdentityHashMap<>();
            for (int i = 0; i < 12; i++) {
                if (i > 0) manager.reloadPacks();
                releaseAfterReload(pending);
                if (manager.getPacksByIdVer().size() != byVersion)
                    throw new AssertionError("versions changed");
                for (var entry : manager.getPacksByIdVer().entrySet()) {
                    Tracked pack = (Tracked) entry.getValue();
                    if (!pack.stillOpen()
                            || pack.closes != 0
                            || manager.packInfoFromIdVer(entry.getKey()) == null)
                        throw new AssertionError("premature close");
                    if (!Arrays.equals(
                            pack.getChunk(0, 200000), Files.readAllBytes(pack.getPackPath())))
                        throw new AssertionError("data");
                    var req = new ResourcePackChunkRequestPacket();
                    req.setPackId(pack.getPackId());
                    req.setPackVersion(pack.getVersion().toString());
                    req.setChunkIndex(1);
                    pending.put(
                            manager.packChunkDataPacket(entry.getKey(), req),
                            pack.getChunk(102400, 102400));
                }
            }
            manager.clear();
            manager.clear();
            releaseAfterReload(pending);
            long notClosed = opened.stream().filter(p -> p.closes == 0).count();
            long stillOpen = opened.stream().filter(Tracked::stillOpen).count();
            long multiple = opened.stream().filter(p -> p.closes > 1).count();
            System.out.printf(
                    "mode=%s advertised=%d byVersion=%d cached=%d created=%d missingClose=%d"
                        + " openZip=%d multiple=%d%n",
                    mode,
                    visible,
                    byVersion,
                    retained,
                    opened.size(),
                    notClosed,
                    stillOpen,
                    multiple);
        } finally {
            for (var pack : opened) if (pack.closes == 0) pack.close();
            opened.clear();
            try (var files = Files.list(root)) {
                for (Path file : files.toList()) Files.delete(file);
            }
            Files.delete(root);
            Files.deleteIfExists(parent.resolve("packs_cdn_cache"));
            Files.delete(parent);
        }
    }

    public static void main(String[] args) throws Exception {
        try (TransferTestHarness h = new TransferTestHarness()) {
            when(h.config.getPackCacheSize()).thenReturn(16);
            for (String mode :
                    List.of("unique", "missing", "same", "revised", "cacheFailure", "mixed"))
                run(h, mode);
            if (heldPackets != 96) throw new AssertionError("expected 96 in-flight responses");
            System.out.println("heldPackets=" + heldPackets);
        }
    }
}
