import org.jspecify.annotations.NullMarked;

/**
 * Unshaded Pure-STVN repository control-plane protocol domain model, wire codecs,
 * Java 21 HTTP client SDK, zero-trust wire schema registry, and headless CI/CD CLI module.
 *
 * @since 2.1.0
 */
@NullMarked
module org.stvnadore.repository.client {
    requires transitive org.stvnadore.core;
    requires transitive java.net.http;
    requires transitive static org.jspecify;

    exports org.stvnadore.repository.protocol;
    exports org.stvnadore.repository.codec;
    exports org.stvnadore.repository.client;
    exports org.stvnadore.repository.cli;
}
