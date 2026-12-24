package org.stvnadore.repository.protocol;

/**
 * Operational immutability mode of an STVN Schema Registry server ({@code :org/stvnadore/repo/v1/RegistryMode}).
 *
 * @since 2.1.0
 */
public enum RegistryMode {
    /**
     * Production and staging mode enforcing permanent schema immutability and disabling all sandbox endpoints.
     */
    IMMUTABLE,

    /**
     * Local inner-loop development mode keeping {@code POST} fail-closed while enabling compare-and-swap
     * {@code If-Match-CAS} draft rebinding and explicit sandbox resets.
     */
    LOCAL_SANDBOX
}
