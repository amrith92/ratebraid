package io.ratebraid.core;
final class Seed {
    static final java.util.Random SALTS = new java.util.Random(Long.getLong("salt",17));
}
