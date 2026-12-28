package org.stvnadore.repository.protocol;

import org.stvnadore.core.stdlib.StvnRepoApi.SymbolRootKind;

import java.util.Optional;

/**
 * Exported nominal type or constant summary projected into {@code schema_symbol_catalog}
 * ({@code :org/stvnadore/repo/v1/SymbolSummary}).
 *
 * @param symbolFqni fully qualified nominal identifier (for example {@code :commerce/OrderRecord} or {@code #commerce/USD})
 * @param category   declaration category ({@link SymbolCategory#TYPE} or {@link SymbolCategory#CONSTANT})
 * @param rootKind   bijective root STVN type constructor ({@link SymbolRootKind})
 * @param typeSha256 optional 64-character lowercase Strategy {@code 0x07} wire SHA-256 digest (present on {@code #TYPE})
 * @param typeUuidV8 optional 36-character lowercase Strategy {@code 0x06} wire UUIDv8 digest (present on {@code #TYPE})
 * @since 2.1.0
 */
public record SymbolSummary(
    String symbolFqni,
    SymbolCategory category,
    SymbolRootKind rootKind,
    Optional<String> typeSha256,
    Optional<String> typeUuidV8
) {
}
