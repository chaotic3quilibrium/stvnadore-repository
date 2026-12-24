package org.stvnadore.repository.codec;

import java.util.Locale;
import java.util.Optional;

/**
 * Pure RFC 9110 {@code Accept} and {@code Content-Type} negotiation evaluator for the Pure-STVN
 * repository wire protocol.
 *
 * @since 2.1.0
 */
public final class RepoContentNegotiation {

    private RepoContentNegotiation() {
        // Non-instantiable stateless utility
    }

    /**
     * Negotiated STVN wire representation for outbound HTTP responses.
     *
     * @since 2.1.0
     */
    public enum WireRepresentation {
        /**
         * Binary wire mode ({@code Content-Type: application/stvn-bin; proto=1}):
         * Strategy {@code 0x07} + CRC-32C ({@code 0x87}) for {@code #BODY} control-plane payloads,
         * and Strategy {@code 0x08} + CRC-32C ({@code 0x88}) for {@code #DEFS} schema artifacts.
         */
        STVN_BINARY(RepoMediaTypes.APPLICATION_STVN_BIN_PROTO_1),

        /**
         * UTF-8 textual mode ({@code Content-Type: application/stvn; charset=utf-8}):
         * Hermetic {@code .stvn} {@code #BODY} documents for control-plane payloads,
         * and unwrapped {@code .stvn_d} source text for {@code #DEFS} schema artifacts.
         */
        STVN_TEXT(RepoMediaTypes.APPLICATION_STVN_UTF8);

        private final String responseContentType;

        WireRepresentation(String responseContentType) {
            this.responseContentType = responseContentType;
        }

        /**
         * Returns the normative HTTP {@code Content-Type} header value for this representation.
         *
         * @return normative {@code Content-Type} header string
         */
        public String responseContentType() {
            return responseContentType;
        }
    }

    /**
     * Sealed outcome of evaluating an inbound HTTP {@code Accept} header.
     *
     * @since 2.1.0
     */
    public sealed interface AcceptDecision
        permits AcceptDecision.Selected, AcceptDecision.NotAcceptable {

        /**
         * Accepted negotiation outcome selecting either {@link WireRepresentation#STVN_BINARY}
         * or {@link WireRepresentation#STVN_TEXT}.
         *
         * @param representation selected STVN wire representation
         * @since 2.1.0
         */
        record Selected(WireRepresentation representation) implements AcceptDecision {
        }

        /**
         * Rejected negotiation outcome ({@code HTTP 406 Not Acceptable}) when the caller requested
         * exclusively non-STVN media types (such as {@code application/json}) or an unsupported {@code proto} version.
         *
         * @param requestedAccept raw {@code Accept} header value rejected by the negotiator
         * @since 2.1.0
         */
        record NotAcceptable(String requestedAccept) implements AcceptDecision {
        }
    }

    /**
     * Classified inbound write payload media type on {@code POST} and {@code PUT} schema endpoints.
     *
     * @since 2.1.0
     */
    public sealed interface WriteContentTypeDecision
        permits WriteContentTypeDecision.TextSchema,
                WriteContentTypeDecision.BinarySchema,
                WriteContentTypeDecision.Unsupported {

        /** Textual {@code application/stvn} ({@code .stvn_d}) request body. */
        record TextSchema() implements WriteContentTypeDecision {
        }

        /** Binary {@code application/stvn-bin} or {@code application/octet-stream} ({@code .stvn_bd}) request body. */
        record BinarySchema() implements WriteContentTypeDecision {
        }

        /** Missing or unsupported {@code Content-Type} ({@code HTTP 415 Unsupported Media Type}). */
        record Unsupported() implements WriteContentTypeDecision {
        }
    }

    /**
     * Evaluates an optional inbound {@code Accept} header against {@code application/stvn-bin; proto=1}
     * and {@code application/stvn}.
     * <p>
     * Missing, blank, or wildcard ({@code *\/*}, {@code application\/*}) headers default to
     * {@link WireRepresentation#STVN_TEXT} so human {@code curl} probes receive readable zero-warning STVN text.
     *
     * @param acceptHeader optional inbound {@code Accept} header value
     * @return {@link AcceptDecision.Selected} or {@link AcceptDecision.NotAcceptable}
     */
    public static AcceptDecision negotiateAccept(Optional<String> acceptHeader) {
        if (acceptHeader.isEmpty() || acceptHeader.get().isBlank()) {
            return new AcceptDecision.Selected(WireRepresentation.STVN_TEXT);
        }
        String raw = acceptHeader.get().trim();
        String[] ranges = raw.split(",");

        double bestBinaryQ = -1.0;
        double bestTextQ = -1.0;
        boolean binaryAppearedFirst = false;
        boolean seenAnyMatched = false;

        for (String rawRange : ranges) {
            String trimmed = rawRange.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] parts = trimmed.split(";");
            String mediaRange = parts[0].trim().toLowerCase(Locale.ROOT);
            double q = 1.0;
            Optional<String> protoOpt = Optional.empty();
            boolean malformedQ = false;

            for (int i = 1; i < parts.length; i++) {
                String param = parts[i].trim();
                int eq = param.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String pName = param.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                String pVal = stripOptionalQuotes(param.substring(eq + 1).trim());
                if ("q".equals(pName)) {
                    try {
                        q = Double.parseDouble(pVal);
                        if (Double.isNaN(q) || q < 0.0 || q > 1.0) {
                            malformedQ = true;
                        }
                    } catch (NumberFormatException ex) {
                        malformedQ = true;
                    }
                } else if ("proto".equals(pName)) {
                    protoOpt = Optional.of(pVal);
                }
            }

            if (malformedQ || q <= 0.0) {
                continue;
            }

            if (RepoMediaTypes.APPLICATION_STVN_BIN.equals(mediaRange)) {
                if (protoOpt.isPresent() && !"1".equals(protoOpt.get())) {
                    continue;
                }
                if (!seenAnyMatched) {
                    binaryAppearedFirst = true;
                    seenAnyMatched = true;
                }
                if (q > bestBinaryQ) {
                    bestBinaryQ = q;
                }
            } else if (RepoMediaTypes.APPLICATION_STVN.equals(mediaRange)
                || "*/*".equals(mediaRange)
                || "application/*".equals(mediaRange)) {
                if (!seenAnyMatched) {
                    binaryAppearedFirst = false;
                    seenAnyMatched = true;
                }
                if (q > bestTextQ) {
                    bestTextQ = q;
                }
            }
        }

        if (bestBinaryQ < 0.0 && bestTextQ < 0.0) {
            return new AcceptDecision.NotAcceptable(raw);
        }
        if (bestBinaryQ > bestTextQ || (bestBinaryQ == bestTextQ && binaryAppearedFirst)) {
            return new AcceptDecision.Selected(WireRepresentation.STVN_BINARY);
        }
        return new AcceptDecision.Selected(WireRepresentation.STVN_TEXT);
    }

    /**
     * Evaluates an inbound {@code Content-Type} header for dual-mode schema write routes
     * ({@code POST /api/v1/schemas/{name}} and {@code PUT /api/v1/sandbox/schemas/{name}}).
     *
     * @param contentTypeHeader optional inbound {@code Content-Type} header
     * @return classified {@link WriteContentTypeDecision}
     */
    public static WriteContentTypeDecision classifyDualWriteContentType(Optional<String> contentTypeHeader) {
        if (contentTypeHeader.isEmpty() || contentTypeHeader.get().isBlank()) {
            return new WriteContentTypeDecision.Unsupported();
        }
        String baseType = extractBaseMediaType(contentTypeHeader.get());
        if (RepoMediaTypes.APPLICATION_STVN.equals(baseType)) {
            return new WriteContentTypeDecision.TextSchema();
        }
        if (RepoMediaTypes.APPLICATION_STVN_BIN.equals(baseType)
            || RepoMediaTypes.APPLICATION_OCTET_STREAM.equals(baseType)) {
            return new WriteContentTypeDecision.BinarySchema();
        }
        return new WriteContentTypeDecision.Unsupported();
    }

    /**
     * Evaluates an inbound {@code Content-Type} header for the dedicated binary artifact route
     * ({@code POST /api/v1/artifacts/binary/{name}}), where omitted {@code Content-Type} defaults to binary.
     *
     * @param contentTypeHeader optional inbound {@code Content-Type} header
     * @return {@link WriteContentTypeDecision.BinarySchema} or {@link WriteContentTypeDecision.Unsupported}
     */
    public static WriteContentTypeDecision classifyDedicatedBinaryContentType(Optional<String> contentTypeHeader) {
        if (contentTypeHeader.isEmpty() || contentTypeHeader.get().isBlank()) {
            return new WriteContentTypeDecision.BinarySchema();
        }
        String baseType = extractBaseMediaType(contentTypeHeader.get());
        if (RepoMediaTypes.APPLICATION_STVN_BIN.equals(baseType)
            || RepoMediaTypes.APPLICATION_OCTET_STREAM.equals(baseType)) {
            return new WriteContentTypeDecision.BinarySchema();
        }
        return new WriteContentTypeDecision.Unsupported();
    }

    private static String extractBaseMediaType(String headerValue) {
        int semi = headerValue.indexOf(';');
        String rawBase = semi >= 0 ? headerValue.substring(0, semi) : headerValue;
        return rawBase.trim().toLowerCase(Locale.ROOT);
    }

    private static String stripOptionalQuotes(String val) {
        if (val.length() >= 2 && val.startsWith("\"") && val.endsWith("\"")) {
            return val.substring(1, val.length() - 1);
        }
        return val;
    }
}
