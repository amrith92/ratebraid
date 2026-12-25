package io.ratebraid.core;
import static io.ratebraid.core.Owner.*;
import static java.lang.System.nanoTime;

import io.ratebraid.core.policy.LimitPolicy;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;

public class Node {
    static final int PIPE = 32;
    static final String addr = "127.0.0.1";
    final int id;
    final DataInputStream in = new DataInputStream(new BufferedInputStream(System.in));
    final DataOutputStream out = new DataOutputStream(new BufferedOutputStream(System.out));
    final ArrayBlockingQueue<Fenced.Frame> send = new ArrayBlockingQueue<>(64);
    final AtomicLong sent = new AtomicLong();
    volatile Fenced ctrl;
    final Conn redis;
    long across, bytes, calls;
    final class Conn {
        DataInputStream rd;
        DataOutputStream wr;
        String sha;
        Conn(int port, String script) throws Exception {
            Socket s = new Socket(addr, port);
            s.setTcpNoDelay(true);
            s.setSoTimeout(15000);
            rd = new DataInputStream(new BufferedInputStream(s.getInputStream(), 32768));
            wr = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 32768));
            String val = Files.readString(Path.of(script));
            wr.writeBytes("*3\r\n$6\r\nSCRIPT\r\n$4\r\nLOAD\r\n$" + val.length() + "\r\n" + val + "\r\n");
            wr.flush();
            if (!line().equals("$40"))
                throw new IOException("LOAD");
            sha = line();
        }
        String line() throws IOException {
            var s = new StringBuilder();
            int c;
            while ((c = rd.read()) != 13) {
                if (c < 0)
                    throw new EOFException();
                s.append((char) c);
            }
            if (rd.read() != 10)
                throw new IOException();
            return s.toString();
        }
        boolean result() throws Exception {
            int mark = rd.readUnsignedByte();
            if (mark != 58)
                throw new IOException(line());
            int n = rd.readUnsignedByte() - 48;
            if (n < 0 || n > 1 || rd.readUnsignedShort() != 3338)
                throw new IOException("RESP");
            return n == 1;
        }
    }
    Node(int id, int p) throws Exception {
        this.id = id;
        redis = new Conn(p, "pooled.lua");
    }
    void peers() throws Exception {
        ServerSocket ss = new ServerSocket(0, 2, InetAddress.getByName(addr));
        out.writeInt(ss.getLocalPort());
        out.writeLong(nanoTime());
        out.flush();
        Socket s = new Socket(addr, in.readInt());
        s.setTcpNoDelay(true);
        Socket read = ss.accept();
        ss.close();
        var tx = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
        var rx = new DataInputStream(new BufferedInputStream(read.getInputStream()));
        Runnable writer = () -> {
            try {
                while (true) {
                    var f = send.take();
                    f.write(tx);
                    tx.flush();
                    sent.incrementAndGet();
                }
            } catch (Exception e) {
                fail(e);
            }
        };
        Runnable reader = () -> {
            try {
                while (true) {
                    var f = Fenced.Frame.read(rx);
                    var c = ctrl;
                    if (c != null && c.epoch == f.epoch() && !c.inbox.offer(f))
                        throw new IOException("full");
                }
            } catch (EOFException e) {
            } catch (Exception e) {
                fail(e);
            }
        };
        for (var run : List.of(writer, reader)) {
            var th = new Thread(run);
            th.setDaemon(true);
            th.start();
        }
    }
    static void fail(Exception e) {
        e.printStackTrace();
        Runtime.getRuntime().halt(2);
    }
    static long key(int x) {
        return (x + 1L) * 0x9e3779b97f4a7c15L;
    }
    static String arg(String x) {
        return "$" + x.length() + "\r\n" + x + "\r\n";
    }
    static final int MAX = 512;
    static class Wave {
        int n, valid, grants, code;
        long due, start, end, close, ex, im;
        int opening;
        int[] m = new int[MAX], a = new int[MAX];
        byte[][] msg = new byte[MAX][];
        long[] time = new long[MAX];
        boolean[] ok = new boolean[MAX];
        void add(int merchant, int account) {
            m[n] = merchant;
            a[n] = account;
            n++;
        }
    }
    static int[] shape(String p, int t, int seed) {
        int hot = seed & 1;
        return switch (p) {
            case "random", "randomload" -> {
                var rng = new SplittableRandom(3178L + seed);
                int side = hot;
                for (int j = 1; j <= t; j++)
                    if (rng.nextInt(5) == 0)
                        side ^= 1;
                yield p.equals("random") ? new int[] {side, 90, 10} : new int[] {side, 180, 20};
            }
            case "step" -> new int[] {hot, 180, t < 60 ? 20 : 50};
            case "vary" -> new int[] {hot, 180, 11 + ((t / 16 * 17 + seed * 13) % 39)};
            case "skew" -> new int[] {hot, 90, 10};
            case "reverse" -> new int[] {hot ^ ((t / 80) & 1), 90, 10};
            case "flip" -> new int[] {hot ^ (t & 1), 90, 10};
            case "overload" -> new int[] {0, 100, 100};
            case "skewload" -> new int[] {hot, 180, 20};
            default -> throw new IllegalArgumentException(p);
        };
    }
    Wave prepare(String mode, String profile, int epoch, int w, int seed) {
        Wave x = new Wave();
        int[] v = shape(profile, w, seed);
        if (Drive.PARTIAL) {
            v[1] /= 10;
            v[2] = profile.equals("vary") ? 1 + ((w / 16 * 3 + seed) % 5) : v[2] / 10;
        }
        x.valid = v[0] == id ? v[1] : v[2];
        // Distinct owners have disjoint merchants. A repeat and a sixth
        // distinct account exercise the two narrower rejection paths.
        boolean noise = x.valid > 10;
        int rot = (w * 13 + seed * 11) % 64;
        for (int i = 0; i < x.valid; i++) {
            int m = id * 64 + ((rot + i / 5) % 64), a = m * 16 + ((i % 5 + w + seed) % 16);
            x.add(m, a);
            if (noise && i % 5 == 0)
                x.add(m, a);
            if (noise && i % 5 == 4)
                x.add(m, m * 16 + ((5 + w + seed) % 16));
        }
        boolean pooled = mode.equals("pooled");
        if (pooled) {
            String prefix = epoch + ":";
            String suffix = arg("" + (w + 1)) + arg("" + (Drive.PARTIAL ? 10 * U : RATE * 61));
            String cmd = "*8\r\n" + arg("EVALSHA") + arg(redis.sha) + arg("3");
            for (int j = 0; j < x.n; j++) {
                String base = prefix + "{s}";
                String keys = arg(base + "s") + arg(base + "m" + x.m[j]) + arg(base + "a" + x.a[j]);
                x.msg[j] = (cmd + keys + suffix).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            }
        }
        return x;
    }
    void trial(int epoch, String mode, String p, int waves, int seed, DataOutputStream log) throws Exception {
        var a = new Wave[waves];
        for (int w = 0; w < waves; w++) a[w] = prepare(mode, p, epoch, w, seed);
        long startSent = sent.get();
        calls = across = bytes = 0;
        boolean pooled = mode.equals("pooled");
        Fenced c = switch (mode) {
            case "assist" -> new Variable(id, epoch, send, 250_000);
            case "reclaim" -> new Reclaim(id, epoch, send);
            case "static" -> new Continuous(id, epoch, send, 0);
            case "each" -> new Continuous(id, epoch, send, 1);
            case "batch4" -> new Continuous(id, epoch, send, 4);
            case "pooled" -> null;
            default -> throw new IllegalArgumentException(mode);
        };
        ctrl = c;
        Variable v = c instanceof Variable vc ? vc : null;
        Reclaim r = c instanceof Reclaim rc ? rc : null;
        Continuous part = c instanceof Continuous pc ? pc : null;
        var l = RatebraidLimiter.builder()
                        .withPolicies(List.of())
                        .withMaxPolicies(2)
                        .withShardCapacity(8192)
                        .withSketch(4, 4096)
                        .withSegmentedExactMemory(8192, 2048, 16)
                        .withConservationLedger()
                        .build();
        var mb = l.bind(new LimitPolicy("merchant", 1, 5, 60));
        var ab = l.bind(new LimitPolicy("account", 1, 1, 60));
        var batch = l.newBatch();
        out.writeInt(1);
        out.flush();
        for (int w = 0; w < waves; w++) {
            var x = a[w];
            x.due = in.readLong();
            long lag;
            long t = (w + 1) * 61 * U;
            while ((lag = x.due - nanoTime()) > 0) {
                if (lag > 300000)
                    LockSupport.parkNanos(lag - 160000);
                else
                    Thread.onSpinWait();
            }
            x.start = nanoTime();
            if (!pooled)
                c.poll(t);
            if (!pooled) {
                for (int j = 0; j < x.n; j++) {
                    if (part != null ? part.budget.hasPermit() : v != null ? v.ready(t, x.n - j) : r.ready()) {
                        batch.add(mb, key(x.m[j]));
                        batch.add(ab, key(x.a[j]));
                        if (batch.checkNanos(t) == 0) {
                            if (part != null)
                                part.budget.commit();
                            else if (v != null)
                                v.commit(t);
                            else
                                r.commit();
                            x.ok[j] = true;
                            x.grants++;
                        }
                    }
                    x.time[j] = nanoTime();
                }
            } else {
                for (int j = 0; j < x.n;) {
                    int k = Math.min(x.n, j + PIPE);
                    for (int h = j; h < k; h++) {
                        redis.wr.write(x.msg[h]);
                        bytes += x.msg[h].length + 4;
                        calls++;
                    }
                    redis.wr.flush();
                    across++;
                    while (j < k) {
                        if (redis.result()) {
                            x.ok[j] = true;
                            x.grants++;
                        }
                        x.time[j++] = nanoTime();
                    }
                }
            }
            x.end = nanoTime();
            if (!pooled) {
                c.offers = x.n;
                c.closeWindow(t);
            }
            x.close = nanoTime();
            if (v != null) {
                x.code = v.units;
                x.opening = v.opening;
                x.ex = v.exported;
                x.im = v.imported;
            }
            if (part != null) {
                x.ex = part.sentCredit;
                x.im = part.acceptedCredit;
            }
            if (r != null) {
                x.opening = 50;
                x.ex = r.exported;
                x.im = r.imported;
                x.code = 50 + r.imported - r.exported;
            }
            out.writeInt(w);
            out.flush();
        }
        long frames = pooled ? 0 : c.sends + c.statuses;
        long stop = nanoTime() + 2000000000L;
        while (sent.get() - startSent < frames && nanoTime() < stop) Thread.sleep(1);
        if (sent.get() - startSent != frames)
            throw new IOException("drain");
        log.writeInt(epoch);
        log.writeInt(id);
        log.writeInt(waves);
        for (long n : new long[] {calls, across, bytes, pooled ? 0 : c.statuses, pooled ? 0 : c.sends,
                     pooled ? 0 : c.received, pooled ? 0 : c.dropped,
                     pooled || part != null ? 0
                             : v == null ? r.waits
                                         : v.waitCount,
                     pooled || part != null ? 0
                             : v == null ? r.waitTime
                                         : v.waitTime})
            log.writeLong(n);
        for (Wave x : a) {
            log.writeInt(x.n);
            log.writeInt(x.valid);
            log.writeInt(x.code);
            log.writeInt(x.opening);
            log.writeLong(x.ex);
            log.writeLong(x.im);
            log.writeLong(x.start - x.due);
            log.writeLong(x.end - x.due);
            log.writeLong(x.close - x.end);
            for (int i = 0; i < x.n; i++) {
                log.writeShort(x.m[i]);
                log.writeShort(x.a[i]);
                log.writeBoolean(x.ok[i]);
                log.writeLong(x.time[i] - x.due);
            }
        }
        log.flush();
        out.writeInt(2);
        out.flush();
    }
    void run(String dir) throws Exception {
        peers();
        try (var log = new DataOutputStream(
                     new BufferedOutputStream(new FileOutputStream(dir + "/node" + id + ".bin")));
                var lock = new FenceLock(Path.of(dir, "owner" + id))) {
            for (;;) {
                int ep = in.readInt();
                if (ep < 0)
                    break;
                lock.install(ep);
                trial(ep, in.readUTF(), in.readUTF(), in.readInt(), in.readInt(), log);
            }
        }
    }
    public static void main(String[] args) throws Exception {
        new Node(Integer.parseInt(args[0]), Integer.parseInt(args[1])).run(args[2]);
    }
}
