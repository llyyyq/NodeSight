package io.github.llyyyq.nodesight.center.transport;

import io.github.llyyyq.nodesight.center.device.DeviceAccess;
import io.javalin.Javalin;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.ssl.SslContextFactory;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

public final class DeviceServer implements AutoCloseable {
    private final Javalin app;
    private final DeviceWork work;

    private DeviceServer(Javalin app, DeviceWork work) {
        this.work = work;
        this.app = app;
    }

    public static DeviceServer start(DeviceAccess access, Path keyStore, String password, int port) {
        if (port < 0 || port > 65535 || password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Invalid TLS configuration");
        }
        var work = new DeviceWork();
        var routes = new DeviceRoutes(Objects.requireNonNull(access), work);
        var tls = new SslContextFactory.Server();
        tls.setKeyStoreType("PKCS12");
        tls.setKeyStorePath(keyStore.toAbsolutePath().toString());
        tls.setKeyStorePassword(password);
        var app = Javalin.create(config -> {
            config.startup.showJavalinBanner = false;
            config.startup.startupWatcherEnabled = false;
            config.jetty.addConnector((server, http) -> {
                http.addCustomizer(new SecureRequestCustomizer());
                var connector = new ServerConnector(server, tls, new HttpConnectionFactory(http));
                connector.setHost("127.0.0.1");
                connector.setPort(port);
                return connector;
            });
            config.http.maxRequestSize = DeviceRoutes.MAX_BYTES;
            config.jetty.modifyWebSocketServletFactory(factory -> {
                factory.setMaxFrameSize(DeviceRoutes.MAX_BYTES);
                factory.setMaxTextMessageSize(DeviceRoutes.MAX_BYTES);
                factory.setMaxBinaryMessageSize(DeviceRoutes.MAX_BYTES);
                factory.setIdleTimeout(Duration.ofSeconds(45));
            });
            routes.register(config.routes);
        });
        try {
            return new DeviceServer(app.start(), work);
        } catch (RuntimeException failure) {
            work.close();
            throw failure;
        }
    }

    public int pendingControl() {
        return work.bindings.getQueue().size() + work.firstBeats.getQueue().size()
                + work.regularBeats.getQueue().size();
    }

    public int port() {
        return app.port();
    }

    @Override
    public void close() {
        try {
            work.close();
        } finally {
            app.stop();
        }
    }
}
