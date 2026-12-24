import org.jspecify.annotations.NullMarked;

/**
 * Unshaded Pure-STVN repository control-plane protocol domain model, wire codecs, and Java 21 HTTP client module.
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
}
