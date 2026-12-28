package org.stvnadore.repository.protocol;

/**
 * Cataloged symbol declaration category inside an STVN definitions schema ({@code :org/stvnadore/repo/v1/SymbolCategory}).
 *
 * @since 2.1.0
 */
public enum SymbolCategory {
    /**
     * Exported nominal type definition ({@code :Type}).
     */
    TYPE,

    /**
     * Exported typed constant definition ({@code #CONST}).
     */
    CONSTANT
}
