package org.stvnadore.repository.cli;

import org.stvnadore.core.StvnCompilationResult;
import org.stvnadore.core.StvnCompiler;
import org.stvnadore.core.StvnDiagnostic;
import org.stvnadore.core.StvnParserConfig;
import org.stvnadore.core.StvnSchemaFlattener;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.core.ir.StvnDocument;
import org.stvnadore.core.ir.StvnDocumentMeta;
import org.stvnadore.core.ir.StvnSchema;
import org.stvnadore.core.ir.StvnSchema.OptionSchema;
import org.stvnadore.core.ir.StvnSchema.SeqSchema;
import org.stvnadore.core.ir.StvnSchema.TupleSchema;
import org.stvnadore.core.ir.StvnValue;
import org.stvnadore.core.ir.StvnValue.StvnInt;
import org.stvnadore.core.ir.StvnValue.StvnOption;
import org.stvnadore.core.ir.StvnValue.StvnSeq;
import org.stvnadore.core.ir.StvnValue.StvnString;
import org.stvnadore.core.ir.StvnValue.StvnTuple;
import org.stvnadore.core.printer.AstPrettyPrinter;
import org.stvnadore.core.printer.PrinterOptions;
import org.stvnadore.core.printer.StvnSourceFormatter;
import org.stvnadore.core.stdlib.StvnRepoApi;
import org.stvnadore.core.validation.CatalogValidationOutcome;
import org.stvnadore.core.validation.StvnCatalogSchemaValidator;
import org.stvnadore.repository.client.HealthOutcome;
import org.stvnadore.repository.client.PublishOptions;
import org.stvnadore.repository.client.PublishOutcome;
import org.stvnadore.repository.client.SchemaFetchOutcome;
import org.stvnadore.repository.client.StvnRegistryClientConfig;
import org.stvnadore.repository.client.StvnSchemaRegistryClient;
import org.stvnadore.repository.client.WireLookupHints;
import org.stvnadore.repository.codec.RepoApiWireCodec;
import org.stvnadore.repository.codec.RepoContentNegotiation.WireRepresentation;
import org.stvnadore.repository.protocol.CatalogPage;
import org.stvnadore.repository.protocol.CompileDiagnostic;
import org.stvnadore.repository.protocol.ConflictError;
import org.stvnadore.repository.protocol.DiagnosticSpan;
import org.stvnadore.repository.protocol.ProtocolError;
import org.stvnadore.repository.protocol.ProtocolErrorCode;
import org.stvnadore.repository.protocol.RepoErrorEnvelope;
import org.stvnadore.repository.protocol.SchemaCatalogEntry;
import org.stvnadore.repository.protocol.ServerHealth;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Headless CI/CD command-line interface ({@code stvn-registry-cli}) supporting offline Gate 1/2
 * schema verification ({@code verify}), registry health checks ({@code health}), schema publication
 * and dry-runs ({@code publish}), and cryptographically verified schema downloads ({@code fetch}).
 * <p>
 * Reads Bearer credentials exclusively from the {@link #ENV_REGISTRY_TOKEN} environment variable
 * without command-line secret exposure and maps outcomes to deterministic CI exit codes
 * ({@code 0}, {@code 2}, {@code 3}, {@code 4}, and {@code 5}).
 *
 * @since 2.1.0
 */
public final class StvnRegistryCli {

    /** Exit code {@code 0}: Command succeeded. */
    public static final int EXIT_OK = 0;

    /** Exit code {@code 2}: Invalid CLI usage, offline Gate 1/2 validation failure, or HTTP {@code 422} rejection. */
    public static final int EXIT_VALIDATION_OR_USAGE = 2;

    /** Exit code {@code 3}: HTTP {@code 409} schema conflict, alias conflict, or ambiguous wire digest. */
    public static final int EXIT_CONFLICT = 3;

    /** Exit code {@code 4}: HTTP {@code 401} authentication failure, HTTP {@code 403} domain ACL failure, or blocked cleartext HTTP auth. */
    public static final int EXIT_AUTH_OR_SECURITY = 4;

    /** Exit code {@code 5}: HTTP {@code 202} under {@code --strict-index}, HTTP {@code 404} on fetch, {@code 503}/{@code 5xx}, tampered payload, or transport error. */
    public static final int EXIT_STORAGE_OR_TRANSPORT = 5;

    /** Environment variable supplying the optional registry Bearer token ({@code STVN_REGISTRY_TOKEN}). */
    public static final String ENV_REGISTRY_TOKEN = "STVN_REGISTRY_TOKEN";

    /** Semantic Version of {@link StvnRegistryCli}. */
    public static final String CLI_VERSION = "2.1.0";

    private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern LOWERCASE_UUID_PATTERN =
        Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern QUOTED_INCLUDE_LITERAL_PATTERN =
        Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*\\.(?:stvn_di|stvn_d))\"");

    private static final String VERIFIED_SCHEMA_TYPE_NAME = "VerifiedSchemaUnit";
    private static final String VERIFIED_LIST_TYPE_NAME = "VerifiedSchemaList";
    private static final StvnSchema CACHED_VERIFY_LIST_SCHEMA = bootstrapVerifyListSchema();

    private StvnRegistryCli() {
        // Non-instantiable CLI entry point
    }

    /**
     * JVM command-line entry point delegating to {@link #run(String[], PrintWriter, PrintWriter, Function)}
     * and terminating with {@link System#exit(int)} on non-zero status codes.
     *
     * @param args raw command-line arguments
     */
    public static void main(String[] args) {
        PrintWriter out = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        PrintWriter err = new PrintWriter(new OutputStreamWriter(System.err, StandardCharsets.UTF_8), true);
        int exitCode = run(args, out, err, name -> Optional.ofNullable(System.getenv(name)));
        out.flush();
        err.flush();
        if (exitCode != EXIT_OK) {
            System.exit(exitCode);
        }
    }

    /**
     * Executes a single CLI invocation in-process without calling {@link System#exit(int)}.
     *
     * @param args      command-line arguments
     * @param out       standard output writer
     * @param err       standard error writer
     * @param envLookup environment variable lookup function (queried for {@link #ENV_REGISTRY_TOKEN})
     * @return deterministic exit code ({@code 0}, {@code 2}, {@code 3}, {@code 4}, or {@code 5})
     */
    public static int run(
        String[] args,
        PrintWriter out,
        PrintWriter err,
        Function<String, Optional<String>> envLookup
    ) {
        ParseOutcome parsed = parseArguments(args);
        return switch (parsed) {
            case ParseOutcome.UsageError(var message) -> {
                err.println("ERROR: " + message);
                err.println("Run 'stvn-registry-cli --help' to view supported subcommands and options.");
                yield EXIT_VALIDATION_OR_USAGE;
            }
            case ParseOutcome.ShowHelp() -> {
                printHelp(out);
                yield EXIT_OK;
            }
            case ParseOutcome.ShowVersion() -> {
                out.println("stvn-registry-cli " + CLI_VERSION);
                yield EXIT_OK;
            }
            case ParseOutcome.VerifyCmd cmd -> executeVerify(cmd, out, err);
            case ParseOutcome.HealthCmd cmd -> executeHealth(cmd, out, err, envLookup);
            case ParseOutcome.PublishCmd cmd -> executePublish(cmd, out, err, envLookup);
            case ParseOutcome.FetchCmd cmd -> executeFetch(cmd, out, err, envLookup);
        };
    }

    // =========================================================================
    // 1. CLI ARGUMENT PARSER & SEALED COMMAND MODEL
    // =========================================================================

    private enum OutputFormat {
        TEXT,
        STVN
    }

    private record TransportFlags(
        String rawUrl,
        long connectTimeoutMs,
        long readTimeoutMs,
        boolean allowInsecureHttpAuth
    ) {
    }

    private sealed interface FetchSelector permits
        FetchSelector.ByName,
        FetchSelector.ByCas,
        FetchSelector.ByWireSha256,
        FetchSelector.ByWireUuid {

        record ByName(String schemaName) implements FetchSelector {
        }

        record ByCas(String casHash) implements FetchSelector {
        }

        record ByWireSha256(String typeSha256) implements FetchSelector {
        }

        record ByWireUuid(String typeUuid) implements FetchSelector {
        }
    }

    private sealed interface ParseOutcome permits
        ParseOutcome.UsageError,
        ParseOutcome.ShowHelp,
        ParseOutcome.ShowVersion,
        ParseOutcome.VerifyCmd,
        ParseOutcome.HealthCmd,
        ParseOutcome.PublishCmd,
        ParseOutcome.FetchCmd {

        record UsageError(String message) implements ParseOutcome {
        }

        record ShowHelp() implements ParseOutcome {
        }

        record ShowVersion() implements ParseOutcome {
        }

        record VerifyCmd(Path targetPath, OutputFormat format) implements ParseOutcome {
        }

        record HealthCmd(TransportFlags transport, OutputFormat format) implements ParseOutcome {
        }

        record PublishCmd(
            Path targetPath,
            TransportFlags transport,
            OutputFormat format,
            boolean dryRun,
            Optional<String> supersedesCasHash,
            boolean strictIndex
        ) implements ParseOutcome {
        }

        record FetchCmd(
            FetchSelector selector,
            TransportFlags transport,
            WireLookupHints hints,
            Optional<Path> outputFile,
            boolean binary
        ) implements ParseOutcome {
        }
    }

    private static ParseOutcome parseArguments(String[] args) {
        if (args.length == 0) {
            return new ParseOutcome.UsageError("Missing subcommand; expected 'health', 'verify', 'publish', or 'fetch'.");
        }
        String first = args[0].trim();
        if ("--help".equals(first) || "-h".equals(first)) {
            return new ParseOutcome.ShowHelp();
        }
        if ("--version".equals(first) || "-V".equals(first)) {
            return new ParseOutcome.ShowVersion();
        }
        for (int i = 1; i < args.length; i++) {
            String tok = args[i].trim();
            if ("--help".equals(tok) || "-h".equals(tok)) {
                return new ParseOutcome.ShowHelp();
            }
        }

        return switch (first) {
            case "verify" -> parseVerifyArgs(args);
            case "health" -> parseHealthArgs(args);
            case "publish" -> parsePublishArgs(args);
            case "fetch" -> parseFetchArgs(args);
            default -> new ParseOutcome.UsageError(
                "Unknown subcommand '" + first + "'; expected 'health', 'verify', 'publish', or 'fetch'."
            );
        };
    }

    private static ParseOutcome parseVerifyArgs(String[] args) {
        Optional<Path> targetOpt = Optional.empty();
        OutputFormat format = OutputFormat.TEXT;

        int i = 1;
        while (i < args.length) {
            String arg = args[i].trim();
            if ("--format".equals(arg)) {
                if (i + 1 >= args.length) {
                    return new ParseOutcome.UsageError("Option '--format' requires a value ('text' or 'stvn').");
                }
                Optional<OutputFormat> fmtOpt = parseOutputFormat(args[++i]);
                if (fmtOpt.isEmpty()) {
                    return new ParseOutcome.UsageError("Invalid '--format' value; expected 'text' or 'stvn'.");
                }
                format = fmtOpt.get();
            } else if (arg.startsWith("-")) {
                return new ParseOutcome.UsageError("Unknown option '" + arg + "' for 'verify' subcommand.");
            } else {
                if (targetOpt.isPresent()) {
                    return new ParseOutcome.UsageError("Subcommand 'verify' accepts exactly one file or directory path.");
                }
                targetOpt = Optional.of(Paths.get(arg));
            }
            i++;
        }

        if (targetOpt.isEmpty()) {
            return new ParseOutcome.UsageError("Subcommand 'verify' requires a <file_or_dir> target path.");
        }
        return new ParseOutcome.VerifyCmd(targetOpt.get(), format);
    }

    private static ParseOutcome parseHealthArgs(String[] args) {
        Optional<String> urlOpt = Optional.empty();
        OutputFormat format = OutputFormat.TEXT;
        long connectTimeoutMs = StvnRegistryClientConfig.DEFAULT_CONNECT_TIMEOUT.toMillis();
        long readTimeoutMs = StvnRegistryClientConfig.DEFAULT_READ_TIMEOUT.toMillis();
        boolean allowInsecureHttpAuth = false;

        int i = 1;
        while (i < args.length) {
            String arg = args[i].trim();
            switch (arg) {
                case "--url" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--url' requires a registry URL.");
                    }
                    urlOpt = Optional.of(args[++i].trim());
                }
                case "--format" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--format' requires a value ('text' or 'stvn').");
                    }
                    Optional<OutputFormat> fmtOpt = parseOutputFormat(args[++i]);
                    if (fmtOpt.isEmpty()) {
                        return new ParseOutcome.UsageError("Invalid '--format' value; expected 'text' or 'stvn'.");
                    }
                    format = fmtOpt.get();
                }
                case "--connect-timeout-ms" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--connect-timeout-ms' requires a positive integer.");
                    }
                    Optional<Long> parsedMs = parsePositiveMillis(args[++i]);
                    if (parsedMs.isEmpty()) {
                        return new ParseOutcome.UsageError("Option '--connect-timeout-ms' must be a positive integer.");
                    }
                    connectTimeoutMs = parsedMs.get();
                }
                case "--read-timeout-ms" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--read-timeout-ms' requires a positive integer.");
                    }
                    Optional<Long> parsedMs = parsePositiveMillis(args[++i]);
                    if (parsedMs.isEmpty()) {
                        return new ParseOutcome.UsageError("Option '--read-timeout-ms' must be a positive integer.");
                    }
                    readTimeoutMs = parsedMs.get();
                }
                case "--allow-insecure-http-auth" -> allowInsecureHttpAuth = true;
                default -> {
                    return new ParseOutcome.UsageError("Unknown option '" + arg + "' for 'health' subcommand.");
                }
            }
            i++;
        }

        if (urlOpt.isEmpty() || urlOpt.get().isEmpty()) {
            return new ParseOutcome.UsageError("Subcommand 'health' requires '--url <registry_url>'.");
        }
        Optional<String> urlErr = validateCliBaseUrl(urlOpt.get());
        if (urlErr.isPresent()) {
            return new ParseOutcome.UsageError(urlErr.get());
        }
        return new ParseOutcome.HealthCmd(
            new TransportFlags(urlOpt.get(), connectTimeoutMs, readTimeoutMs, allowInsecureHttpAuth),
            format
        );
    }

    private static ParseOutcome parsePublishArgs(String[] args) {
        Optional<Path> targetOpt = Optional.empty();
        Optional<String> urlOpt = Optional.empty();
        OutputFormat format = OutputFormat.TEXT;
        boolean dryRun = false;
        Optional<String> supersedesOpt = Optional.empty();
        boolean strictIndex = false;
        long connectTimeoutMs = StvnRegistryClientConfig.DEFAULT_CONNECT_TIMEOUT.toMillis();
        long readTimeoutMs = StvnRegistryClientConfig.DEFAULT_READ_TIMEOUT.toMillis();
        boolean allowInsecureHttpAuth = false;

        int i = 1;
        while (i < args.length) {
            String arg = args[i].trim();
            switch (arg) {
                case "--url" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--url' requires a registry URL.");
                    }
                    urlOpt = Optional.of(args[++i].trim());
                }
                case "--dry-run" -> dryRun = true;
                case "--strict-index" -> strictIndex = true;
                case "--supersedes" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--supersedes' requires a 64-character hexadecimal CAS hash.");
                    }
                    String sup = args[++i].trim();
                    if (!HEX_64_PATTERN.matcher(sup).matches()) {
                        return new ParseOutcome.UsageError(
                            "Option '--supersedes' must be a 64-character hexadecimal SHA-256 hash."
                        );
                    }
                    supersedesOpt = Optional.of(sup.toLowerCase(Locale.ROOT));
                }
                case "--format" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--format' requires a value ('text' or 'stvn').");
                    }
                    Optional<OutputFormat> fmtOpt = parseOutputFormat(args[++i]);
                    if (fmtOpt.isEmpty()) {
                        return new ParseOutcome.UsageError("Invalid '--format' value; expected 'text' or 'stvn'.");
                    }
                    format = fmtOpt.get();
                }
                case "--connect-timeout-ms" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--connect-timeout-ms' requires a positive integer.");
                    }
                    Optional<Long> parsedMs = parsePositiveMillis(args[++i]);
                    if (parsedMs.isEmpty()) {
                        return new ParseOutcome.UsageError("Option '--connect-timeout-ms' must be a positive integer.");
                    }
                    connectTimeoutMs = parsedMs.get();
                }
                case "--read-timeout-ms" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--read-timeout-ms' requires a positive integer.");
                    }
                    Optional<Long> parsedMs = parsePositiveMillis(args[++i]);
                    if (parsedMs.isEmpty()) {
                        return new ParseOutcome.UsageError("Option '--read-timeout-ms' must be a positive integer.");
                    }
                    readTimeoutMs = parsedMs.get();
                }
                case "--allow-insecure-http-auth" -> allowInsecureHttpAuth = true;
                default -> {
                    if (arg.startsWith("-")) {
                        return new ParseOutcome.UsageError("Unknown option '" + arg + "' for 'publish' subcommand.");
                    }
                    if (targetOpt.isPresent()) {
                        return new ParseOutcome.UsageError("Subcommand 'publish' accepts exactly one file or directory path.");
                    }
                    targetOpt = Optional.of(Paths.get(arg));
                }
            }
            i++;
        }

        if (targetOpt.isEmpty()) {
            return new ParseOutcome.UsageError("Subcommand 'publish' requires a <file_or_dir> target path.");
        }
        if (urlOpt.isEmpty() || urlOpt.get().isEmpty()) {
            return new ParseOutcome.UsageError("Subcommand 'publish' requires '--url <registry_url>'.");
        }
        Optional<String> urlErr = validateCliBaseUrl(urlOpt.get());
        if (urlErr.isPresent()) {
            return new ParseOutcome.UsageError(urlErr.get());
        }
        return new ParseOutcome.PublishCmd(
            targetOpt.get(),
            new TransportFlags(urlOpt.get(), connectTimeoutMs, readTimeoutMs, allowInsecureHttpAuth),
            format,
            dryRun,
            supersedesOpt,
            strictIndex
        );
    }

    private static ParseOutcome parseFetchArgs(String[] args) {
        List<FetchSelector> selectors = new ArrayList<>(2);
        Optional<String> urlOpt = Optional.empty();
        Optional<String> domainOpt = Optional.empty();
        Optional<String> fqniOpt = Optional.empty();
        Optional<Path> outOpt = Optional.empty();
        boolean binary = false;
        long connectTimeoutMs = StvnRegistryClientConfig.DEFAULT_CONNECT_TIMEOUT.toMillis();
        long readTimeoutMs = StvnRegistryClientConfig.DEFAULT_READ_TIMEOUT.toMillis();
        boolean allowInsecureHttpAuth = false;

        int i = 1;
        while (i < args.length) {
            String arg = args[i].trim();
            switch (arg) {
                case "--name" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--name' requires a schema filename.");
                    }
                    String name = args[++i].trim();
                    if (name.isEmpty()) {
                        return new ParseOutcome.UsageError("Option '--name' must not be empty.");
                    }
                    selectors.add(new FetchSelector.ByName(name));
                }
                case "--cas" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--cas' requires a 64-character hexadecimal CAS hash.");
                    }
                    String cas = args[++i].trim();
                    if (!HEX_64_PATTERN.matcher(cas).matches()) {
                        return new ParseOutcome.UsageError("Option '--cas' must be a 64-character hexadecimal SHA-256 hash.");
                    }
                    selectors.add(new FetchSelector.ByCas(cas.toLowerCase(Locale.ROOT)));
                }
                case "--wire-sha256" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--wire-sha256' requires a 64-character hexadecimal wire digest.");
                    }
                    String sha = args[++i].trim();
                    if (!HEX_64_PATTERN.matcher(sha).matches()) {
                        return new ParseOutcome.UsageError(
                            "Option '--wire-sha256' must be a 64-character hexadecimal SHA-256 digest."
                        );
                    }
                    selectors.add(new FetchSelector.ByWireSha256(sha.toLowerCase(Locale.ROOT)));
                }
                case "--wire-uuid" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--wire-uuid' requires a 36-character lowercase UUIDv8.");
                    }
                    String uuid = args[++i].trim();
                    if (!LOWERCASE_UUID_PATTERN.matcher(uuid).matches()) {
                        return new ParseOutcome.UsageError(
                            "Option '--wire-uuid' must be a 36-character lowercase hexadecimal UUID."
                        );
                    }
                    selectors.add(new FetchSelector.ByWireUuid(uuid));
                }
                case "--url" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--url' requires a registry URL.");
                    }
                    urlOpt = Optional.of(args[++i].trim());
                }
                case "--domain" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--domain' requires a POSIX domain name.");
                    }
                    domainOpt = Optional.of(args[++i].trim());
                }
                case "--fqni" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--fqni' requires a symbol FQNI.");
                    }
                    fqniOpt = Optional.of(args[++i].trim());
                }
                case "--out" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--out' requires an output file path.");
                    }
                    outOpt = Optional.of(Paths.get(args[++i].trim()));
                }
                case "--binary" -> binary = true;
                case "--connect-timeout-ms" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--connect-timeout-ms' requires a positive integer.");
                    }
                    Optional<Long> parsedMs = parsePositiveMillis(args[++i]);
                    if (parsedMs.isEmpty()) {
                        return new ParseOutcome.UsageError("Option '--connect-timeout-ms' must be a positive integer.");
                    }
                    connectTimeoutMs = parsedMs.get();
                }
                case "--read-timeout-ms" -> {
                    if (i + 1 >= args.length) {
                        return new ParseOutcome.UsageError("Option '--read-timeout-ms' requires a positive integer.");
                    }
                    Optional<Long> parsedMs = parsePositiveMillis(args[++i]);
                    if (parsedMs.isEmpty()) {
                        return new ParseOutcome.UsageError("Option '--read-timeout-ms' must be a positive integer.");
                    }
                    readTimeoutMs = parsedMs.get();
                }
                case "--allow-insecure-http-auth" -> allowInsecureHttpAuth = true;
                default -> {
                    return new ParseOutcome.UsageError("Unknown option '" + arg + "' for 'fetch' subcommand.");
                }
            }
            i++;
        }

        if (selectors.size() != 1) {
            return new ParseOutcome.UsageError(
                "Subcommand 'fetch' requires exactly one selector: '--name', '--cas', '--wire-sha256', or '--wire-uuid'."
            );
        }
        if (urlOpt.isEmpty() || urlOpt.get().isEmpty()) {
            return new ParseOutcome.UsageError("Subcommand 'fetch' requires '--url <registry_url>'.");
        }
        if (binary && outOpt.isEmpty()) {
            return new ParseOutcome.UsageError(
                "Option '--binary' requires '--out <file>' so binary bytes are written to disk."
            );
        }
        Optional<String> urlErr = validateCliBaseUrl(urlOpt.get());
        if (urlErr.isPresent()) {
            return new ParseOutcome.UsageError(urlErr.get());
        }
        return new ParseOutcome.FetchCmd(
            selectors.getFirst(),
            new TransportFlags(urlOpt.get(), connectTimeoutMs, readTimeoutMs, allowInsecureHttpAuth),
            new WireLookupHints(domainOpt, fqniOpt),
            outOpt,
            binary
        );
    }

    private static Optional<OutputFormat> parseOutputFormat(String raw) {
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if ("text".equals(normalized)) {
            return Optional.of(OutputFormat.TEXT);
        }
        if ("stvn".equals(normalized)) {
            return Optional.of(OutputFormat.STVN);
        }
        return Optional.empty();
    }

    private static Optional<Long> parsePositiveMillis(String raw) {
        try {
            long val = Long.parseLong(raw.trim());
            return val > 0L ? Optional.of(val) : Optional.empty();
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    private static Optional<String> validateCliBaseUrl(String rawUrl) {
        try {
            StvnRegistryClientConfig.of(URI.create(rawUrl));
            return Optional.empty();
        } catch (IllegalArgumentException ex) {
            String msg = Optional.ofNullable(ex.getMessage())
                .filter(m -> !m.isEmpty())
                .orElse("Invalid registry URL.");
            return Optional.of(msg);
        }
    }

    // =========================================================================
    // 2. SUBCOMMAND 1: OFFLINE VERIFY (verify <file_or_dir> [--format text|stvn])
    // =========================================================================

    private record EvaluatedTarget(Path entryPath, String displayPath, CatalogValidationOutcome outcome) {
    }

    private static int executeVerify(ParseOutcome.VerifyCmd cmd, PrintWriter out, PrintWriter err) {
        DiscoveryOutcome discovery = discoverAndValidateTargets(cmd.targetPath());
        return switch (discovery) {
            case DiscoveryOutcome.DiscoveryFailure(var errorMessage) -> {
                if (cmd.format() == OutputFormat.STVN) {
                    out.print(RepoApiWireCodec.encodeErrorEnvelopeText(
                        new RepoErrorEnvelope.Protocol(ProtocolError.of(ProtocolErrorCode.BAD_REQUEST, errorMessage))
                    ));
                } else {
                    err.println("ERROR: " + errorMessage);
                }
                yield EXIT_VALIDATION_OR_USAGE;
            }
            case DiscoveryOutcome.Evaluated(var baseDir, var evaluated) -> {
                List<CatalogValidationOutcome.Valid> validUnits = new ArrayList<>();
                List<CompileDiagnostic> wireErrors = new ArrayList<>();

                for (EvaluatedTarget item : evaluated) {
                    switch (item.outcome()) {
                        case CatalogValidationOutcome.Valid valid -> {
                            validUnits.add(valid);
                            if (cmd.format() == OutputFormat.TEXT) {
                                for (StvnDiagnostic warn : valid.warnings()) {
                                    err.println(formatCoreDiagnosticLine(baseDir, item.entryPath(), warn));
                                }
                            }
                        }
                        case CatalogValidationOutcome.Rejected rejected -> {
                            for (StvnDiagnostic errorDiag : rejected.errors()) {
                                if (cmd.format() == OutputFormat.TEXT) {
                                    err.println(formatCoreDiagnosticLine(baseDir, item.entryPath(), errorDiag));
                                }
                                wireErrors.add(toWireDiagnosticWithPathContext(
                                    baseDir,
                                    item.entryPath(),
                                    errorDiag,
                                    evaluated.size() > 1
                                ));
                            }
                        }
                    }
                }

                if (!wireErrors.isEmpty()) {
                    if (cmd.format() == OutputFormat.STVN) {
                        out.print(RepoApiWireCodec.encodeErrorEnvelopeText(
                            new RepoErrorEnvelope.ValidationFailed(wireErrors)
                        ));
                    }
                    yield EXIT_VALIDATION_OR_USAGE;
                }

                if (cmd.format() == OutputFormat.STVN) {
                    out.print(formatVerifySuccessStvn(validUnits));
                } else {
                    for (int i = 0; i < evaluated.size(); i++) {
                        EvaluatedTarget target = evaluated.get(i);
                        CatalogValidationOutcome.Valid valid = validUnits.get(i);
                        out.println(
                            "VALID " + target.displayPath()
                                + " -> " + valid.canonicalSchemaName()
                                + " cas_hash=" + valid.casHash()
                        );
                    }
                }
                yield EXIT_OK;
            }
        };
    }

    // =========================================================================
    // 3. SUBCOMMAND 2: HEALTH (health --url <url> [--format text|stvn])
    // =========================================================================

    private static int executeHealth(
        ParseOutcome.HealthCmd cmd,
        PrintWriter out,
        PrintWriter err,
        Function<String, Optional<String>> envLookup
    ) {
        try (StvnSchemaRegistryClient client = buildClient(cmd.transport(), envLookup)) {
            HealthOutcome outcome = client.checkHealth();
            return switch (outcome) {
                case HealthOutcome.Healthy(var server) -> {
                    renderServerHealth(server, true, cmd.format(), out, err);
                    yield EXIT_OK;
                }
                case HealthOutcome.Unhealthy(var server) -> {
                    renderServerHealth(server, false, cmd.format(), out, err);
                    yield EXIT_STORAGE_OR_TRANSPORT;
                }
                case HealthOutcome.AuthRequired(var message) -> {
                    renderProtocolFault(cmd.format(), ProtocolErrorCode.UNAUTHORIZED, message, out, err);
                    yield EXIT_AUTH_OR_SECURITY;
                }
                case HealthOutcome.InsecureTransportBlocked(var targetUrl) -> {
                    String msg = "Blocked Bearer authentication over non-loopback cleartext HTTP endpoint '"
                        + targetUrl + "'. Supply an HTTPS URL or pass '--allow-insecure-http-auth'.";
                    renderProtocolFault(cmd.format(), ProtocolErrorCode.UNAUTHORIZED, msg, out, err);
                    yield EXIT_AUTH_OR_SECURITY;
                }
                case HealthOutcome.Unreachable(var endpoint, var reason) -> {
                    String msg = "Cannot reach registry endpoint '" + endpoint + "': " + reason;
                    renderProtocolFault(cmd.format(), ProtocolErrorCode.STORAGE_UNAVAILABLE, msg, out, err);
                    yield EXIT_STORAGE_OR_TRANSPORT;
                }
                case HealthOutcome.ProtocolMismatch(var statusCode, var details) -> {
                    String msg = "Registry health protocol mismatch (HTTP " + statusCode + "): " + details;
                    renderProtocolFault(cmd.format(), ProtocolErrorCode.BAD_REQUEST, msg, out, err);
                    yield EXIT_STORAGE_OR_TRANSPORT;
                }
            };
        }
    }

    private static void renderServerHealth(
        ServerHealth health,
        boolean healthy,
        OutputFormat format,
        PrintWriter out,
        PrintWriter err
    ) {
        if (format == OutputFormat.STVN) {
            out.print(RepoApiWireCodec.encodeServerHealthText(health));
            return;
        }
        String statusWord = healthy ? "HEALTHY" : "UNHEALTHY";
        String summary = statusWord
            + " version=" + health.serverVersion()
            + " spec=" + health.stvnSpecVersion()
            + " mode=" + health.registryMode().name()
            + " auth=" + health.authMode().name()
            + " db=" + health.databaseHealthy()
            + " cas=" + health.casWritable()
            + " principal=" + health.authenticatedPrincipal().orElse("anonymous");
        if (healthy) {
            out.println(summary);
        } else {
            err.println(summary);
        }
    }

    // =========================================================================
    // 4. SUBCOMMAND 3: PUBLISH (publish <file_or_dir> --url <url> ...)
    // =========================================================================

    private record PreparedPublishUnit(String displayPath, CatalogValidationOutcome.Valid valid) {
    }

    private static int executePublish(
        ParseOutcome.PublishCmd cmd,
        PrintWriter out,
        PrintWriter err,
        Function<String, Optional<String>> envLookup
    ) {
        DiscoveryOutcome discovery = discoverAndValidateTargets(cmd.targetPath());
        return switch (discovery) {
            case DiscoveryOutcome.DiscoveryFailure(var errorMessage) -> {
                renderProtocolFault(cmd.format(), ProtocolErrorCode.BAD_REQUEST, errorMessage, out, err);
                yield EXIT_VALIDATION_OR_USAGE;
            }
            case DiscoveryOutcome.Evaluated(var baseDir, var evaluated) ->
                executePublishEvaluated(cmd, baseDir, evaluated, out, err, envLookup);
        };
    }

    private static int executePublishEvaluated(
        ParseOutcome.PublishCmd cmd,
        Path baseDir,
        List<EvaluatedTarget> evaluated,
        PrintWriter out,
        PrintWriter err,
        Function<String, Optional<String>> envLookup
    ) {
        List<CompileDiagnostic> offlineErrors = new ArrayList<>();
        Map<String, PreparedPublishUnit> deduplicatedByCanonicalName = new LinkedHashMap<>();

        for (EvaluatedTarget target : evaluated) {
            switch (target.outcome()) {
                case CatalogValidationOutcome.Rejected rejected -> {
                    for (StvnDiagnostic errorDiag : rejected.errors()) {
                        if (cmd.format() == OutputFormat.TEXT) {
                            err.println(formatCoreDiagnosticLine(baseDir, target.entryPath(), errorDiag));
                        }
                        offlineErrors.add(toWireDiagnosticWithPathContext(
                            baseDir,
                            target.entryPath(),
                            errorDiag,
                            evaluated.size() > 1
                        ));
                    }
                }
                case CatalogValidationOutcome.Valid valid -> {
                    Optional<PreparedPublishUnit> existing =
                        Optional.ofNullable(deduplicatedByCanonicalName.get(valid.canonicalSchemaName()));
                    if (existing.isPresent() && !existing.get().valid().casHash().equals(valid.casHash())) {
                        String batchConflictMsg = "Batch directory contains conflicting definitions for '"
                            + valid.canonicalSchemaName() + "' ('" + existing.get().displayPath()
                            + "' vs. '" + target.displayPath() + "').";
                        if (cmd.format() == OutputFormat.TEXT) {
                            err.println("ERROR: " + batchConflictMsg);
                        }
                        offlineErrors.add(CompileDiagnostic.unlocated(
                            "E031",
                            StvnCatalogSchemaValidator.ERR_SCHEMA_IDENTITY_MISMATCH,
                            batchConflictMsg
                        ));
                    } else if (existing.isEmpty()) {
                        deduplicatedByCanonicalName.put(
                            valid.canonicalSchemaName(),
                            new PreparedPublishUnit(target.displayPath(), valid)
                        );
                    }
                }
            }
        }

        if (!offlineErrors.isEmpty()) {
            if (cmd.format() == OutputFormat.STVN) {
                out.print(RepoApiWireCodec.encodeErrorEnvelopeText(
                    new RepoErrorEnvelope.ValidationFailed(offlineErrors)
                ));
            }
            return EXIT_VALIDATION_OR_USAGE;
        }

        List<PreparedPublishUnit> units = List.copyOf(deduplicatedByCanonicalName.values());
        if (cmd.supersedesCasHash().isPresent() && units.size() > 1) {
            String msg = "Option '--supersedes' cannot be used when publishing multiple schemas in batch mode.";
            renderProtocolFault(cmd.format(), ProtocolErrorCode.BAD_REQUEST, msg, out, err);
            return EXIT_VALIDATION_OR_USAGE;
        }

        List<SchemaCatalogEntry> completedEntries = new ArrayList<>(units.size());

        try (StvnSchemaRegistryClient client = buildClient(cmd.transport(), envLookup)) {
            for (PreparedPublishUnit unit : units) {
                CatalogValidationOutcome.Valid valid = unit.valid();
                PublishOptions options = PublishOptions.of(
                    Optional.of(valid.casHash()),
                    cmd.supersedesCasHash(),
                    cmd.dryRun()
                );
                PublishOutcome outcome = client.publishTextSchema(
                    valid.canonicalSchemaName(),
                    valid.publishableSource(),
                    options
                );

                switch (outcome) {
                    case PublishOutcome.Created(var entry, var ignoredWarnings) -> {
                        completedEntries.add(entry);
                        if (cmd.format() == OutputFormat.TEXT) {
                            for (StvnDiagnostic warn : valid.warnings()) {
                                err.println(formatCoreDiagnosticLine(baseDir, cmd.targetPath(), warn));
                            }
                            out.println(
                                "PUBLISHED " + entry.schemaName()
                                    + " domain=" + entry.domain()
                                    + " cas_hash=" + entry.casHash()
                                    + " warnings=" + entry.warningsCount()
                            );
                        }
                    }
                    case PublishOutcome.IdempotentMatch(var entry) -> {
                        completedEntries.add(entry);
                        if (cmd.format() == OutputFormat.TEXT) {
                            out.println(
                                "IDEMPOTENT " + entry.schemaName()
                                    + " domain=" + entry.domain()
                                    + " cas_hash=" + entry.casHash()
                            );
                        }
                    }
                    case PublishOutcome.DryRunReady(var verdict) -> {
                        completedEntries.add(verdict.projectedEntry());
                        if (cmd.format() == OutputFormat.TEXT) {
                            for (CompileDiagnostic warn : verdict.nonBlockingWarnings()) {
                                err.println(formatWireDiagnosticLine(verdict.projectedEntry().schemaName(), "WARNING", warn));
                            }
                            String action = verdict.wouldCreate() ? "WOULD_CREATE" : "IDEMPOTENT_MATCH";
                            out.println(
                                "DRY_RUN " + action + " " + verdict.projectedEntry().schemaName()
                                    + " cas_hash=" + verdict.projectedEntry().casHash()
                            );
                        } else if (units.size() == 1) {
                            out.print(RepoApiWireCodec.encodeDryRunVerdictText(verdict));
                            return EXIT_OK;
                        }
                    }
                    case PublishOutcome.IndexingDeferred(var entry) -> {
                        if (cmd.strictIndex()) {
                            String msg = "Physical CAS shard '" + entry.casHash()
                                + "' was written, but relational indexing was deferred (HTTP 202 with '--strict-index').";
                            renderProtocolFault(cmd.format(), ProtocolErrorCode.STORAGE_UNAVAILABLE, msg, out, err);
                            return EXIT_STORAGE_OR_TRANSPORT;
                        }
                        completedEntries.add(entry);
                        if (cmd.format() == OutputFormat.TEXT) {
                            err.println(
                                "WARNING: Relational indexing deferred (HTTP 202) for "
                                    + entry.schemaName() + "; sweeper will reconcile shard " + entry.casHash() + "."
                            );
                            out.println(
                                "DEFERRED " + entry.schemaName()
                                    + " domain=" + entry.domain()
                                    + " cas_hash=" + entry.casHash()
                            );
                        }
                    }
                    case PublishOutcome.ValidationRejected(var diagnostics) -> {
                        if (cmd.format() == OutputFormat.STVN) {
                            out.print(RepoApiWireCodec.encodeErrorEnvelopeText(
                                new RepoErrorEnvelope.ValidationFailed(diagnostics)
                            ));
                        } else {
                            for (CompileDiagnostic diag : diagnostics) {
                                err.println(formatWireDiagnosticLine(valid.canonicalSchemaName(), "ERROR", diag));
                            }
                        }
                        return EXIT_VALIDATION_OR_USAGE;
                    }
                    case PublishOutcome.SchemaConflict(var conflict) -> {
                        if (cmd.format() == OutputFormat.STVN) {
                            out.print(RepoApiWireCodec.encodeErrorEnvelopeText(
                                new RepoErrorEnvelope.Conflict(new ConflictError.SchemaConflict(conflict))
                            ));
                        } else {
                            err.println(
                                "CONFLICT [SCHEMA_CONFLICT]: Schema '" + conflict.existingSchemaName()
                                    + "' is already registered with CAS hash " + conflict.existingCasHash()
                                    + " (submitted " + conflict.submittedCasHash() + ")."
                            );
                        }
                        return EXIT_CONFLICT;
                    }
                    case PublishOutcome.AliasConflict(var conflict) -> {
                        if (cmd.format() == OutputFormat.STVN) {
                            out.print(RepoApiWireCodec.encodeErrorEnvelopeText(
                                new RepoErrorEnvelope.Conflict(new ConflictError.AliasConflict(conflict))
                            ));
                        } else {
                            err.println(
                                "CONFLICT [ALIAS_CONFLICT]: CAS hash " + conflict.casHash()
                                    + " is already claimed by '" + conflict.existingSchemaName()
                                    + "' (submitted as '" + conflict.submittedSchemaName() + "')."
                            );
                        }
                        return EXIT_CONFLICT;
                    }
                    case PublishOutcome.DomainForbidden(var domainError) -> {
                        if (cmd.format() == OutputFormat.STVN) {
                            out.print(RepoApiWireCodec.encodeErrorEnvelopeText(
                                new RepoErrorEnvelope.DomainForbidden(domainError)
                            ));
                        } else {
                            err.println(
                                "FORBIDDEN: Principal '" + domainError.principalId()
                                    + "' is not authorized to publish to domain '" + domainError.attemptedDomain() + "'."
                            );
                        }
                        return EXIT_AUTH_OR_SECURITY;
                    }
                    case PublishOutcome.AuthenticationFailed(var message) -> {
                        renderProtocolFault(cmd.format(), ProtocolErrorCode.UNAUTHORIZED, message, out, err);
                        return EXIT_AUTH_OR_SECURITY;
                    }
                    case PublishOutcome.InsecureTransportBlocked(var targetUrl) -> {
                        String msg = "Blocked Bearer authentication over non-loopback cleartext HTTP endpoint '"
                            + targetUrl + "'. Supply an HTTPS URL or pass '--allow-insecure-http-auth'.";
                        renderProtocolFault(cmd.format(), ProtocolErrorCode.UNAUTHORIZED, msg, out, err);
                        return EXIT_AUTH_OR_SECURITY;
                    }
                    case PublishOutcome.ServerStorageFailure(var statusCode, var message) -> {
                        String msg = "Registry storage failed (HTTP " + statusCode + "): " + message;
                        renderProtocolFault(cmd.format(), ProtocolErrorCode.STORAGE_UNAVAILABLE, msg, out, err);
                        return EXIT_STORAGE_OR_TRANSPORT;
                    }
                    case PublishOutcome.TransportFailure(var endpoint, var reason) -> {
                        String msg = "Transport failed at '" + endpoint + "': " + reason;
                        renderProtocolFault(cmd.format(), ProtocolErrorCode.STORAGE_UNAVAILABLE, msg, out, err);
                        return EXIT_STORAGE_OR_TRANSPORT;
                    }
                }
            }
        }

        if (cmd.format() == OutputFormat.STVN) {
            if (completedEntries.size() == 1) {
                out.print(RepoApiWireCodec.encodeSchemaCatalogEntryText(completedEntries.getFirst()));
            } else {
                CatalogPage batchPage = new CatalogPage(
                    completedEntries,
                    completedEntries.size(),
                    Math.max(1, completedEntries.size()),
                    0
                );
                out.print(RepoApiWireCodec.encodeCatalogPageText(batchPage));
            }
        }
        return EXIT_OK;
    }

    // =========================================================================
    // 5. SUBCOMMAND 4: FETCH (fetch --name|--cas|--wire-sha256|--wire-uuid --url <url>)
    // =========================================================================

    private static int executeFetch(
        ParseOutcome.FetchCmd cmd,
        PrintWriter out,
        PrintWriter err,
        Function<String, Optional<String>> envLookup
    ) {
        WireRepresentation format = cmd.binary()
            ? WireRepresentation.STVN_BINARY
            : WireRepresentation.STVN_TEXT;

        try (StvnSchemaRegistryClient client = buildClient(cmd.transport(), envLookup)) {
            SchemaFetchOutcome outcome = switch (cmd.selector()) {
                case FetchSelector.ByName(var name) ->
                    client.fetchSchemaSource(name, format, () -> Thread.currentThread().isInterrupted());
                case FetchSelector.ByCas(var casHash) ->
                    client.fetchByCasHash(casHash, format, () -> Thread.currentThread().isInterrupted());
                case FetchSelector.ByWireSha256(var sha256) ->
                    client.fetchByWireSha256WithSymbol(
                        sha256,
                        cmd.hints(),
                        format,
                        () -> Thread.currentThread().isInterrupted()
                    ).outcome();
                case FetchSelector.ByWireUuid(var uuid) ->
                    client.fetchByWireUuidWithSymbol(
                        uuid,
                        cmd.hints(),
                        format,
                        () -> Thread.currentThread().isInterrupted()
                    ).outcome();
            };

            return switch (outcome) {
                case SchemaFetchOutcome.FoundText(var schemaName, var casHash, var stvnDefsSource) -> {
                    if (cmd.outputFile().isPresent()) {
                        Optional<String> writeErr = writeOutputBytes(
                            cmd.outputFile().get(),
                            stvnDefsSource.getBytes(StandardCharsets.UTF_8)
                        );
                        if (writeErr.isPresent()) {
                            err.println("ERROR: " + writeErr.get());
                            yield EXIT_STORAGE_OR_TRANSPORT;
                        }
                        out.println("FETCHED " + schemaName + " cas_hash=" + casHash + " -> " + cmd.outputFile().get());
                    } else {
                        out.print(stvnDefsSource);
                        if (!stvnDefsSource.endsWith("\n")) {
                            out.println();
                        }
                    }
                    yield EXIT_OK;
                }
                case SchemaFetchOutcome.FoundBinary(var schemaName, var casHash, var stvnBdBytes) -> {
                    Path outPath = cmd.outputFile().orElseThrow();
                    Optional<String> writeErr = writeOutputBytes(outPath, stvnBdBytes);
                    if (writeErr.isPresent()) {
                        err.println("ERROR: " + writeErr.get());
                        yield EXIT_STORAGE_OR_TRANSPORT;
                    }
                    out.println(
                        "FETCHED_BINARY " + schemaName
                            + " cas_hash=" + casHash
                            + " bytes=" + stvnBdBytes.length
                            + " -> " + outPath
                    );
                    yield EXIT_OK;
                }
                case SchemaFetchOutcome.AmbiguousWireType(var ambiguous) -> {
                    List<String> names = ambiguous.candidateSchemas().stream()
                        .map(SchemaCatalogEntry::schemaName)
                        .toList();
                    err.println(
                        "CONFLICT [AMBIGUOUS_WIRE_TYPE]: Wire digest '" + ambiguous.lookupKey()
                            + "' matched multiple schemas " + names
                            + ". Supply '--domain <domain>' or '--fqni <symbol_fqni>' to disambiguate."
                    );
                    yield EXIT_CONFLICT;
                }
                case SchemaFetchOutcome.AuthenticationFailed(var message) -> {
                    err.println("UNAUTHORIZED: " + message);
                    yield EXIT_AUTH_OR_SECURITY;
                }
                case SchemaFetchOutcome.InsecureTransportBlocked(var targetUrl) -> {
                    err.println(
                        "SECURITY_BLOCKED: Refused to transmit Bearer credentials over cleartext HTTP to '"
                            + targetUrl + "'. Supply an HTTPS URL or pass '--allow-insecure-http-auth'."
                    );
                    yield EXIT_AUTH_OR_SECURITY;
                }
                case SchemaFetchOutcome.NotFound(var key) -> {
                    err.println("NOT_FOUND: No schema matched '" + key + "'.");
                    yield EXIT_STORAGE_OR_TRANSPORT;
                }
                case SchemaFetchOutcome.TamperedPayloadRejected(var expectedHash, var computedHash) -> {
                    err.println(
                        "TAMPERED_PAYLOAD: Expected Document CAS hash " + expectedHash
                            + ", but local verification computed " + computedHash + "."
                    );
                    yield EXIT_STORAGE_OR_TRANSPORT;
                }
                case SchemaFetchOutcome.TransportFailure(var endpoint, var reason) -> {
                    err.println("TRANSPORT_ERROR: Failed to fetch from '" + endpoint + "': " + reason);
                    yield EXIT_STORAGE_OR_TRANSPORT;
                }
            };
        }
    }

    private static Optional<String> writeOutputBytes(Path outputPath, byte[] bytes) {
        try {
            Path abs = outputPath.toAbsolutePath().normalize();
            Optional<Path> parentOpt = Optional.ofNullable(abs.getParent());
            if (parentOpt.isPresent()) {
                Files.createDirectories(parentOpt.get());
            }
            Files.write(abs, bytes);
            return Optional.empty();
        } catch (IOException ioEx) {
            String detail = Optional.ofNullable(ioEx.getMessage())
                .filter(m -> !m.isEmpty())
                .orElse("I/O error");
            return Optional.of("Cannot write output file '" + outputPath + "': " + detail);
        }
    }

    // =========================================================================
    // 6. WORKSPACE DISCOVERY, MODULAR .stvn_di INCLUDE FILTERING & FORMATTING
    // =========================================================================

    private sealed interface DiscoveryOutcome permits
        DiscoveryOutcome.Evaluated,
        DiscoveryOutcome.DiscoveryFailure {

        record Evaluated(Path baseDirectory, List<EvaluatedTarget> targets) implements DiscoveryOutcome {
        }

        record DiscoveryFailure(String message) implements DiscoveryOutcome {
        }
    }

    private static DiscoveryOutcome discoverAndValidateTargets(Path rawTargetPath) {
        Path absTarget = rawTargetPath.toAbsolutePath().normalize();
        if (!Files.exists(absTarget)) {
            return new DiscoveryOutcome.DiscoveryFailure("Target path does not exist: " + rawTargetPath);
        }

        if (Files.isRegularFile(absTarget)) {
            Path baseDir = Optional.ofNullable(absTarget.getParent()).orElse(absTarget);
            String display = Optional.ofNullable(absTarget.getFileName())
                .map(Path::toString)
                .orElse(absTarget.toString());
            try {
                CatalogValidationOutcome outcome = StvnCatalogSchemaValidator.prepareForPublication(absTarget);
                return new DiscoveryOutcome.Evaluated(baseDir, List.of(new EvaluatedTarget(absTarget, display, outcome)));
            } catch (IOException ioEx) {
                return new DiscoveryOutcome.DiscoveryFailure("Failed to read schema file '" + rawTargetPath + "'.");
            }
        }

        if (!Files.isDirectory(absTarget)) {
            return new DiscoveryOutcome.DiscoveryFailure("Target path is neither a regular file nor a directory: " + rawTargetPath);
        }

        List<Path> discoveredFiles;
        try (Stream<Path> walk = Files.walk(absTarget)) {
            discoveredFiles = walk
                .filter(Files::isRegularFile)
                .filter(StvnRegistryCli::isSchemaDefinitionFile)
                .filter(p -> !StvnRepoApi.isSystemSchemaFilename(p.toString()))
                .sorted(Comparator.comparing(p -> StvnSchemaFlattener.normalizePath(absTarget.relativize(p).toString())))
                .toList();
        } catch (IOException ioEx) {
            return new DiscoveryOutcome.DiscoveryFailure("Failed to scan schema directory '" + rawTargetPath + "'.");
        }

        if (discoveredFiles.isEmpty()) {
            return new DiscoveryOutcome.DiscoveryFailure(
                "No " + StvnVocabulary.EXT_STVN_D + " or " + StvnVocabulary.EXT_STVN_DI
                    + " schema files were found in directory: " + rawTargetPath
            );
        }

        Set<Path> referencedIncludes = collectReferencedIncludeTargets(discoveredFiles);
        List<EvaluatedTarget> evaluated = new ArrayList<>(discoveredFiles.size());

        for (Path candidate : discoveredFiles) {
            if (isAnonymousIncludedHelperModule(candidate, referencedIncludes)) {
                continue;
            }
            String relDisplay = StvnSchemaFlattener.normalizePath(absTarget.relativize(candidate).toString());
            try {
                CatalogValidationOutcome outcome = StvnCatalogSchemaValidator.prepareForPublication(candidate);
                evaluated.add(new EvaluatedTarget(candidate, relDisplay, outcome));
            } catch (IOException ioEx) {
                return new DiscoveryOutcome.DiscoveryFailure("Failed to read schema file '" + relDisplay + "'.");
            }
        }

        if (evaluated.isEmpty()) {
            return new DiscoveryOutcome.DiscoveryFailure(
                "Directory '" + rawTargetPath + "' contains only anonymous partial include modules without a publishable root schema."
            );
        }
        return new DiscoveryOutcome.Evaluated(absTarget, evaluated);
    }

    private static boolean isSchemaDefinitionFile(Path path) {
        String name = Optional.ofNullable(path.getFileName()).map(Path::toString).orElse("");
        return name.endsWith(StvnVocabulary.EXT_STVN_D) || name.endsWith(StvnVocabulary.EXT_STVN_DI);
    }

    private static Set<Path> collectReferencedIncludeTargets(List<Path> discoveredFiles) {
        Set<Path> referenced = new HashSet<>();
        for (Path file : discoveredFiles) {
            String name = Optional.ofNullable(file.getFileName()).map(Path::toString).orElse("");
            if (!name.endsWith(StvnVocabulary.EXT_STVN_DI)) {
                continue;
            }
            Optional<Path> parentOpt = Optional.ofNullable(file.getParent());
            if (parentOpt.isEmpty()) {
                continue;
            }
            try {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                Matcher matcher = QUOTED_INCLUDE_LITERAL_PATTERN.matcher(content);
                while (matcher.find()) {
                    String rel = matcher.group(1);
                    if (!rel.isEmpty()) {
                        referenced.add(parentOpt.get().resolve(rel).toAbsolutePath().normalize());
                    }
                }
            } catch (IOException ignored) {
                // Handled during formal prepareForPublication pass
            }
        }
        return referenced;
    }

    private static boolean isAnonymousIncludedHelperModule(Path candidate, Set<Path> referencedIncludes) {
        String fileName = Optional.ofNullable(candidate.getFileName()).map(Path::toString).orElse("");
        if (!fileName.endsWith(StvnVocabulary.EXT_STVN_DI) || !referencedIncludes.contains(candidate)) {
            return false;
        }
        try {
            String source = Files.readString(candidate, StandardCharsets.UTF_8);
            StvnCompilationResult<StvnDocument> parsed = StvnCompiler.compile(source);
            Optional<StvnDocumentMeta> metaOpt = parsed.document().flatMap(StvnDocument::meta);
            if (metaOpt.isEmpty()) {
                return true;
            }
            StvnDocumentMeta meta = metaOpt.get();
            return meta.name().isEmpty() || meta.domain().isEmpty();
        } catch (IOException ignored) {
            return false;
        }
    }

    private static StvnSchemaRegistryClient buildClient(
        TransportFlags flags,
        Function<String, Optional<String>> envLookup
    ) {
        Optional<String> tokenOpt = envLookup.apply(ENV_REGISTRY_TOKEN)
            .map(String::trim)
            .filter(t -> !t.isEmpty());
        StvnRegistryClientConfig config = StvnRegistryClientConfig.builder(URI.create(flags.rawUrl()))
            .connectTimeoutMillis(flags.connectTimeoutMs())
            .readTimeoutMillis(flags.readTimeoutMs())
            .bearerToken(tokenOpt)
            .allowInsecureHttpAuth(flags.allowInsecureHttpAuth())
            .preferredWireMode(WireRepresentation.STVN_BINARY)
            .build();
        return new StvnSchemaRegistryClient(config);
    }

    private static void renderProtocolFault(
        OutputFormat format,
        ProtocolErrorCode code,
        String message,
        PrintWriter out,
        PrintWriter err
    ) {
        if (format == OutputFormat.STVN) {
            out.print(RepoApiWireCodec.encodeErrorEnvelopeText(
                new RepoErrorEnvelope.Protocol(ProtocolError.of(code, message))
            ));
        } else {
            err.println("ERROR [" + code.name() + "]: " + message);
        }
    }

    private static String formatCoreDiagnosticLine(
        Path baseDir,
        Path fallbackFile,
        StvnDiagnostic diagnostic
    ) {
        String fileLabel = resolveDisplayFileLabel(baseDir, fallbackFile, diagnostic.sourcePath());
        String severity = diagnostic.severity().name();
        String codeBracket = formatCodeBracket(diagnostic.canonicalCode(), diagnostic.symbolicId());
        if (diagnostic.line() >= 1 && diagnostic.column() >= 0) {
            return fileLabel + ':' + diagnostic.line() + ':' + diagnostic.column()
                + ": " + severity + codeBracket + ' ' + diagnostic.message();
        }
        return fileLabel + ": " + severity + codeBracket + ' ' + diagnostic.message();
    }

    private static String formatWireDiagnosticLine(
        String schemaName,
        String severity,
        CompileDiagnostic diagnostic
    ) {
        String codeBracket = formatCodeBracket(diagnostic.canonicalCode(), diagnostic.symbolicId());
        if (diagnostic.span().isPresent()) {
            DiagnosticSpan span = diagnostic.span().get();
            return schemaName + ':' + span.line() + ':' + span.column()
                + ": " + severity + codeBracket + ' ' + diagnostic.message();
        }
        return schemaName + ": " + severity + codeBracket + ' ' + diagnostic.message();
    }

    private static CompileDiagnostic toWireDiagnosticWithPathContext(
        Path baseDir,
        Path entryFile,
        StvnDiagnostic diagnostic,
        boolean multiTargetBatch
    ) {
        CompileDiagnostic base = CompileDiagnostic.fromStvnDiagnostic(diagnostic);
        if (!multiTargetBatch) {
            return base;
        }
        String fileLabel = resolveDisplayFileLabel(baseDir, entryFile, diagnostic.sourcePath());
        return new CompileDiagnostic(
            fileLabel + " -> " + base.message(),
            base.span(),
            base.canonicalCode(),
            base.symbolicId()
        );
    }

    private static String resolveDisplayFileLabel(
        Path baseDir,
        Path fallbackFile,
        Optional<String> diagSourcePath
    ) {
        Path candidatePath = diagSourcePath
            .map(Paths::get)
            .map(p -> p.toAbsolutePath().normalize())
            .orElseGet(() -> fallbackFile.toAbsolutePath().normalize());
        Path normBase = baseDir.toAbsolutePath().normalize();
        if (candidatePath.startsWith(normBase) && !candidatePath.equals(normBase)) {
            return StvnSchemaFlattener.normalizePath(normBase.relativize(candidatePath).toString());
        }
        return Optional.ofNullable(candidatePath.getFileName())
            .map(Path::toString)
            .orElse(StvnSchemaFlattener.normalizePath(candidatePath.toString()));
    }

    private static String formatCodeBracket(Optional<String> canonicalCode, Optional<String> symbolicId) {
        if (canonicalCode.isPresent() && symbolicId.isPresent()) {
            return " [" + canonicalCode.get() + '/' + symbolicId.get() + ']';
        }
        if (canonicalCode.isPresent()) {
            return " [" + canonicalCode.get() + ']';
        }
        if (symbolicId.isPresent()) {
            return " [" + symbolicId.get() + ']';
        }
        return "";
    }

    // =========================================================================
    // 7. ZERO-WARNING STRICT HERMETIC STVN FORMATTER FOR 'verify --format stvn'
    // =========================================================================

    private static String buildVerifyDefsSectionText() {
        String stripBlock = StvnVocabulary.DELIM_OPEN_BRACE + ' '
            + StvnVocabulary.FACET_KW_STRIP + ' '
            + StvnVocabulary.DELIM_CLOSE_BRACE;
        return "  " + StvnVocabulary.KEYWORD_DEFS + ' ' + StvnVocabulary.DELIM_OPEN_BRACE + '\n'
            + "    " + StvnVocabulary.KEYWORD_USE + ' ' + StvnVocabulary.DELIM_OPEN_BRACKET + '\n'
            + "      " + StvnVocabulary.PRELUDE_PACKAGE + ' ' + stripBlock + '\n'
            + "      " + StvnVocabulary.PRELUDE_META_PACKAGE + ' ' + stripBlock + '\n'
            + "      " + StvnRepoApi.REPO_API_PACKAGE + ' ' + stripBlock + '\n'
            + "    " + StvnVocabulary.DELIM_CLOSE_BRACKET + '\n'
            + "    " + StvnVocabulary.SIGIL_TYPIC + VERIFIED_SCHEMA_TYPE_NAME + ' '
            + StvnVocabulary.TYPE_TUPLE + StvnVocabulary.DELIM_OPEN_PAREN
            + StvnVocabulary.SIGIL_TYPIC + "SchemaFileId "
            + StvnVocabulary.SIGIL_TYPIC + "StvnPosixId64 "
            + StvnVocabulary.SIGIL_TYPIC + "Sha256LowerCase "
            + StvnVocabulary.SIGIL_TYPIC + "CompileDiagnosticList"
            + StvnVocabulary.DELIM_CLOSE_PAREN + '\n'
            + "    " + StvnVocabulary.SIGIL_TYPIC + VERIFIED_LIST_TYPE_NAME + ' '
            + StvnVocabulary.DELIM_OPEN_BRACE + ' ' + StvnVocabulary.FACET_KW_MAX_SIZE + " 1024 "
            + StvnVocabulary.DELIM_CLOSE_BRACE + ' '
            + StvnVocabulary.TYPE_SEQ + StvnVocabulary.DELIM_OPEN_PAREN
            + StvnVocabulary.SIGIL_TYPIC + VERIFIED_SCHEMA_TYPE_NAME
            + StvnVocabulary.DELIM_CLOSE_PAREN + '\n'
            + "  " + StvnVocabulary.DELIM_CLOSE_BRACE + '\n';
    }

    private static StvnSchema bootstrapVerifyListSchema() {
        String schemaDocText = StvnVocabulary.DELIM_OPEN_BRACE + '\n'
            + "  " + StvnVocabulary.KEYWORD_META + ' ' + StvnVocabulary.DELIM_OPEN_BRACE + '\n'
            + "    " + StvnVocabulary.FACET_KW_META_KIND + ' ' + StvnVocabulary.KIND_KW_DEFS + '\n'
            + "  " + StvnVocabulary.DELIM_CLOSE_BRACE + '\n'
            + buildVerifyDefsSectionText()
            + StvnVocabulary.DELIM_CLOSE_BRACE + '\n';
        StvnCompilationResult<StvnDocument> compiled =
            StvnCompiler.compile(schemaDocText, "verify_bootstrap" + StvnVocabulary.EXT_STVN_D, StvnParserConfig.DEFAULT);
        StvnDocument doc = compiled.document().orElseThrow(() -> new IllegalStateException(
            "Failed to bootstrap CLI verify summary schema: " + compiled.diagnostics()
        ));
        return doc.defs()
            .findType(StvnVocabulary.SIGIL_TYPIC + VERIFIED_LIST_TYPE_NAME)
            .orElseThrow(() -> new IllegalStateException("Missing VerifiedSchemaList in bootstrap catalog"));
    }

    private static String formatVerifySuccessStvn(List<CatalogValidationOutcome.Valid> validUnits) {
        SeqSchema listSchema = (SeqSchema) CACHED_VERIFY_LIST_SCHEMA;
        TupleSchema unitTupleSchema = (TupleSchema) listSchema.elementSchema();
        List<StvnSchema> unitFields = unitTupleSchema.fieldSchemas();
        SeqSchema diagListSchema = (SeqSchema) unitFields.get(3);
        TupleSchema diagTupleSchema = (TupleSchema) diagListSchema.elementSchema();
        List<StvnSchema> diagFields = diagTupleSchema.fieldSchemas();
        OptionSchema spanOptSchema = (OptionSchema) diagFields.get(1);
        TupleSchema spanTupleSchema = (TupleSchema) spanOptSchema.valueSchema();
        List<StvnSchema> spanFields = spanTupleSchema.fieldSchemas();
        OptionSchema codeOptSchema = (OptionSchema) diagFields.get(2);
        OptionSchema symOptSchema = (OptionSchema) diagFields.get(3);

        List<StvnValue> unitValues = new ArrayList<>(validUnits.size());
        for (CatalogValidationOutcome.Valid valid : validUnits) {
            List<StvnValue> warnValues = new ArrayList<>(valid.warnings().size());
            for (StvnDiagnostic rawWarn : valid.warnings()) {
                CompileDiagnostic wireWarn = CompileDiagnostic.fromStvnDiagnostic(rawWarn);
                Optional<StvnValue> spanVal = wireWarn.span().map(sp -> new StvnTuple(spanTupleSchema, List.of(
                    new StvnInt(spanFields.get(0), BigInteger.valueOf(sp.line())),
                    new StvnInt(spanFields.get(1), BigInteger.valueOf(sp.column())),
                    new StvnInt(spanFields.get(2), BigInteger.valueOf(sp.startOffset())),
                    new StvnInt(spanFields.get(3), BigInteger.valueOf(sp.endOffset()))
                )));
                warnValues.add(new StvnTuple(diagTupleSchema, List.of(
                    new StvnString(diagFields.get(0), wireWarn.message()),
                    new StvnOption(spanOptSchema, spanVal),
                    new StvnOption(codeOptSchema, wireWarn.canonicalCode().map(c -> new StvnString(codeOptSchema.valueSchema(), c))),
                    new StvnOption(symOptSchema, wireWarn.symbolicId().map(s -> new StvnString(symOptSchema.valueSchema(), s)))
                )));
            }

            unitValues.add(new StvnTuple(unitTupleSchema, List.of(
                new StvnString(unitFields.get(0), valid.canonicalSchemaName()),
                new StvnString(unitFields.get(1), valid.domain()),
                new StvnString(unitFields.get(2), valid.casHash()),
                new StvnSeq(diagListSchema, warnValues)
            )));
        }

        StvnValue rootSeq = new StvnSeq(listSchema, unitValues);
        AstPrettyPrinter bodyPrinter = new AstPrettyPrinter(new PrinterOptions(
            PrinterOptions.Coverage.BODY_ONLY,
            AstPrettyPrinter.DEFAULT_INDENT_WIDTH,
            PrinterOptions.SymbolStyle.LONG_FORM,
            PrinterOptions.SumTypePolicy.HAPPY_PATH_INFERRED
        ));
        String formattedBody = bodyPrinter.printToString(rootSeq);

        String rawDoc = StvnVocabulary.DELIM_OPEN_BRACE + '\n'
            + "  " + StvnVocabulary.KEYWORD_META + ' ' + StvnVocabulary.DELIM_OPEN_BRACE + '\n'
            + "    " + StvnVocabulary.FACET_KW_META_KIND + ' ' + StvnVocabulary.KIND_KW_BODY + '\n'
            + "  " + StvnVocabulary.DELIM_CLOSE_BRACE + '\n'
            + buildVerifyDefsSectionText()
            + "  " + StvnVocabulary.KEYWORD_TYPE + ' ' + StvnVocabulary.SIGIL_TYPIC + VERIFIED_LIST_TYPE_NAME + '\n'
            + "  " + StvnVocabulary.KEYWORD_BODY + ' ' + formattedBody + '\n'
            + StvnVocabulary.DELIM_CLOSE_BRACE + '\n';

        String formatted = StvnSourceFormatter.format(rawDoc);
        return formatted.endsWith("\n") ? formatted : formatted + '\n';
    }

    private static void printHelp(PrintWriter out) {
        out.println("STVN Schema Repository CLI (stvn-registry-cli " + CLI_VERSION + ")");
        out.println();
        out.println("Usage:");
        out.println("  stvn-registry-cli health --url <url> [--format text|stvn] [--connect-timeout-ms <ms>] [--read-timeout-ms <ms>] [--allow-insecure-http-auth]");
        out.println("  stvn-registry-cli verify <file_or_dir> [--format text|stvn]");
        out.println("  stvn-registry-cli publish <file_or_dir> --url <url> [--dry-run] [--supersedes <64_hex>] [--strict-index] [--format text|stvn] [--connect-timeout-ms <ms>] [--read-timeout-ms <ms>] [--allow-insecure-http-auth]");
        out.println("  stvn-registry-cli fetch (--name <schema_name> | --cas <64_hex> | --wire-sha256 <64_hex> | --wire-uuid <uuid>) --url <url> [--domain <d>] [--fqni <f>] [--out <file>] [--binary] [--connect-timeout-ms <ms>] [--read-timeout-ms <ms>] [--allow-insecure-http-auth]");
        out.println("  stvn-registry-cli --version | -V");
        out.println("  stvn-registry-cli --help | -h");
        out.println();
        out.println("Environment:");
        out.println("  " + ENV_REGISTRY_TOKEN + "  Optional Bearer token sent via the Authorization header.");
        out.println();
        out.println("Exit Codes:");
        out.println("  0  Success (healthy 200, valid offline verify, 201/200/202 publish, or verified fetch).");
        out.println("  2  Invalid CLI usage, offline Gate 1/2 failure, or HTTP 422 validation rejection.");
        out.println("  3  HTTP 409 conflict (SchemaConflict, AliasConflict, or AmbiguousWireType).");
        out.println("  4  HTTP 401/403 authentication or domain ACL rejection, or blocked cleartext HTTP auth.");
        out.println("  5  HTTP 202 with --strict-index, HTTP 404 on fetch, 503/5xx, tampered payload, or transport error.");
    }
}
