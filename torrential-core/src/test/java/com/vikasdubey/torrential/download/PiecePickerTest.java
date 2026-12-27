package com.vikasdubey.torrential.download;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.OptionalInt;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;

class PiecePickerTest {

    private static final IntPredicate ANY = piece -> true;

    private static PiecePicker picker(int pieceCount) {
        return new PiecePicker(pieceCount, new BitSet());
    }

    @Test
    void claimsTheLowestPieceWhenAvailabilityIsEqual() {
        PiecePicker picker = picker(4);
        assertEquals(OptionalInt.of(0), picker.claim(ANY));
        assertEquals(OptionalInt.of(1), picker.claim(ANY));
    }

    @Test
    void claimsOnlyPiecesThePeerHas() {
        PiecePicker picker = picker(4);
        assertEquals(OptionalInt.of(1), picker.claim(piece -> piece != 0));
        assertEquals(OptionalInt.of(2), picker.claim(piece -> piece != 0));
    }

    @Test
    void prefersTheRarestPieceOverTheLowestIndex() {
        // Piece 0 is held by two peers and piece 1 by one. Rarest-first takes piece 1 first.
        PiecePicker picker = picker(2);
        picker.advertised(0);
        picker.advertised(0);
        picker.advertised(1);

        assertEquals(OptionalInt.of(1), picker.claim(ANY));
        assertEquals(OptionalInt.of(0), picker.claim(ANY));
    }

    @Test
    void withdrawingAPeerChangesWhichPieceIsRarest() {
        // Piece 0 has availability 2 and piece 1 has 1, so piece 1 is rarest. After one peer that
        // had piece 0 leaves, both pieces have availability 1: a tie, which goes to the lower index.
        PiecePicker picker = picker(2);
        picker.advertised(0);
        picker.advertised(0);
        picker.advertised(1);
        picker.withdrawn(0);

        assertEquals(OptionalInt.of(0), picker.claim(ANY));
    }

    @Test
    void aClaimedPieceIsNotHandedOutTwice() {
        PiecePicker picker = picker(2);
        assertEquals(OptionalInt.of(0), picker.claim(ANY));
        assertEquals(OptionalInt.of(1), picker.claim(ANY));
        assertEquals(OptionalInt.empty(), picker.claim(ANY));
    }

    @Test
    void releasedPieceGoesBackIntoThePool() {
        PiecePicker picker = picker(1);
        picker.claim(ANY);
        assertEquals(OptionalInt.empty(), picker.claim(ANY));

        picker.release(0);
        assertEquals(OptionalInt.of(0), picker.claim(ANY));
    }

    @Test
    void completingAllPiecesFinishesTheDownload() {
        PiecePicker picker = picker(2);
        picker.claim(ANY);
        picker.complete(0);
        assertFalse(picker.allDone());

        picker.claim(ANY);
        picker.complete(1);
        assertTrue(picker.allDone());
        assertEquals(2, picker.doneCount());
    }

    @Test
    void completingAPieceNobodyClaimedIsAnError() {
        PiecePicker picker = picker(1);
        assertThrows(IllegalStateException.class, () -> picker.complete(0));
    }

    @Test
    void releasingADonePieceDoesNotReopenIt() {
        PiecePicker picker = picker(1);
        picker.claim(ANY);
        picker.complete(0);
        picker.release(0);
        assertEquals(OptionalInt.empty(), picker.claim(ANY));
    }

    @Test
    void piecesAlreadyOnDiskStartAsDone() {
        BitSet onDisk = new BitSet();
        onDisk.set(0);
        onDisk.set(2);
        PiecePicker picker = new PiecePicker(3, onDisk);

        assertEquals(2, picker.doneCount());
        assertEquals(OptionalInt.of(1), picker.claim(ANY));
        assertEquals(OptionalInt.empty(), picker.claim(ANY));
    }

    @Test
    void fullyPresentDownloadIsAlreadyDone() {
        BitSet onDisk = new BitSet();
        onDisk.set(0, 3);
        assertTrue(new PiecePicker(3, onDisk).allDone());
    }

    @Test
    void anyWantedCountsPiecesInProgressButNotDoneOnes() {
        PiecePicker picker = picker(2);
        picker.claim(piece -> piece == 0);       // piece 0 is now in progress
        assertTrue(picker.anyWanted(piece -> piece == 0));

        picker.complete(0);
        assertFalse(picker.anyWanted(piece -> piece == 0));
        assertTrue(picker.anyWanted(piece -> piece == 1));
    }
}
