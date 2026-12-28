package org.stvnadore.repository;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.javalin.Javalin;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.stvnadore.core.StvnVocabulary;
import org.stvnadore.repository.domain.SchemaRepositoryEngine;
import org.stvnadore.repository.edge.SchemaPublishHandler;
import org.stvnadore.repository.engine.RelationalProjectionSweeper;
import org.stvnadore.repository.infrastructure.ConcurrentHashMapCache;
import org.stvnadore.repository.infrastructure.DatabaseInitializer;
import org.stvnadore.repository.infrastructure.FileSystemCasScanner;
import org.stvnadore.repository.infrastructure.FileSystemCasStorage;
import org.stvnadore.repository.infrastructure.JdbcIndexRepository;
import org.stvnadore.repository.ports.CasStoragePort;
import org.stvnadore.repository.ports.RegistryAuthPort;

import java.util.concurrent.Executors;

/**
 * Main entry point and Javalin bootstrap factory for the Pure-STVN Schema Repository Server daemon.
 *
 * @since 2.0.0
 */
public final class RepositoryApplication {

    private static final Logger logger = LoggerFactory.getLogger(RepositoryApplication.class);

    private RepositoryApplication() {
        // Non-instantiable daemon bootstrap class
    }

    /**
     * Boots the Pure-STVN Javalin HTTP server, initializes relational and 2/64 CAS backends,
     * and launches the background {@link RelationalProjectionSweeper} on a Virtual Thread.
     *
     * @param args command-line arguments (supports {@code --allow-non-loopback-sandbox})
     */
    public static void main(String[] args) {
        RepositoryServerConfig serverConfig = RepositoryServerConfig.fromEnvironment(System.getenv(), args);
        startServer(serverConfig);
    }

    /**
     * Starts a configured repository server instance from an explicit {@link RepositoryServerConfig}.
     *
     * @param serverConfig validated server configuration
     * @return running {@link Javalin} server instance
     */
    public static Javalin startServer(RepositoryServerConfig serverConfig) {
        FileSystemCasStorage casStorage = new FileSystemCasStorage(serverConfig.casRoot());

        HikariConfig hikariConfig = new HikariConfig();
        hikariConfig.setJdbcUrl(serverConfig.dbUrl());
        hikariConfig.setUsername(serverConfig.dbUser());
        hikariConfig.setPassword(serverConfig.dbPassword());
        hikariConfig.setMaximumPoolSize(10);
        hikariConfig.setMinimumIdle(2);
        hikariConfig.setIdleTimeout(30000);
        hikariConfig.setConnectionTimeout(5000);

        HikariDataSource dataSource = new HikariDataSource(hikariConfig);
        Runtime.getRuntime().addShutdownHook(new Thread(dataSource::close));

        DatabaseInitializer.initialize(dataSource, serverConfig.dbAutoInit());

        JdbcIndexRepository indexRepository = new JdbcIndexRepository(dataSource);
        ConcurrentHashMapCache catalogCache = new ConcurrentHashMapCache();
        SimpleSchemaRepositoryEngine engine = new SimpleSchemaRepositoryEngine(
            casStorage,
            indexRepository,
            catalogCache,
            serverConfig.registryMode()
        );

        Javalin app = createJavalinApp(engine, casStorage, serverConfig.authPort());

        FileSystemCasScanner scanner = new FileSystemCasScanner(serverConfig.casRoot());
        RelationalProjectionSweeper sweeper = new RelationalProjectionSweeper(
            casStorage,
            indexRepository,
            scanner,
            serverConfig.casRoot()
        );

        Thread sweeperThread = Thread.ofVirtual().name("stvn-cas-projection-sweeper").start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    sweeper.run();
                } catch (Exception e) {
                    logger.error("RelationalProjectionSweeper encountered a runtime error", e);
                }
                try {
                    Thread.sleep(serverConfig.sweeperIntervalMs());
                } catch (InterruptedException e) {
                    logger.info("RelationalProjectionSweeper interrupted; exiting background loop.");
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        });
        app.events(event -> event.serverStopped(() -> {
            sweeperThread.interrupt();
            if (!dataSource.isClosed()) {
                dataSource.close();
            }
        }));

        app.start(serverConfig.host(), serverConfig.port());
        return app;
    }

    /**
     * Creates a configured Pure-STVN {@link Javalin} application using Virtual Threads and registers all 12 routes.
     *
     * @param engine         schema repository engine
     * @param casStoragePort physical CAS storage port
     * @param authPort       authentication and domain ACL port
     * @return unstarted {@link Javalin} application with all Pure-STVN routes configured
     */
    public static Javalin createJavalinApp(
            SchemaRepositoryEngine engine,
            CasStoragePort casStoragePort,
            RegistryAuthPort authPort
    ) {
        Javalin app = Javalin.create(config -> {
            config.http.maxRequestSize = StvnVocabulary.MAX_WIRE_UTF8_FRAME_BYTES + 1_048_576L;
            config.jetty.modifyServer(server -> {
                if (server.getThreadPool() instanceof QueuedThreadPool queuedThreadPool) {
                    queuedThreadPool.setVirtualThreadsExecutor(Executors.newVirtualThreadPerTaskExecutor());
                }
            });
        });
        SchemaPublishHandler handler = new SchemaPublishHandler(engine, casStoragePort, authPort);
        handler.configureRoutes(app);
        return app;
    }
}
