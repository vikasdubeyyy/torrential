package com.vikasdubey.torrential.download;

import java.util.Arrays;
import java.util.BitSet;
import java.util.OptionalInt;
import java.util.function.IntPredicate;

/**
 * Decides which piece to fetch next, and tracks each piece's progress. Shared by all workers,
 * so every method is synchronized, and none of them blocks.
 *
 * <p>A piece moves MISSING to IN_PROGRESS when a worker claims it. It goes back to MISSING if
 * that worker fails, or to DONE once the piece is verified and written. Pieces already on disk
 * start as DONE.
 *
 * <p>Selection is rarest-first. Each piece's availability is the number of connected peers that
 * have it, which peers report through {@link #advertised} and {@link #withdrawn}. Ties go to the
 * lowest index, which keeps the choice deterministic.
 */
final class PiecePicker {

    private enum State { MISSING, IN_PROGRESS, DONE }

    private final State[] states;
    private final int[] availability;
    private int doneCount;

    /**
     * @param alreadyHave pieces that are already verified on disk, which start as done
     */
    PiecePicker(int pieceCount, BitSet alreadyHave) {
        this.states = new State[pieceCount];
        this.availability = new int[pieceCount];
        Arrays.fill(states, State.MISSING);
        for (int i = alreadyHave.nextSetBit(0); i >= 0 && i < pieceCount; i = alreadyHave.nextSetBit(i + 1)) {
            states[i] = State.DONE;
            doneCount++;
        }
    }

    /** Claims the rarest missing piece that the peer has. Returns empty if there is none. */
    synchronized OptionalInt claim(IntPredicate peerHas) {
        int best = -1;
        for (int i = 0; i < states.length; i++) {
            if (states[i] == State.MISSING && peerHas.test(i)
                    && (best < 0 || availability[i] < availability[best])) {
                best = i;
            }
        }
        if (best < 0) {
            return OptionalInt.empty();
        }
        states[best] = State.IN_PROGRESS;
        return OptionalInt.of(best);
    }

    /** A connected peer has announced this piece. */
    synchronized void advertised(int pieceIndex) {
        availability[pieceIndex]++;
    }

    /** A connected peer that had this piece has disconnected, or replaced its bitfield. */
    synchronized void withdrawn(int pieceIndex) {
        availability[pieceIndex]--;
    }

    /** Returns a claimed piece to the pool after the worker that held it failed. */
    synchronized void release(int pieceIndex) {
        if (states[pieceIndex] == State.IN_PROGRESS) {
            states[pieceIndex] = State.MISSING;
        }
    }

    /** Marks a claimed piece as verified and written. */
    synchronized void complete(int pieceIndex) {
        if (states[pieceIndex] != State.IN_PROGRESS) {
            throw new IllegalStateException("piece " + pieceIndex + " was not claimed");
        }
        states[pieceIndex] = State.DONE;
        doneCount++;
    }

    /**
     * True if the peer has some piece that is not done yet, whether it is missing or in progress.
     * A worker can wait for such a piece to come back. If there is none, the worker can stop.
     */
    synchronized boolean anyWanted(IntPredicate peerHas) {
        for (int i = 0; i < states.length; i++) {
            if (states[i] != State.DONE && peerHas.test(i)) {
                return true;
            }
        }
        return false;
    }

    /** The pieces that are verified and on disk: a copy. */
    synchronized BitSet done() {
        BitSet done = new BitSet(states.length);
        for (int i = 0; i < states.length; i++) {
            done.set(i, states[i] == State.DONE);
        }
        return done;
    }

    synchronized boolean allDone() {
        return doneCount == states.length;
    }

    synchronized int doneCount() {
        return doneCount;
    }
}
