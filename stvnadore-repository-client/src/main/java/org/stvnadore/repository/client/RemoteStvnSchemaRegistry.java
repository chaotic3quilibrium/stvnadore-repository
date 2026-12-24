package org.stvnadore.repository.client;

import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.binary.SchemaIdentityStrategy;
import org.stvnadore.core.binary.StvnBinaryDecoder.StvnSchemaRegistry;
import org.stvnadore.core.binary.StvnSchemaHasher;
import org.stvnadore.core.binary.exceptions.PoisonedRegistryPayloadException;
import org.stvnadore.core.binary.exceptions.StvnSerializationException;
import org.stvnadore.core.ir.StvnDefsCatalog;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.stdlib.StvnRepoApi;
import org.stvnadore.core.validation.CatalogValidationOutcome;
import org.stvnadore.core.validation.StvnCatalogSchemaValidator;
import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * Zero-trust, thread-safe caching {@link StvnSchemaRegistry} resolving autonomous Strategy {@code 0x06}
 * ({@link SchemaIdentityStrategy.ExplicitUuid}) and Strategy {@code 0x07}
 * ({@link SchemaIdentityStrategy.ExplicitSha256}) binary wire payloads against a remote
 * {@link StvnSchemaRegistryClient}.
 * <p>
 * Pre-checks bundled {@link StvnRepoApi} control-plane types in {@code O(1)} without network I/O,
 * verifies Document CAS preimages and per-{@code :Type} {@link StvnSchemaHasher} wire digests locally
 * before populating its in-memory cache, and fails closed with {@link PoisonedRegistryPayloadException}
 * on any tampered payload or wire digest mismatch.
 *
 * @since 2.1.0
 */
public final class RemoteStvnSchemaRegistry implements StvnSchemaRegistry {

    private static final BooleanSupplier THREAD_INTERRUPT_CHECK = () -> Thread.currentThread().isInterrupted();

    private final StvnSchemaRegistryClient client;
    private final WireLookupHints hints;
    private final WireRepresentation fetchRepresentation;
    private final ConcurrentHashMap<UUID, StvnSchema> verifiedByUuid = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ByteArrayKey, StvnSchema> verifiedBySha256 = new ConcurrentHashMap<>();

    /**
     * Constructs a zero-trust remote wire schema registry using no disambiguation hints
     * and {@link WireRepresentation#STVN_BINARY} ({@code 0x88} {@code .stvn_bd}) downloads.
     *
     * @param client backing Pure-STVN schema registry client
     */
    public RemoteStvnSchemaRegistry(StvnSchemaRegistryClient client) {
        this(client, WireLookupHints.NONE, WireRepresentation.STVN_BINARY);
    }

    /**
     * Constructs a zero-trust remote wire schema registry with optional {@link WireLookupHints}.
     *
     * @param client backing Pure-STVN schema registry client
     * @param hints  optional domain and symbol FQNI disambiguation hints
     */
    public RemoteStvnSchemaRegistry(StvnSchemaRegistryClient client, WireLookupHints hints) {
        this(client, hints, WireRepresentation.STVN_BINARY);
    }

    /**
     * Constructs a zero-trust remote wire schema registry with explicit {@link WireLookupHints}
     * and download {@link WireRepresentation}.
     *
     * @param client              backing Pure-STVN schema registry client
     * @param hints               optional domain and symbol FQNI disambiguation hints
     * @param fetchRepresentation {@link WireRepresentation#STVN_BINARY} ({@code .stvn_bd}) or {@link WireRepresentation#STVN_TEXT} ({@code .stvn_d})
     */
    public RemoteStvnSchemaRegistry(
        StvnSchemaRegistryClient client,
        WireLookupHints hints,
        WireRepresentation fetchRepresentation
    ) {
        this.client = client;
        this.hints = hints;
        this.fetchRepresentation = fetchRepresentation;
    }

    /**
     * Resolves a verified Pure-IR {@link StvnSchema} for Strategy {@code 0x06} ({@link SchemaIdentityStrategy.ExplicitUuid})
     * or Strategy {@code 0x07} ({@link SchemaIdentityStrategy.ExplicitSha256}).
     *
     * @param strategy binary header identity strategy
     * @return verified non-null {@link StvnSchema}
     * @throws PoisonedRegistryPayloadException if the remote server returns tampered CAS data or a schema whose types do not match {@code strategy}
     * @throws StvnSerializationException       if the wire digest is not found, ambiguous, unauthorized, blocked, or unreachable
     */
    @Override
    public StvnSchema lookup(SchemaIdentityStrategy strategy) {
        return switch (strategy) {
            case SchemaIdentityStrategy.ExplicitUuid(var wireUuid) -> resolveByUuid(wireUuid);
            case SchemaIdentityStrategy.ExplicitSha256(var wireSha256) -> resolveBySha256(wireSha256);
            default -> throw new StvnSerializationException(
                "RemoteStvnSchemaRegistry supports Strategy 0x06 (ExplicitUuid) and Strategy 0x07 (ExplicitSha256), "
                    + "received strategy code 0x" + Integer.toHexString(strategy.code()).toUpperCase(Locale.ROOT) + "."
            );
        };
    }

    /**
     * Resolves and caches a verified {@link StvnSchema} by its Strategy {@code 0x06} 128-bit UUIDv8 wire digest.
     *
     * @param wireUuid 128-bit Strategy {@code 0x06} UUIDv8 wire digest
     * @return verified {@link StvnSchema}
     * @throws PoisonedRegistryPayloadException on CAS tampering or wire-digest mismatch
     * @throws StvnSerializationException       on missing, ambiguous, unauthorized, or unreachable schema lookup
     */
    public StvnSchema resolveByUuid(UUID wireUuid) {
        Optional<StvnSchema> bundled = StvnRepoApi.findSchemaByWireUuid(wireUuid);
        if (bundled.isPresent()) {
            return bundled.get();
        }
        Optional<StvnSchema> cached = Optional.ofNullable(verifiedByUuid.get(wireUuid));
        if (cached.isPresent()) {
            return cached.get();
        }

        String uuidKey = wireUuid.toString().toLowerCase(Locale.ROOT);
        WireSchemaFetchResult fetched = client.fetchByWireUuidWithSymbol(
            uuidKey,
            hints,
            fetchRepresentation,
            THREAD_INTERRUPT_CHECK
        );
        StvnDefsCatalog catalog = validateFetchedCatalog(uuidKey, fetched.outcome());
        return verifyAndIndexByUuid(wireUuid, uuidKey, fetched.matchedSymbolFqni(), catalog);
    }

    /**
     * Resolves and caches a verified {@link StvnSchema} by its Strategy {@code 0x07} 32-byte SHA-256 wire digest.
     *
     * @param wireSha256 32-byte Strategy {@code 0x07} SHA-256 wire digest
     * @return verified {@link StvnSchema}
     * @throws PoisonedRegistryPayloadException on CAS tampering or wire-digest mismatch
     * @throws StvnSerializationException       on missing, ambiguous, unauthorized, or unreachable schema lookup
     */
    public StvnSchema resolveBySha256(byte[] wireSha256) {
        if (wireSha256.length != 32) {
            throw new StvnSerializationException(
                "Strategy 0x07 wire SHA-256 digest must be 32 bytes, got: " + wireSha256.length
            );
        }
        Optional<StvnSchema> bundled = StvnRepoApi.findSchemaByWireSha256(wireSha256);
        if (bundled.isPresent()) {
            return bundled.get();
        }
        ByteArrayKey lookupKey = new ByteArrayKey(wireSha256);
        Optional<StvnSchema> cached = Optional.ofNullable(verifiedBySha256.get(lookupKey));
        if (cached.isPresent()) {
            return cached.get();
        }

        String hexKey = HexFormat.of().formatHex(wireSha256);
        WireSchemaFetchResult fetched = client.fetchByWireSha256WithSymbol(
            hexKey,
            hints,
            fetchRepresentation,
            THREAD_INTERRUPT_CHECK
        );
        StvnDefsCatalog catalog = validateFetchedCatalog(hexKey, fetched.outcome());
        return verifyAndIndexBySha256(lookupKey, hexKey, fetched.matchedSymbolFqni(), catalog);
    }

    /**
     * Returns the count of verified nominal {@code :Type} schemas cached by Strategy {@code 0x07} SHA-256 digest.
     *
     * @return cached nominal type count
     */
    public int cachedTypeCount() {
        return verifiedBySha256.size();
    }

    private static StvnDefsCatalog validateFetchedCatalog(String lookupKey, SchemaFetchOutcome outcome) {
        return switch (outcome) {
            case SchemaFetchOutcome.TamperedPayloadRejected(var expected, var computed) ->
                throw new PoisonedRegistryPayloadException(
                    "Remote schema registry returned tampered CAS payload for wire digest '"
                        + lookupKey + "': expected CAS " + expected + ", computed " + computed + "."
                );
            case SchemaFetchOutcome.FoundText(var schemaName, var casHash, var stvnDefsSource) ->
                extractVerifiedCatalogFromText(lookupKey, schemaName, casHash, stvnDefsSource);
            case SchemaFetchOutcome.FoundBinary(var schemaName, var casHash, var stvnBdBytes) ->
                extractVerifiedCatalogFromBinary(lookupKey, schemaName, casHash, stvnBdBytes);
            case SchemaFetchOutcome.NotFound(var missingKey) ->
                throw new StvnSerializationException(
                    "No schema in remote registry exports a nominal type matching wire digest '" + missingKey + "'."
                );
            case SchemaFetchOutcome.AmbiguousWireType(var ambiguous) ->
                throw new StvnSerializationException(
                    "Wire digest '" + ambiguous.lookupKey() + "' matched "
                        + ambiguous.candidateSchemas().size()
                        + " distinct schemas; supply domain or symbol FQNI hints to disambiguate."
                );
            case SchemaFetchOutcome.AuthenticationFailed(var message) ->
                throw new StvnSerializationException(
                    "Remote schema registry rejected authentication during wire lookup '" + lookupKey + "': " + message
                );
            case SchemaFetchOutcome.InsecureTransportBlocked(var targetUrl) ->
                throw new StvnSerializationException(
                    "Blocked insecure cleartext HTTP authentication to '" + targetUrl + "' during wire lookup."
                );
            case SchemaFetchOutcome.TransportFailure(var endpoint, var reason) ->
                throw new StvnSerializationException(
                    "Remote schema registry transport failed at '" + endpoint + "': " + reason
                );
        };
    }

    private static StvnDefsCatalog extractVerifiedCatalogFromText(
        String lookupKey,
        String schemaName,
        String expectedCasHash,
        String stvnDefsSource
    ) {
        CatalogValidationOutcome validation =
            StvnCatalogSchemaValidator.validateForRepository(stvnDefsSource, schemaName);
        return switch (validation) {
            case CatalogValidationOutcome.Rejected rejected ->
                throw new PoisonedRegistryPayloadException(
                    "Downloaded textual schema '" + schemaName + "' for wire digest '" + lookupKey
                        + "' failed local Gate 1/2 verification: " + rejected.errors().getFirst().message()
                );
            case CatalogValidationOutcome.Valid valid -> {
                if (!expectedCasHash.equalsIgnoreCase(valid.casHash())) {
                    throw new PoisonedRegistryPayloadException(
                        "Downloaded textual schema '" + schemaName + "' CAS mismatch: expected "
                            + expectedCasHash + ", computed " + valid.casHash() + "."
                    );
                }
                yield valid.document().defs();
            }
        };
    }

    private static StvnDefsCatalog extractVerifiedCatalogFromBinary(
        String lookupKey,
        String schemaName,
        String expectedCasHash,
        byte[] stvnBdBytes
    ) {
        String bdName = schemaName.endsWith(StvnVocabulary.EXT_STVN_D)
            ? schemaName.substring(0, schemaName.length() - StvnVocabulary.EXT_STVN_D.length())
                + StvnVocabulary.EXT_STVN_BD
            : schemaName;
        CatalogValidationOutcome validation =
            StvnCatalogSchemaValidator.validateBinaryForRepository(stvnBdBytes, bdName);
        return switch (validation) {
            case CatalogValidationOutcome.Rejected rejected ->
                throw new PoisonedRegistryPayloadException(
                    "Downloaded binary schema '" + bdName + "' for wire digest '" + lookupKey
                        + "' failed local Gate 1/2 verification: " + rejected.errors().getFirst().message()
                );
            case CatalogValidationOutcome.Valid valid -> {
                if (!expectedCasHash.equalsIgnoreCase(valid.casHash())) {
                    throw new PoisonedRegistryPayloadException(
                        "Downloaded binary schema '" + bdName + "' CAS mismatch: expected "
                            + expectedCasHash + ", computed " + valid.casHash() + "."
                    );
                }
                yield valid.document().defs();
            }
        };
    }

    private StvnSchema verifyAndIndexByUuid(
        UUID requestedUuid,
        String uuidKey,
        Optional<String> matchedSymbolFqni,
        StvnDefsCatalog catalog
    ) {
        Optional<StvnSchema> pinnedHeaderSchema = Optional.empty();
        if (matchedSymbolFqni.isPresent()) {
            String fqni = matchedSymbolFqni.get();
            Optional<StvnSchema> namedOpt = catalog.findType(fqni);
            if (namedOpt.isEmpty()) {
                throw new PoisonedRegistryPayloadException(
                    "Remote header X-STVN-Symbol-FQNI '" + fqni
                        + "' does not exist in downloaded schema catalog for wire UUID '" + uuidKey + "'."
                );
            }
            UUID namedUuid = StvnSchemaHasher.hashSchema(namedOpt.get());
            if (!requestedUuid.equals(namedUuid)) {
                throw new PoisonedRegistryPayloadException(
                    "Remote symbol '" + fqni + "' computed UUIDv8 '" + namedUuid
                        + "', which does not match requested Strategy 0x06 UUIDv8 '" + uuidKey + "'."
                );
            }
            pinnedHeaderSchema = namedOpt;
        }

        Map<UUID, StvnSchema> stagedUuid = new LinkedHashMap<>();
        Map<ByteArrayKey, StvnSchema> stagedSha = new LinkedHashMap<>();
        Optional<StvnSchema> matched = pinnedHeaderSchema;

        for (StvnSchema nominalSchema : catalog.nominalTypes().values()) {
            UUID computedUuid = StvnSchemaHasher.hashSchema(nominalSchema);
            ByteArrayKey computedSha = new ByteArrayKey(StvnSchemaHasher.computeSha256(nominalSchema));
            stagedUuid.putIfAbsent(computedUuid, nominalSchema);
            stagedSha.putIfAbsent(computedSha, nominalSchema);
            if (matched.isEmpty() && requestedUuid.equals(computedUuid)) {
                matched = Optional.of(nominalSchema);
            }
        }

        if (matched.isEmpty()) {
            throw new PoisonedRegistryPayloadException(
                "Poisoned registry response: downloaded schema exports zero nominal types matching requested "
                    + "Strategy 0x06 wire UUID '" + uuidKey + "'."
            );
        }

        stagedUuid.forEach(verifiedByUuid::putIfAbsent);
        stagedSha.forEach(verifiedBySha256::putIfAbsent);
        return matched.get();
    }

    private StvnSchema verifyAndIndexBySha256(
        ByteArrayKey requestedShaKey,
        String hexKey,
        Optional<String> matchedSymbolFqni,
        StvnDefsCatalog catalog
    ) {
        Optional<StvnSchema> pinnedHeaderSchema = Optional.empty();
        if (matchedSymbolFqni.isPresent()) {
            String fqni = matchedSymbolFqni.get();
            Optional<StvnSchema> namedOpt = catalog.findType(fqni);
            if (namedOpt.isEmpty()) {
                throw new PoisonedRegistryPayloadException(
                    "Remote header X-STVN-Symbol-FQNI '" + fqni
                        + "' does not exist in downloaded schema catalog for wire SHA-256 '" + hexKey + "'."
                );
            }
            ByteArrayKey namedSha = new ByteArrayKey(StvnSchemaHasher.computeSha256(namedOpt.get()));
            if (!requestedShaKey.equals(namedSha)) {
                throw new PoisonedRegistryPayloadException(
                    "Remote symbol '" + fqni + "' computed a Strategy 0x07 SHA-256 digest that does not match '"
                        + hexKey + "'."
                );
            }
            pinnedHeaderSchema = namedOpt;
        }

        Map<UUID, StvnSchema> stagedUuid = new LinkedHashMap<>();
        Map<ByteArrayKey, StvnSchema> stagedSha = new LinkedHashMap<>();
        Optional<StvnSchema> matched = pinnedHeaderSchema;

        for (StvnSchema nominalSchema : catalog.nominalTypes().values()) {
            UUID computedUuid = StvnSchemaHasher.hashSchema(nominalSchema);
            ByteArrayKey computedSha = new ByteArrayKey(StvnSchemaHasher.computeSha256(nominalSchema));
            stagedUuid.putIfAbsent(computedUuid, nominalSchema);
            stagedSha.putIfAbsent(computedSha, nominalSchema);
            if (matched.isEmpty() && requestedShaKey.equals(computedSha)) {
                matched = Optional.of(nominalSchema);
            }
        }

        if (matched.isEmpty()) {
            throw new PoisonedRegistryPayloadException(
                "Poisoned registry response: downloaded schema exports zero nominal types matching requested "
                    + "Strategy 0x07 wire SHA-256 '" + hexKey + "'."
            );
        }

        stagedUuid.forEach(verifiedByUuid::putIfAbsent);
        stagedSha.forEach(verifiedBySha256::putIfAbsent);
        return matched.get();
    }

    private record ByteArrayKey(byte[] bytes) {
        private ByteArrayKey {
            bytes = Arrays.copyOf(bytes, bytes.length);
        }

        @Override
        public boolean equals(Object other) {
            return (this == other) || (
                other instanceof ByteArrayKey that && Arrays.equals(this.bytes, that.bytes)
            );
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }
    }
}
