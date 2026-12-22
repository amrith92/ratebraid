package io.ratebraid.core;

/** All operations on a stripe run under its ledger lock. Index zero means absent. */
abstract class SpillQueue {
    abstract static class Pool {
        abstract SpillQueue stripe();
    }

    abstract int fingerprint(long key);

    abstract int lookup(int code);

    abstract long deadline(int index);

    abstract int residue(int index);

    abstract boolean append(int code, long deadline, int residue, long now, long part);

    abstract void sweep(long now, long part);

    abstract void rebase(long origin);
}
