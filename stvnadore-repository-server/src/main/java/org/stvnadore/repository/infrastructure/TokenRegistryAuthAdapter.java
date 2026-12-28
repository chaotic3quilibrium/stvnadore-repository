package org.stvnadore.repository.infrastructure;

import org.stvnadore.repository.domain.AuthDecision;
import org.stvnadore.repository.domain.AuthPrincipal;
import org.stvnadore.repository.ports.RegistryAuthPort;
import org.stvnadore.repository.protocol.AuthMode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Constant-time SHA-256 Bearer token implementation of {@link RegistryAuthPort} active when
 * {@code STVN_AUTH_MODE=API_TOKEN}.
 * <p>
 * Stores exclusively 32-byte SHA-256 token digests, evaluates {@link MessageDigest#isEqual(byte[], byte[])}
 * across all configured credentials without early exit, and never logs or echoes raw Bearer tokens.
 *
 * @since 2.1.0
 */
public final class TokenRegistryAuthAdapter implements RegistryAuthPort {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final Pattern POSIX_ID_PATTERN = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_-]{0,63}$");
    private static final Pattern POSIX_DOMAIN_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");
    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");

    /**
     * Immutable pre-hashed Bearer credential binding an {@link AuthPrincipal} to a 32-byte SHA-256 token digest.
     *
     * @param principal   associated caller principal and domain permissions
     * @param tokenSha256 32-byte SHA-256 digest of the UTF-8 Bearer token
     * @since 2.1.0
     */
    public record TokenCredential(AuthPrincipal principal, byte[] tokenSha256) {

        /**
         * Validates 32-byte SHA-256 digest length and defensively clones the byte array.
         *
         * @param principal   caller principal
         * @param tokenSha256 32-byte SHA-256 digest
         */
        public TokenCredential {
            if (tokenSha256.length != 32) {
                throw new IllegalArgumentException("tokenSha256 must be 32 bytes, got: " + tokenSha256.length);
            }
            tokenSha256 = Arrays.copyOf(tokenSha256, tokenSha256.length);
        }

        /**
         * Creates a {@link TokenCredential} from a 64-character hexadecimal SHA-256 digest.
         *
         * @param principalId         caller POSIX principal identifier
         * @param sha256Hex           64-character hexadecimal SHA-256 token digest
         * @param unrestrictedDomains {@code true} when authorized across all non-reserved domains
         * @param allowedDomains      explicit list of authorized POSIX domains
         * @return immutable {@link TokenCredential}
         */
        public static TokenCredential ofSha256Hex(
            String principalId,
            String sha256Hex,
            boolean unrestrictedDomains,
            List<String> allowedDomains
        ) {
            validatePrincipalAndDomains(principalId, unrestrictedDomains, allowedDomains);
            if (!HEX_64_PATTERN.matcher(sha256Hex).matches()) {
                throw new IllegalArgumentException("Token digest must be a 64-character hexadecimal SHA-256 string.");
            }
            byte[] digestBytes = HexFormat.of().parseHex(sha256Hex);
            return new TokenCredential(
                new AuthPrincipal(principalId, unrestrictedDomains, allowedDomains),
                digestBytes
            );
        }

        /**
         * Creates a {@link TokenCredential} by immediately SHA-256 hashing {@code rawToken} and discarding the plaintext.
         *
         * @param principalId         caller POSIX principal identifier
         * @param rawToken            plaintext Bearer token (never retained)
         * @param unrestrictedDomains {@code true} when authorized across all non-reserved domains
         * @param allowedDomains      explicit list of authorized POSIX domains
         * @return immutable {@link TokenCredential}
         */
        public static TokenCredential ofPlaintextToken(
            String principalId,
            String rawToken,
            boolean unrestrictedDomains,
            List<String> allowedDomains
        ) {
            validatePrincipalAndDomains(principalId, unrestrictedDomains, allowedDomains);
            if (rawToken.isBlank()) {
                throw new IllegalArgumentException("Bearer token must not be blank.");
            }
            return new TokenCredential(
                new AuthPrincipal(principalId, unrestrictedDomains, allowedDomains),
                sha256Bytes(rawToken.getBytes(StandardCharsets.UTF_8))
            );
        }

        private static void validatePrincipalAndDomains(
            String principalId,
            boolean unrestrictedDomains,
            List<String> allowedDomains
        ) {
            if (!POSIX_ID_PATTERN.matcher(principalId).matches()) {
                throw new IllegalArgumentException(
                    "Principal ID '" + principalId + "' must match POSIX pattern ^[a-zA-Z_][a-zA-Z0-9_-]{0,63}$."
                );
            }
            for (String domain : allowedDomains) {
                if (!POSIX_DOMAIN_PATTERN.matcher(domain).matches()) {
                    throw new IllegalArgumentException(
                        "Allowed domain '" + domain + "' must match POSIX pattern ^[a-zA-Z0-9_-]{1,64}$."
                    );
                }
            }
            if (!unrestrictedDomains && allowedDomains.isEmpty()) {
                throw new IllegalArgumentException(
                    "Restricted principal '" + principalId + "' must declare at least one allowed domain."
                );
            }
        }
    }

    private final List<TokenCredential> credentials;
    private final boolean readAuthRequired;

    /**
     * Constructs a {@link TokenRegistryAuthAdapter} with pre-hashed credentials.
     *
     * @param credentials      non-empty list of pre-hashed {@link TokenCredential} entries
     * @param readAuthRequired {@code true} when read routes also require a valid Bearer token
     */
    public TokenRegistryAuthAdapter(List<TokenCredential> credentials, boolean readAuthRequired) {
        if (credentials.isEmpty()) {
            throw new IllegalArgumentException("API_TOKEN auth mode requires at least one configured TokenCredential.");
        }
        this.credentials = List.copyOf(credentials);
        this.readAuthRequired = readAuthRequired;
    }

    /**
     * Parses a semicolon-delimited {@code STVN_AUTH_TOKENS} specification of the form
     * {@code <principalId>:<64_hex_sha256>:<domain1,domain2|*>[;...]}.
     *
     * @param configSpec       semicolon-delimited token specification
     * @param readAuthRequired whether read routes require authentication
     * @return configured {@link TokenRegistryAuthAdapter}
     */
    public static TokenRegistryAuthAdapter fromConfigString(String configSpec, boolean readAuthRequired) {
        if (configSpec.isBlank()) {
            throw new IllegalArgumentException("STVN_AUTH_TOKENS must not be blank when STVN_AUTH_MODE=API_TOKEN.");
        }
        String[] entries = configSpec.split(";");
        List<TokenCredential> parsed = new ArrayList<>();
        for (String rawEntry : entries) {
            String trimmed = rawEntry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int firstSep = trimmed.indexOf(':');
            int secondSep = firstSep >= 0 ? trimmed.indexOf(':', firstSep + 1) : -1;
            int extraSep = secondSep >= 0 ? trimmed.indexOf(':', secondSep + 1) : -1;
            if (firstSep <= 0 || secondSep <= firstSep + 1 || secondSep >= trimmed.length() - 1 || extraSep >= 0) {
                throw new IllegalArgumentException(
                    "Malformed STVN_AUTH_TOKENS entry; expected '<principalId>:<64_hex_sha256>:<domains|*>'."
                );
            }
            String principalId = trimmed.substring(0, firstSep).trim();
            String sha256Hex = trimmed.substring(firstSep + 1, secondSep).trim();
            String domainsSpec = trimmed.substring(secondSep + 1).trim();

            if ("*".equals(domainsSpec)) {
                parsed.add(TokenCredential.ofSha256Hex(principalId, sha256Hex, true, List.of()));
            } else {
                String[] rawDomains = domainsSpec.split(",");
                List<String> domains = new ArrayList<>();
                for (String rawDomain : rawDomains) {
                    String d = rawDomain.trim();
                    if (!d.isEmpty()) {
                        domains.add(d);
                    }
                }
                parsed.add(TokenCredential.ofSha256Hex(principalId, sha256Hex, false, domains));
            }
        }
        return new TokenRegistryAuthAdapter(parsed, readAuthRequired);
    }

    @Override
    public AuthMode authMode() {
        return AuthMode.API_TOKEN;
    }

    @Override
    public boolean readAuthRequired() {
        return readAuthRequired;
    }

    @Override
    public AuthDecision authenticate(Optional<String> authorizationHeader, boolean writeOperation) {
        if (authorizationHeader.isEmpty() || authorizationHeader.get().isBlank()) {
            if (!writeOperation && !readAuthRequired) {
                return new AuthDecision.UnauthenticatedAnonymous();
            }
            return new AuthDecision.Unauthorized("Valid Bearer token is required.");
        }

        String rawHeader = authorizationHeader.get().trim();
        if (rawHeader.length() <= BEARER_PREFIX.length()
            || !rawHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return new AuthDecision.Unauthorized("Authorization header must use Bearer token scheme.");
        }

        String candidateToken = rawHeader.substring(BEARER_PREFIX.length()).trim();
        if (candidateToken.isEmpty()) {
            return new AuthDecision.Unauthorized("Bearer token must not be empty.");
        }

        byte[] candidateDigest = sha256Bytes(candidateToken.getBytes(StandardCharsets.UTF_8));
        Optional<AuthPrincipal> matched = Optional.empty();
        for (TokenCredential credential : credentials) {
            boolean equal = MessageDigest.isEqual(credential.tokenSha256, candidateDigest);
            if (equal && matched.isEmpty()) {
                matched = Optional.of(credential.principal());
            }
        }

        return matched
            .<AuthDecision>map(AuthDecision.Authenticated::new)
            .orElseGet(() -> new AuthDecision.Unauthorized("Invalid Bearer token."));
    }

    private static byte[] sha256Bytes(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 MessageDigest algorithm is unavailable", e);
        }
    }
}
