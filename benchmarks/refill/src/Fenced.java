package io.ratebraid.core;

import static io.ratebraid.core.Owner.*;

import java.io.*;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * One budget, one thread per owner. Only immutable messages cross threads.
 * The private generation is installed by a trusted bootstrap after old owners stop.
 */
abstract class Fenced {
    record Frame(long epoch, int from, int kind, int lane, long serial, long at, long credit, long rate) {
        void write(DataOutput d) throws IOException {
            d.writeLong(epoch);
            d.writeByte(from);
            d.writeByte(kind);
            d.writeInt(lane);
            d.writeLong(serial);
            d.writeLong(at);
            d.writeLong(credit);
            d.writeLong(rate);
        }
        static Frame read(DataInput d) throws IOException {
            return new Frame(d.readLong(), d.readUnsignedByte(), d.readUnsignedByte(), d.readInt(),
                    d.readLong(), d.readLong(), d.readLong(), d.readLong());
        }
    }
    final int owner;

    final long epoch;
    final LocalPermitEscrow local = pool();
    final ArrayBlockingQueue<Frame> out;
    final ArrayBlockingQueue<Frame> inbox = new ArrayBlockingQueue<>(64);
    int offers;
    long round, now, previousClose, statuses, sends, received, dropped;

    Fenced(int owner, long epoch, ArrayBlockingQueue<Frame> out) {
        this.owner = owner;
        this.epoch = epoch;
        this.out = out;
    }
    void advance(long t) {
        now = t;
    }
    abstract boolean accept(Frame f);
    abstract void poll(long t);
    abstract void closeWindow(long t);
}
