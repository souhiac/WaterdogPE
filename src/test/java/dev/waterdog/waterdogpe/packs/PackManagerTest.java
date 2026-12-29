/*
 * Copyright 2026 WaterdogTEAM
 * Licensed under the GNU General Public License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.gnu.org/licenses/old-licenses/gpl-2.0.html
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.waterdog.waterdogpe.packs;

import dev.waterdog.waterdogpe.ProxyServer;
import dev.waterdog.waterdogpe.packs.types.PackedVersion;
import dev.waterdog.waterdogpe.packs.types.PackManifest;
import dev.waterdog.waterdogpe.packs.types.ResourcePack;
import dev.waterdog.waterdogpe.packs.types.ZipResourcePack;
import dev.waterdog.waterdogpe.transfer.TransferTestHarness;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackChunkDataPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackChunkRequestPacket;
import org.cloudburstmc.protocol.bedrock.packet.ResourcePackDataInfoPacket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PackManagerTest {

    private static final int PACK_SIZE = 250_000;

    private static void describe(ResourcePack pack, UUID id, int major) {
        describe(pack, id, new PackedVersion(major, 0, 0));
    }

    private static void describe(ResourcePack pack, UUID id, PackedVersion version) {
        PackManifest manifest = mock(PackManifest.class, RETURNS_DEEP_STUBS);
        when(manifest.validate()).thenReturn(true);
        when(manifest.getHeader().getVersion()).thenReturn(version);
        when(pack.getPackManifest()).thenReturn(manifest);
        when(pack.getPackId()).thenReturn(id);
        when(pack.getVersion()).thenReturn(version);
        when(pack.getType()).thenReturn(ResourcePack.TYPE_RESOURCES);
        when(pack.getContentKey()).thenReturn("");
    }

    @Test
    void closesUnusableArchivesAndContinuesAfterACustomCloseFailure(@TempDir Path root) throws Exception {
        Files.createFile(root.resolve("missing.zip"));
        Files.createFile(root.resolve("broken.zip"));
        try (TransferTestHarness harness = new TransferTestHarness();
             var opened = mockConstruction(ZipResourcePack.class, (pack, context) -> {
                 if (((Path) context.arguments().get(0)).endsWith("broken.zip")) {
                     when(pack.loadManifest()).thenThrow(new IOException("manifest read failed"));
                     doThrow(new IllegalStateException("custom close failed")).when(pack).close();
                 }
             })) {
            PackManager manager = new PackManager(harness.proxy);
            manager.loadPacks(root);
            manager.clear();
            assertTrue(manager.getPacks().isEmpty());
            assertEquals(2, opened.constructed().size());
            for (ZipResourcePack pack : opened.constructed()) {
                verify(pack).close();
            }
        }
    }

    @Test
    void closesOnlyDisplacedVersionsUntilTheNextReload(@TempDir Path root) throws Exception {
        UUID id = UUID.randomUUID();
        Files.createFile(root.resolve("a.zip"));
        Files.createFile(root.resolve("b.zip"));
        Files.createFile(root.resolve("other.zip"));
        try (TransferTestHarness harness = new TransferTestHarness();
             var opened = mockConstruction(ZipResourcePack.class, (pack, context) -> {
                 when(pack.loadManifest()).thenReturn(true);
                 describe(pack, id, ((Path) context.arguments().get(0)).endsWith("other.zip") ? 2 : 1);
             })) {
            PackManager manager = new PackManager(harness.proxy);
            manager.loadPacks(root);
            assertEquals(1, manager.getPacks().size());
            assertEquals(2, manager.getPacksByIdVer().size());
            for (ZipResourcePack pack : opened.constructed()) {
                if (manager.getPacksByIdVer().containsValue(pack)) {
                    verify(pack, never()).close();
                } else {
                    verify(pack).close();
                }
            }
            manager.reloadPacks();
            manager.clear();
            manager.clear();
            assertEquals(6, opened.constructed().size());
            for (ZipResourcePack pack : opened.constructed()) {
                verify(pack).close();
            }
        }
    }

    @Test
    void pluginCanReplaceTheRemainingVersionAfterUnregister(@TempDir Path root) throws Exception {
        UUID id = UUID.randomUUID();
        Files.createFile(root.resolve("one.zip"));
        Files.createFile(root.resolve("two.zip"));
        try (TransferTestHarness harness = new TransferTestHarness();
             var opened = mockConstruction(ZipResourcePack.class, (pack, context) -> {
                 when(pack.loadManifest()).thenReturn(true);
                 describe(pack, id, ((Path) context.arguments().get(0)).endsWith("one.zip") ? 1 : 2);
             })) {
            PackManager manager = new PackManager(harness.proxy);
            manager.loadPacks(root);
            assertTrue(manager.unregisterPack(id));
            assertEquals(1, manager.getPacksByIdVer().size());
            ResourcePack remaining = manager.getPacksByIdVer().values().iterator().next();
            verify(remaining, never()).close();
            ResourcePack plugin = mock(ResourcePack.class);
            describe(plugin, id, remaining.getVersion());
            assertTrue(manager.registerPack(plugin));
            assertSame(plugin, manager.getPacks().get(id));
            assertEquals(1, manager.getPacksByIdVer().size());
            for (ZipResourcePack pack : opened.constructed()) {
                verify(pack).close();
            }
            verify(plugin, never()).close();
            manager.clear();
            verify(plugin).close();
        }
    }

    @Test
    void keepsPluginPacksRegisteredAgainDuringRebuild() throws Exception {
        try (TransferTestHarness harness = new TransferTestHarness()) {
            PackManager manager = new PackManager(harness.proxy);
            ResourcePack pack = mock(ResourcePack.class);
            UUID id = UUID.randomUUID();
            describe(pack, id, 1);
            assertTrue(manager.registerPack(pack));
            AtomicBoolean readd = new AtomicBoolean(true);
            harness.eventInterceptor = event -> {
                if (readd.getAndSet(false)) {
                    assertTrue(manager.registerPack(pack));
                }
            };
            manager.reloadPacks();
            assertSame(pack, manager.getPacks().get(id));
            verify(pack, never()).close();
            assertTrue(manager.unregisterPack(id));
            manager.clear();
            verify(pack).close();
        }
    }

    @Test
    void closesOtherPluginPacksEvenIfOneFails() throws Exception {
        try (TransferTestHarness harness = new TransferTestHarness()) {
            PackManager manager = new PackManager(harness.proxy);
            ResourcePack broken = mock(ResourcePack.class);
            ResourcePack valid = mock(ResourcePack.class);
            describe(broken, UUID.randomUUID(), 1);
            describe(valid, UUID.randomUUID(), 1);
            doThrow(new IllegalStateException("plugin failure")).when(broken).close();
            assertTrue(manager.registerPack(broken));
            assertTrue(manager.registerPack(valid));
            manager.clear();
            manager.clear();
            verify(broken).close();
            verify(valid).close();
            assertTrue(manager.getPacks().isEmpty());
            assertTrue(manager.getPacksByIdVer().isEmpty());
        }
    }

    @Test
    void splitsPacksIntoBdsSizedChunks() {
        PackManager packManager = new PackManager(mock(ProxyServer.class, RETURNS_DEEP_STUBS));
        UUID id = UUID.randomUUID();
        ResourcePack pack = mock(ResourcePack.class, RETURNS_DEEP_STUBS);
        when(pack.getPackManifest().validate()).thenReturn(true);
        when(pack.getPackId()).thenReturn(id);
        when(pack.getVersion()).thenReturn(new PackedVersion(1, 0, 0));
        when(pack.getType()).thenReturn(ResourcePack.TYPE_RESOURCES);
        when(pack.getContentKey()).thenReturn("");
        when(pack.getPackSize()).thenReturn((long) PACK_SIZE);
        when(pack.getChunk(anyInt(), anyInt())).thenAnswer(inv ->
                new byte[Math.min(PACK_SIZE - inv.<Integer>getArgument(0), inv.<Integer>getArgument(1))]);
        packManager.registerPack(pack);

        ResourcePackDataInfoPacket info = packManager.packInfoFromIdVer(id + "_1.0.0");
        assertEquals(102_400, info.getMaxChunkSize());
        assertEquals(3, info.getChunkCount());

        ResourcePackChunkRequestPacket request = new ResourcePackChunkRequestPacket();
        request.setPackId(id);
        request.setPackVersion("1.0.0");
        request.setChunkIndex(2);
        ResourcePackChunkDataPacket last = packManager.packChunkDataPacket(id + "_1.0.0", request);
        assertEquals(204_800, last.getProgress());
        assertEquals(45_200, last.getData().readableBytes());
    }
}
