package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Outcome;
import io.ratebraid.exposure.ExposureLedger.Usage;

import java.security.GeneralSecurityException;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * Durable admission for a canonical, immutable intent. The selected implementation and
 * request home must remain stable across retries. Exceptions can leave the outcome
 * unknown. Retry with the original intent. Ledger idempotence does not deduplicate
 * execution of an external operation.
 */
public interface WeightedAdmission {
    /** Hold every coordinate or decline without any hold. Replays return current state. */
    Outcome reserve(Intent intent) throws SQLException, GeneralSecurityException;

    /** Empty means no durable decision yet. A miss may still be in progress. */
    Optional<Outcome> status(Intent intent) throws SQLException;

    /** Consume the full hold. */
    Outcome commit(Intent intent) throws SQLException;

    /** Consume the final measured vector bounded by the hold. Refund the difference. */
    Outcome settle(Intent intent, List<Usage> actual) throws SQLException;

    /** The stored final usage, when committed. */
    Optional<List<Usage>> settled(Intent intent) throws SQLException;

    /** Return an unused hold. */
    Outcome release(Intent intent) throws SQLException;
}
