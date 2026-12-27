package io.github.hh112ux.platform;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.HashSet;
import java.util.Set;

import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

public final class TestPostgresContainers {
    private static final Set<Integer> CLAIMED_PORTS = new HashSet<>();

    private TestPostgresContainers() {
    }

    public static PostgreSQLContainer create(String image) {
        return create(DockerImageName.parse(image));
    }

    public static PostgreSQLContainer create(DockerImageName image) {
        return new PostgreSQLContainer(image) {
            private final int hostPort = freePort();

            @Override
            protected void configure() {
                super.configure();
                addFixedExposedPort(hostPort, POSTGRESQL_PORT);
            }
        };
    }

    private static synchronized int freePort() {
        while (true) {
            try (ServerSocket socket = new ServerSocket(0)) {
                int port = socket.getLocalPort();
                if (CLAIMED_PORTS.add(port)) {
                    return port;
                }
            } catch (IOException exception) {
                throw new IllegalStateException("Could not allocate a PostgreSQL test port", exception);
            }
        }
    }
}
