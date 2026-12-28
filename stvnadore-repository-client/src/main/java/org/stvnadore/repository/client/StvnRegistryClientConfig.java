package org.stvnadore.repository.client;

import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Immutable Tier 1 configuration governing {@link StvnSchemaRegistryClient} transport timeouts,
 * dynamic Bearer credential provisioning, loopback cleartext HTTP guards, and Pure-STVN wire framing.
 *
 * @param baseUri               normalized base HTTP or HTTPS URI of the target schema registry
 * @param connectTimeout        positive TCP connection establishment timeout (default {@code 3000 ms})
 * @param readTimeout           positive per-request response read timeout (default {@code 10000 ms})
 * @param bearerTokenSupplier   lazy supplier resolving an optional Bearer credential without exposing secrets in {@link #toString()}
 * @param allowInsecureHttpAuth {@code true} only when an explicit operator override permits sending Bearer credentials over non-loopback {@code http://}
 * @param preferredWireMode     preferred control-plane {@link WireRepresentation} (default {@link WireRepresentation#STVN_BINARY})
 * @since 2.1.0
 */
public record StvnRegistryClientConfig(
    URI baseUri,
    Duration connectTimeout,
    Duration readTimeout,
    Supplier<Optional<String>> bearerTokenSupplier,
    boolean allowInsecureHttpAuth,
    WireRepresentation preferredWireMode
) {
    /** Default TCP connect timeout ({@code 3000 ms}). */
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofMillis(3000L);

    /** Default HTTP response read timeout ({@code 10000 ms}). */
    public static final Duration DEFAULT_READ_TIMEOUT = Duration.ofMillis(10000L);

    /**
     * Validates URI structure, strips trailing path slashes, rejects URI-embedded credentials,
     * and enforces positive timeout durations.
     *
     * @param baseUri               target registry base URI
     * @param connectTimeout        TCP connect timeout
     * @param readTimeout           HTTP read timeout
     * @param bearerTokenSupplier   Bearer token supplier
     * @param allowInsecureHttpAuth non-loopback cleartext HTTP auth override
     * @param preferredWireMode     preferred STVN control-plane wire representation
     * @throws IllegalArgumentException if {@code baseUri} is invalid or timeouts are non-positive
     */
    public StvnRegistryClientConfig {
        baseUri = normalizeAndValidateBaseUri(baseUri);
        if (connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("connectTimeout must be strictly positive, got: " + connectTimeout);
        }
        if (readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("readTimeout must be strictly positive, got: " + readTimeout);
        }
    }

    /**
     * Creates a default configuration for {@code baseUri} using {@code 3000 ms} connect timeout,
     * {@code 10000 ms} read timeout, no Bearer token, {@code allowInsecureHttpAuth = false},
     * and {@link WireRepresentation#STVN_BINARY}.
     *
     * @param baseUri target registry base URI
     * @return default immutable {@link StvnRegistryClientConfig}
     */
    public static StvnRegistryClientConfig of(URI baseUri) {
        return builder(baseUri).build();
    }

    /**
     * Creates a default configuration parsed from {@code baseUrl}.
     *
     * @param baseUrl target registry base URL string (for example {@code "http://127.0.0.1:8080"})
     * @return default immutable {@link StvnRegistryClientConfig}
     * @throws IllegalArgumentException if {@code baseUrl} is not a valid HTTP or HTTPS URI
     */
    public static StvnRegistryClientConfig of(String baseUrl) {
        return builder(baseUrl).build();
    }

    /**
     * Opens a fluent {@link Builder} rooted at {@code baseUri}.
     *
     * @param baseUri target registry base URI
     * @return new fluent {@link Builder}
     */
    public static Builder builder(URI baseUri) {
        return new Builder(baseUri);
    }

    /**
     * Opens a fluent {@link Builder} rooted at {@code baseUrl}.
     *
     * @param baseUrl target registry base URL string
     * @return new fluent {@link Builder}
     * @throws IllegalArgumentException if {@code baseUrl} is blank or malformed
     */
    public static Builder builder(String baseUrl) {
        if (baseUrl.isBlank()) {
            throw new IllegalArgumentException("Registry base URL must not be blank.");
        }
        return new Builder(URI.create(baseUrl.trim()));
    }

    /**
     * Evaluates {@link #bearerTokenSupplier()} and returns a trimmed non-empty Bearer token if configured.
     *
     * @return optional non-empty Bearer token
     */
    public Optional<String> resolveBearerToken() {
        return bearerTokenSupplier.get()
            .map(String::trim)
            .filter(token -> !token.isEmpty());
    }

    /**
     * Evaluates offline whether sending a request with {@code activeBearerToken} violates the non-loopback
     * cleartext {@code http://} authentication prohibition ({@code D5.2-A}).
     *
     * @param activeBearerToken resolved Bearer token for the outbound request
     * @return {@code true} when {@code activeBearerToken} is present, scheme is {@code http},
     *         {@code !allowInsecureHttpAuth}, and host is not a loopback address
     */
    public boolean isInsecureCleartextAuthBlocked(Optional<String> activeBearerToken) {
        if (activeBearerToken.isEmpty() || allowInsecureHttpAuth) {
            return false;
        }
        String scheme = Optional.ofNullable(baseUri.getScheme()).orElse("");
        if (!"http".equalsIgnoreCase(scheme)) {
            return false;
        }
        String host = Optional.ofNullable(baseUri.getHost()).orElse("");
        return !isLoopbackHost(host);
    }

    /**
     * Pure lexical loopback check avoiding network DNS lookups.
     *
     * @param rawHost candidate URI host component (including bracketed IPv6 literals such as {@code "[::1]"})
     * @return {@code true} if {@code rawHost} represents a loopback host
     */
    public static boolean isLoopbackHost(String rawHost) {
        String trimmed = rawHost.trim();
        if (trimmed.length() >= 2 && trimmed.charAt(0) == '[' && trimmed.charAt(trimmed.length() - 1) == ']') {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        String normalized = trimmed.toLowerCase(Locale.ROOT);
        return "localhost".equals(normalized)
            || "127.0.0.1".equals(normalized)
            || "::1".equals(normalized)
            || "0:0:0:0:0:0:0:1".equals(normalized);
    }

    /**
     * Formats configuration metadata while redacting {@link #bearerTokenSupplier()} to prevent credential leaks.
     *
     * @return redacted configuration description
     */
    @Override
    public String toString() {
        return "StvnRegistryClientConfig[baseUri=" + baseUri
            + ", connectTimeout=" + connectTimeout
            + ", readTimeout=" + readTimeout
            + ", allowInsecureHttpAuth=" + allowInsecureHttpAuth
            + ", preferredWireMode=" + preferredWireMode + "]";
    }

    private static URI normalizeAndValidateBaseUri(URI candidate) {
        String scheme = Optional.ofNullable(candidate.getScheme())
            .map(s -> s.toLowerCase(Locale.ROOT))
            .orElse("");
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException(
                "Registry base URI must use 'http' or 'https' scheme, got: " + candidate
            );
        }
        Optional<String> userInfo = Optional.ofNullable(candidate.getRawUserInfo()).filter(u -> !u.isEmpty());
        if (userInfo.isPresent()) {
            throw new IllegalArgumentException("Registry base URI must not embed user-info credentials.");
        }
        String host = Optional.ofNullable(candidate.getHost()).orElse("");
        if (host.isBlank()) {
            throw new IllegalArgumentException("Registry base URI must declare a valid host: " + candidate);
        }
        Optional<String> query = Optional.ofNullable(candidate.getRawQuery()).filter(q -> !q.isEmpty());
        Optional<String> fragment = Optional.ofNullable(candidate.getRawFragment()).filter(f -> !f.isEmpty());
        if (query.isPresent() || fragment.isPresent()) {
            throw new IllegalArgumentException("Registry base URI must not contain query or fragment components: " + candidate);
        }
        String rawPath = Optional.ofNullable(candidate.getRawPath()).orElse("");
        while (rawPath.endsWith("/")) {
            rawPath = rawPath.substring(0, rawPath.length() - 1);
        }
        StringBuilder normalized = new StringBuilder();
        normalized.append(scheme).append("://").append(host);
        if (candidate.getPort() > 0) {
            normalized.append(':').append(candidate.getPort());
        }
        normalized.append(rawPath);
        return URI.create(normalized.toString());
    }

    /**
     * Fluent builder for {@link StvnRegistryClientConfig}.
     *
     * @since 2.1.0
     */
    public static final class Builder {
        private final URI baseUri;
        private Duration connectTimeout = DEFAULT_CONNECT_TIMEOUT;
        private Duration readTimeout = DEFAULT_READ_TIMEOUT;
        private Supplier<Optional<String>> bearerTokenSupplier = Optional::empty;
        private boolean allowInsecureHttpAuth;
        private WireRepresentation preferredWireMode = WireRepresentation.STVN_BINARY;

        private Builder(URI baseUri) {
            this.baseUri = baseUri;
        }

        /**
         * Sets the TCP connect timeout.
         *
         * @param connectTimeout positive connect timeout duration
         * @return this builder
         */
        public Builder connectTimeout(Duration connectTimeout) {
            this.connectTimeout = connectTimeout;
            return this;
        }

        /**
         * Sets the TCP connect timeout in milliseconds.
         *
         * @param connectTimeoutMs positive connect timeout in milliseconds
         * @return this builder
         */
        public Builder connectTimeoutMillis(long connectTimeoutMs) {
            this.connectTimeout = Duration.ofMillis(connectTimeoutMs);
            return this;
        }

        /**
         * Sets the per-request response read timeout.
         *
         * @param readTimeout positive read timeout duration
         * @return this builder
         */
        public Builder readTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
            return this;
        }

        /**
         * Sets the per-request response read timeout in milliseconds.
         *
         * @param readTimeoutMs positive read timeout in milliseconds
         * @return this builder
         */
        public Builder readTimeoutMillis(long readTimeoutMs) {
            this.readTimeout = Duration.ofMillis(readTimeoutMs);
            return this;
        }

        /**
         * Configures a static Bearer token string (blank strings map to {@link Optional#empty()}).
         *
         * @param token raw Bearer token value
         * @return this builder
         */
        public Builder bearerToken(String token) {
            Optional<String> normalized = Optional.of(token.trim()).filter(t -> !t.isEmpty());
            this.bearerTokenSupplier = () -> normalized;
            return this;
        }

        /**
         * Configures an optional static Bearer token.
         *
         * @param tokenOpt optional Bearer token value
         * @return this builder
         */
        public Builder bearerToken(Optional<String> tokenOpt) {
            Optional<String> normalized = tokenOpt.map(String::trim).filter(t -> !t.isEmpty());
            this.bearerTokenSupplier = () -> normalized;
            return this;
        }

        /**
         * Configures a dynamic Bearer token supplier (such as IntelliJ {@code PasswordSafe} lookup).
         *
         * @param bearerTokenSupplier supplier returning the current optional Bearer token
         * @return this builder
         */
        public Builder bearerTokenSupplier(Supplier<Optional<String>> bearerTokenSupplier) {
            this.bearerTokenSupplier = bearerTokenSupplier;
            return this;
        }

        /**
         * Controls whether Bearer credentials may be transmitted over non-loopback {@code http://}.
         *
         * @param allowInsecureHttpAuth {@code true} only for explicit local/container testing overrides
         * @return this builder
         */
        public Builder allowInsecureHttpAuth(boolean allowInsecureHttpAuth) {
            this.allowInsecureHttpAuth = allowInsecureHttpAuth;
            return this;
        }

        /**
         * Sets the preferred Pure-STVN wire representation for control-plane requests.
         *
         * @param preferredWireMode {@link WireRepresentation#STVN_BINARY} or {@link WireRepresentation#STVN_TEXT}
         * @return this builder
         */
        public Builder preferredWireMode(WireRepresentation preferredWireMode) {
            this.preferredWireMode = preferredWireMode;
            return this;
        }

        /**
         * Builds the immutable {@link StvnRegistryClientConfig}.
         *
         * @return validated {@link StvnRegistryClientConfig}
         */
        public StvnRegistryClientConfig build() {
            return new StvnRegistryClientConfig(
                baseUri,
                connectTimeout,
                readTimeout,
                bearerTokenSupplier,
                allowInsecureHttpAuth,
                preferredWireMode
            );
        }
    }
}
