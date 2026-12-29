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

import dev.waterdog.waterdogpe.packs.types.ZipResourcePack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ZipResourcePackTest {

    @TempDir
    Path dir;

    @Test
    void hashesTheWholeFile() throws Exception {
        Path file = this.pack();

        ZipResourcePack pack = new ZipResourcePack(file);
        try {
            assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)), pack.getHash());
        } finally {
            pack.close();
        }
    }

    @Test
    void hashesWhenOpened() throws Exception {
        Path file = this.pack();
        byte[] opened = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));

        ZipResourcePack pack = new ZipResourcePack(file);
        try {
            // Same size, other bytes: only a hash taken when the pack was opened still matches
            Files.write(file, new byte[(int) Files.size(file)]);
            assertArrayEquals(opened, pack.getHash());
        } finally {
            pack.close();
        }
    }

    @Test
    void readsWholeChunksFromDisk() throws Exception {
        Path file = this.pack();
        byte[] bytes = Files.readAllBytes(file);
        int chunkSize = 100 * 1024;
        int lastOffset = (bytes.length - 1) / chunkSize * chunkSize;

        ZipResourcePack pack = new ZipResourcePack(file);
        try {
            assertArrayEquals(Arrays.copyOfRange(bytes, chunkSize, 2 * chunkSize), pack.getChunk(chunkSize, chunkSize));
            assertArrayEquals(Arrays.copyOfRange(bytes, lastOffset, bytes.length), pack.getChunk(lastOffset, chunkSize));
        } finally {
            pack.close();
        }
    }

    @Test
    void cachedChunksUseTheLoadedSnapshotUntilReload() throws Exception {
        Path file = this.pack();
        byte[] original = Files.readAllBytes(file);
        ZipResourcePack pack = new ZipResourcePack(file);
        try {
            pack.saveToCache();
            pack.getCachedPack().position(16);
            Files.write(file, new byte[32]);
            assertEquals(original.length, pack.getPackSize());
            assertArrayEquals(Arrays.copyOfRange(original, 0, 100 * 1024), pack.getChunk(0, 100 * 1024));
            int last = original.length - 17;
            assertArrayEquals(Arrays.copyOfRange(original, last, original.length), pack.getChunk(last, 100 * 1024));
            assertEquals(0, pack.getCachedPack().position());
            assertEquals(0, pack.getChunk(original.length, 100).length);
        } finally {
            pack.close();
        }
    }

    @Test
    void cachedReadsDoNotStatTheFileOrShareReturnedArrays() throws Exception {
        ZipResourcePack pack = new ZipResourcePack(this.pack()) {
            @Override
            public long getPackSize() {
                throw new AssertionError("A cached chunk already knows its size");
            }
        };
        try {
            pack.saveToCache();
            byte[] data = pack.getChunk(0, 64);
            byte first = data[0];
            data[0]++;
            assertEquals(first, pack.getChunk(0, 64)[0]);
        } finally {
            pack.close();
        }
    }

    private Path pack() throws Exception {
        Path file = this.dir.resolve("pack.mcpack");
        byte[] content = new byte[3 * 1024 * 1024 + 17];
        new Random(1).nextBytes(content);
        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("blob.bin"));
            zip.write(content);
        }
        return file;
    }
}
