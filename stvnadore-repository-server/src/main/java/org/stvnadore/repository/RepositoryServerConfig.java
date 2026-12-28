package org.stvnadore.repository;

import org.stvnadore.repository.infrastructure.NoOpRegistryAuthAdapter;
import org.stvnadore.repository.infrastructure.TokenRegistryAuthAdapter;
import org.stvnadore.repository.ports.RegistryAuthPort;
import org.stvnadore.repository.protocol.AuthMode;
import org.stvnadore.repository.protocol.RegistryMode;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable startup configuration for the STVN Schema Repository Server daemon.
 * <p>
 * Enforces loopback-only default binding ({@code 127.0.0.1}) whenever {@link RegistryMode#LOCAL_SANDBOX}
 * is active, failing closed on non-loopback addresses unless {@code --allow-non-loopback-sandbox} is passed.
 *
 * @param host                    bind host address
 * @param port                    bind TCP port ({@code 0..65535})
 * @param registryMode            immutability mode ({@link RegistryMode#IMMUTABLE} or {@link RegistryMode#LOCAL_SANDBOX})
 * @param authPort                configured {@link RegistryAuthPort} adapter
 * @param casRoot                 filesystem 2/64 CAS root directory
 * @param dbUrl                   JDBC connection URL
 * @param dbUser                  JDBC username
 * @param dbPassword              JDBC password
 * @param dbAutoInit              whether classpath {@code /schema.sql} runs on startup
 * @param sweeperIntervalMs       background sweeper interval in milliseconds ({@code > 0})
 * @param allowNonLoopbackSandbox whether non-loopback bind addresses are permitted in {@code LOCAL_SANDBOX}
 * @since 2.1.0
 */
public record RepositoryServerConfig(
    String host,
    int port,
    RegistryMode registryMode,
    RegistryAuthPort authPort,
    Path casRoot,
    String dbUrl,
    String dbUser,
    String dbPassword,
    boolean dbAutoInit,
    long sweeperIntervalMs,
    boolean allowNonLoopbackSandbox
) {
    /** CLI flag required to bind a {@code LOCAL_SANDBOX} server to a non-loopback network interface. */
    public static final String FLAG_ALLOW_NON_LOOPBACK_SANDBOX = "--allow-non-loopback-sandbox";

    /**
     * Validates port bounds, sweeper interval, and the {@code LOCAL_SANDBOX} loopback bind guard.
     *
     * @param host                    bind host address
     * @param port                    bind TCP port
     * @param registryMode            immutability mode
     * @param authPort                configured auth adapter
     * @param casRoot                 CAS directory path
     * @param dbUrl                   JDBC URL
     * @param dbUser                  JDBC user
     * @param dbPassword              JDBC password
     * @param dbAutoInit              auto-init DDL flag
     * @param sweeperIntervalMs       sweeper interval in milliseconds
     * @param allowNonLoopbackSandbox explicit non-loopback override flag
     */
    public RepositoryServerConfig {
        if (host.isBlank()) {
            throw new IllegalArgumentException("Server bind host must not be blank.");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Server port must be in 0..65535, got: " + port);
        }
        if (sweeperIntervalMs <= 0L) {
            throw new IllegalArgumentException("sweeperIntervalMs must be > 0, got: " + sweeperIntervalMs);
        }
        if (registryMode == RegistryMode.LOCAL_SANDBOX
            && !allowNonLoopbackSandbox
            && !isLoopbackHost(host)) {
            throw new IllegalArgumentException(
                "LOCAL_SANDBOX mode must bind to a loopback address (127.0.0.1 or localhost) unless "
                    + FLAG_ALLOW_NON_LOOPBACK_SANDBOX + " is explicitly supplied; rejected host: " + host
            );
        }
    }

    /**
     * Resolves a {@link RepositoryServerConfig} from environment variables and command-line arguments.
     *
     * @param env  environment variable map (typically {@link System#getenv()})
     * @param args command-line arguments passed to {@code main}
     * @return validated {@link RepositoryServerConfig}
     */
    public static RepositoryServerConfig fromEnvironment(Map<String, String> env, String[] args) {
        boolean allowNonLoopback = Arrays.asList(args).contains(FLAG_ALLOW_NON_LOOPBACK_SANDBOX);

        String modeRaw = env.getOrDefault("STVN_REGISTRY_MODE", RegistryMode.IMMUTABLE.name()).trim();
        RegistryMode registryMode;
        try {
            registryMode = RegistryMode.valueOf(modeRaw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                "Invalid STVN_REGISTRY_MODE '" + modeRaw + "'; expected IMMUTABLE or LOCAL_SANDBOX.",
                ex
            );
        }

        String defaultHost = registryMode == RegistryMode.LOCAL_SANDBOX ? "127.0.0.1" : "0.0.0.0";
        String host = env.getOrDefault("STVN_HOST", defaultHost).trim();
        int port = Integer.parseInt(env.getOrDefault("STVN_PORT", "8080").trim());

        String authModeRaw = env.getOrDefault("STVN_AUTH_MODE", AuthMode.NONE.name()).trim();
        AuthMode authMode;
        try {
            authMode = AuthMode.valueOf(authModeRaw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                "Invalid STVN_AUTH_MODE '" + authModeRaw + "'; expected NONE or API_TOKEN.",
                ex
            );
        }

        boolean readAuthRequired = Boolean.parseBoolean(env.getOrDefault("STVN_READ_AUTH_REQUIRED", "false").trim());
        RegistryAuthPort authPort = authMode == AuthMode.API_TOKEN
            ? TokenRegistryAuthAdapter.fromConfigString(env.getOrDefault("STVN_AUTH_TOKENS", ""), readAuthRequired)
            : NoOpRegistryAuthAdapter.INSTANCE;

        Path casRoot = Paths.get(env.getOrDefault("CAS_ROOT", "data/cas").trim());
        String dbUrl = env.getOrDefault("DB_URL", "jdbc:postgresql://localhost:5432/stvnadore").trim();
        String dbUser = env.getOrDefault("DB_USER", "postgres");
        String dbPassword = env.getOrDefault("DB_PASSWORD", "password");
        boolean autoInit = Boolean.parseBoolean(env.getOrDefault("DB_AUTO_INIT", "false").trim());
        long sweeperIntervalMs = Long.parseLong(env.getOrDefault("SWEEPER_INTERVAL_MS", "60000").trim());

        return new RepositoryServerConfig(
            host,
            port,
            registryMode,
            authPort,
            casRoot,
            dbUrl,
            dbUser,
            dbPassword,
            autoInit,
            sweeperIntervalMs,
            allowNonLoopback
        );
    }

    /**
     * Returns {@code true} if {@code candidateHost} resolves strictly to a loopback interface.
     *
     * @param candidateHost bind hostname or IP literal
     * @return {@code true} if loopback
     */
    public static boolean isLoopbackHost(String candidateHost) {
        String trimmed = candidateHost.trim();
        if ("127.0.0.1".equals(trimmed) || "localhost".equalsIgnoreCase(trimmed)) {
            return true;
        }
        try {
            InetAddress address = InetAddress.getByName(trimmed);
            return address.isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
