package org.stvnadore.repository.client;

import org.stvnadore.repository.protocol.AmbiguousWireTypeError;

import java.util.Arrays;
import java.util.Objects;

/**
 * Tier 1 sealed VOP outcome hierarchy for schema artifact retrieval and client-side CAS preimage verification
 * ({@code GET /api/v1/schemas/{name}/source}, {@code /api/v1/schemas/cas/{hash}},
 * {@code /api/v1/schemas/wire-sha256/{typeHash}}, and {@code /api/v1/schemas/wire-uuid/{uuid}}).
 *
 * @since 2.1.0
 */
public sealed interface SchemaFetchOutcome permits
    SchemaFetchOutcome.FoundText,
    SchemaFetchOutcome.FoundBinary,
    SchemaFetchOutcome.AmbiguousWireType,
    SchemaFetchOutcome.NotFound,
    SchemaFetchOutcome.TamperedPayloadRejected,
    SchemaFetchOutcome.AuthenticationFailed,
    SchemaFetchOutcome.InsecureTransportBlocked,
    SchemaFetchOutcome.TransportFailure {

    /**
     * {@code HTTP 200 OK} ({@code application/stvn}): Downloaded UTF-8 {@code .stvn_d} schema source passed
     * local Gate 1/2 validation and canonical flattened SHA-256 Document CAS preimage verification.
     *
     * @param schemaName     verified canonical catalog filename ({@code <name>.<domain>.stvn_d})
     * @param casHash        verified 64-character lowercase hexadecimal SHA-256 Document CAS Hash
     * @param stvnDefsSource verified UTF-8 {@code .stvn_d} definitions source text
     * @since 2.1.0
     */
    record FoundText(
        String schemaName,
        String casHash,
        String stvnDefsSource
    ) implements SchemaFetchOutcome {
    }

    /**
     * {@code HTTP 200 OK} ({@code application/stvn-bin; proto=1}): Downloaded Strategy {@code 0x08} ({@code 0x88})
     * {@code .stvn_bd} binary definitions frame passed CRC-32C, Gate 1/2, and SHA-256 Document CAS preimage verification.
     *
     * @param schemaName  verified canonical catalog filename ({@code <name>.<domain>.stvn_d})
     * @param casHash     verified 64-character lowercase hexadecimal SHA-256 Document CAS Hash
     * @param stvnBdBytes verified Strategy {@code 0x08} ({@code 0x88}) {@code .stvn_bd} binary frame bytes
     * @since 2.1.0
     */
    record FoundBinary(
        String schemaName,
        String casHash,
        byte[] stvnBdBytes
    ) implements SchemaFetchOutcome {

        /**
         * Defensively copies {@code stvnBdBytes} to preserve Tier 1 record immutability.
         *
         * @param schemaName  canonical catalog filename
         * @param casHash     64-hex Document CAS Hash
         * @param stvnBdBytes raw {@code .stvn_bd} frame bytes
         */
        public FoundBinary {
            stvnBdBytes = Arrays.copyOf(stvnBdBytes, stvnBdBytes.length);
        }

        /**
         * Returns a defensive copy of the verified {@code .stvn_bd} binary frame bytes.
         *
         * @return copy of {@code stvnBdBytes}
         */
        @Override
        public byte[] stvnBdBytes() {
            return Arrays.copyOf(stvnBdBytes, stvnBdBytes.length);
        }

        @Override
        public boolean equals(Object other) {
            return (this == other) || (
                other instanceof FoundBinary that
                    && Objects.equals(this.schemaName, that.schemaName)
                    && Objects.equals(this.casHash, that.casHash)
                    && Arrays.equals(this.stvnBdBytes, that.stvnBdBytes)
            );
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(schemaName, casHash);
            return 31 * result + Arrays.hashCode(stvnBdBytes);
        }

        @Override
        public String toString() {
            return "FoundBinary[schemaName=" + schemaName
                + ", casHash=" + casHash
                + ", byteLength=" + stvnBdBytes.length + "]";
        }
    }

    /**
     * {@code HTTP 409 Conflict} ({@code #4 :AmbiguousWireTypeError}): Two or more distinct cataloged schemas
     * export a nominal type sharing the queried Strategy {@code 0x06} or {@code 0x07} wire digest.
     *
     * @param error decoded {@link AmbiguousWireTypeError} listing candidate schemas
     * @since 2.1.0
     */
    record AmbiguousWireType(AmbiguousWireTypeError error) implements SchemaFetchOutcome {
    }

    /**
     * {@code HTTP 404 Not Found}: Requested schema name, Document CAS Hash, or wire type digest was not found.
     *
     * @param key queried schema name, 64-hex Document CAS Hash, 64-hex wire SHA-256, or 36-char wire UUIDv8
     * @since 2.1.0
     */
    record NotFound(String key) implements SchemaFetchOutcome {
    }

    /**
     * Fail-closed client-side cryptographic verification rejection: Downloaded {@code .stvn_d} or {@code .stvn_bd}
     * payload failed compilation/Gate 1–2 validation or produced a canonical flattened SHA-256 digest differing
     * from {@code expectedHash}.
     *
     * @param expectedHash expected 64-hex Document CAS Hash from URI path or {@code X-STVN-Document-CAS} header
     * @param computedHash locally computed 64-hex flattened SHA-256 digest (or tagged invalid-payload SHA-256)
     * @since 2.1.0
     */
    record TamperedPayloadRejected(
        String expectedHash,
        String computedHash
    ) implements SchemaFetchOutcome {
    }

    /**
     * {@code HTTP 401 Unauthorized}: Read authentication is required and Bearer credentials were missing or invalid.
     *
     * @param message Simplified Technical English authentication failure message
     * @since 2.1.0
     */
    record AuthenticationFailed(String message) implements SchemaFetchOutcome {
    }

    /**
     * Offline security rejection: Non-empty Bearer token was configured for a non-loopback {@code http://} URL.
     *
     * @param targetUrl blocked request URL
     * @since 2.1.0
     */
    record InsecureTransportBlocked(String targetUrl) implements SchemaFetchOutcome {
    }

    /**
     * Network transport timeout, connection failure, malformed lookup parameter ({@code HTTP 400}),
     * storage outage ({@code HTTP 503}), cancellation, or wire protocol error.
     *
     * @param endpoint target endpoint URL
     * @param reason   Simplified Technical English failure description
     * @since 2.1.0
     */
    record TransportFailure(String endpoint, String reason) implements SchemaFetchOutcome {
    }
}
