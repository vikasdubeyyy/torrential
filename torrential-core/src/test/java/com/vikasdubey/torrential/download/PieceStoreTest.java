package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.vikasdubey.torrential.metainfo.FileLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PieceStoreTest {

    @TempDir
    Path tmp;

    /** The fixture has files at readme.txt [0, 10), dir/data.bin [10, 35), and dir/sub/last.txt [35, 40). */
    private FileLayout layout() throws IOException {
        return FileLayout.of(Torrents.load(Torrents.MULTI).info());
    }

    @Test
    void pieceSpanningTwoFilesIsSplitAcrossBoth() throws IOException {
        byte[] payload = Torrents.multiFilePayload();
        PieceStore writer = new PieceStore(layout(), tmp);

        writer.write(0, Torrents.slice(payload, 0, 16));

        Path root = tmp.resolve(Torrents.multiFileName());
        assertArrayEquals(Torrents.slice(payload, 0, 10), Files.readAllBytes(root.resolve("readme.txt")));
        assertArrayEquals(Torrents.slice(payload, 10, 6), Files.readAllBytes(root.resolve("dir/data.bin")));
    }

    @Test
    void writingEveryPieceReproducesEveryFile() throws IOException {
        byte[] payload = Torrents.multiFilePayload();
        FileLayout layout = layout();
        PieceStore writer = new PieceStore(layout, tmp);

        for (int piece = 0; piece < layout.pieceCount(); piece++) {
            writer.write(piece, Torrents.slice(payload, (int) layout.pieceOffset(piece), layout.pieceLength(piece)));
        }

        Path root = tmp.resolve(Torrents.multiFileName());
        assertArrayEquals(Torrents.slice(payload, 0, 10), Files.readAllBytes(root.resolve("readme.txt")));
        assertArrayEquals(Torrents.slice(payload, 10, 25), Files.readAllBytes(root.resolve("dir/data.bin")));
        assertArrayEquals(Torrents.slice(payload, 35, 5), Files.readAllBytes(root.resolve("dir/sub/last.txt")));
    }

    @Test
    void rejectsPieceOfTheWrongLength() throws IOException {
        PieceStore writer = new PieceStore(layout(), tmp);
        assertThrows(IllegalArgumentException.class, () -> writer.write(0, new byte[15]));
    }
}
