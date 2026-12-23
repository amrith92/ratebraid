package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Charge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import static io.ratebraid.exposure.Transactions.id;

/** Immutable, independently provisioned topology. Each member has one non-clonable durable history. */
public final class EscrowPlan {
    public record Budget(String name, String unit, long initial, ExposureAuthority.Mode mode) {
        public Budget {
            id(name);
            id(unit);
            Objects.requireNonNull(mode);
            if (initial < 0) {
                throw new IllegalArgumentException("negative capacity");
            }
        }
    }

    private final String fingerprint;
    private final PublicKey issuer;
    private final List<PublicKey> keys;
    private final List<Budget> budgets;

    public EscrowPlan(String deployment, List<PublicKey> keys, List<Budget> budgets) {
        this(deployment, keys, budgets, null);
    }

    public EscrowPlan(String deployment, List<PublicKey> keys, List<Budget> budgets, PublicKey issuer) {
        this.issuer = issuer;
        this.keys = List.copyOf(keys);
        this.budgets = budgets.stream().sorted(Comparator.comparing(Budget::name)).toList();
        var encoded = this.keys.stream().map(k -> Base64.getEncoder().encodeToString(k.getEncoded())).toList();
        if (encoded.isEmpty() || encoded.stream().distinct().count() != encoded.size()
                || this.budgets.isEmpty()
                || this.budgets.stream().map(Budget::name).distinct().count() != this.budgets.size()) {
            throw new IllegalArgumentException("unique members and budgets required");
        }
        StringBuilder plan = new StringBuilder("ratebraid.escrow.v1|").append(id(deployment));
        if (issuer != null) {
            String authority = Base64.getEncoder().encodeToString(issuer.getEncoded());
            if (encoded.contains(authority)) {
                throw new IllegalArgumentException("use an independent grant authority");
            }
            plan.append("|issuer:").append(authority);
        } else if (this.budgets.stream().anyMatch(b -> b.mode() == ExposureAuthority.Mode.RENEWABLE)) {
            throw new IllegalArgumentException("renewable budgets require a grant authority");
        }
        encoded.forEach(k -> plan.append('|').append(k));
        for (Budget b : this.budgets) {
            plan.append('|').append(b.name()).append(',').append(b.unit())
                    .append(',').append(b.initial()).append(',').append(b.mode());
        }
        fingerprint = HexFormat.of().formatHex(digest(plan.toString()));
    }

    public int home(String request) {
        return Math.floorMod(java.nio.ByteBuffer.wrap(digest(id(request))).getInt(), keys.size());
    }

    private static byte[] digest(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    String book(int shard) {
        Objects.checkIndex(shard, keys.size());
        return fingerprint + "." + shard;
    }

    PublicKey issuer() {
        if (issuer == null) {
            throw new IllegalStateException("fixed plan");
        }
        return issuer;
    }

    PublicKey key(int shard) {
        return keys.get(shard);
    }

    List<Budget> budgets() {
        return budgets;
    }

    long share(Budget budget, int shard) {
        long initial = budget.initial();
        return initial / keys.size() + (shard < initial % keys.size() ? 1 : 0);
    }

    static String vector(List<Charge> charges) {
        StringBuilder text = new StringBuilder();
        for (Charge c : charges) {
            text.append('|').append(c.budget()).append(',').append(c.unit()).append(',').append(c.amount());
        }
        return text.toString();
    }
}
