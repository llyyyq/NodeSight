package io.github.llyyyq.nodesight.center;

import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import io.github.llyyyq.nodesight.center.transport.DeviceServer;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Arrays;

public final class NodeSightCenter {
    private static final String USAGE = """
            Usage: java -jar nodesight-center.jar --version
                   java -jar nodesight-center.jar serve <data-dir> <keystore.p12> [port]
            HTTPS on 127.0.0.1. Default port 8443, 0 selects a free port.
            Set NODESIGHT_TLS_PASSWORD or enter the password at the console.
            Type help for local commands, quit or EOF to stop.""";

    private NodeSightCenter() {}

    public static void main(String[] args) {
        // Jetty 的证书信息日志含密钥库绝对路径。
        System.setProperty("org.slf4j.simpleLogger.log.org.eclipse.jetty.util.ssl", "off");
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn");
        var out = System.console() == null ? new PrintStream(System.out, true, StandardCharsets.UTF_8) : System.out;
        int status = run(args, out, System.err);
        if (status != 0) {
            System.exit(status);
        }
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            out.println(USAGE);
            return 0;
        }
        if (args.length == 1 && "--version".equals(args[0])) {
            String version = NodeSightCenter.class.getPackage().getImplementationVersion();
            out.println("NodeSight Center " + (version == null ? "dev" : version));
            return 0;
        }
        if ((args.length != 3 && args.length != 4) || !"serve".equals(args[0])
                || args[1].isBlank() || args[2].isBlank() || args[1].startsWith("--") || args[2].startsWith("--")) {
            err.println(USAGE);
            return 2;
        }
        String port = args.length == 4 ? args[3] : "8443";
        if (!port.matches("[0-9]{1,5}") || Integer.parseInt(port) > 65535) {
            err.println("Invalid port. Expected 0 to 65535.");
            return 2;
        }
        try {
            return serve(Path.of(args[1]), Path.of(args[2]), Integer.parseInt(port), out, err);
        } catch (IOException | RuntimeException failure) {
            err.println("Cannot run center. Check data directory and HTTPS port.");
            return 1;
        }
    }

    private static int serve(Path directory, Path keys, int port, PrintStream out, PrintStream err) throws IOException {
        String password;
        try {
            password = readPassword(keys);
        } catch (GeneralSecurityException | IOException failure) {
            err.println("Check the PKCS12 certificate, private key and password.");
            return 1;
        }
        Files.createDirectories(directory);
        // 锁文件保留在原处，避免解锁后删除另一个进程正在使用的锁文件。
        try (var channel = FileChannel.open(directory.resolve("nodesight.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.tryLock()) {
            if (lock == null) {
                err.println("Data directory already in use.");
                return 1;
            }
            try (var registry = DeviceRegistry.open(directory.resolve("nodesight.db"));
                 var server = DeviceServer.start(registry, keys, password, port)) {
                registry.markReady();
                out.println("https://127.0.0.1:" + server.port());
                if (out.checkError()) {
                    return 1;
                }
                var console = System.console();
                var input = console == null ? new InputStreamReader(System.in, StandardCharsets.UTF_8.newDecoder())
                        : console.reader();
                return OwnerConsole.run(registry, input, out, new CenterHealth(registry, server::pendingControl));
            }
        }
    }

    private static String readPassword(Path keys) throws IOException, GeneralSecurityException {
        if (!Files.isRegularFile(keys)) {
            throw new IOException();
        }
        var value = System.getenv("NODESIGHT_TLS_PASSWORD");
        var console = System.console();
        char[] password = value != null ? value.toCharArray()
                : console == null ? null : console.readPassword("PKCS12 password: ");
        if (password == null || password.length == 0) {
            throw new GeneralSecurityException();
        }
        try (var input = Files.newInputStream(keys)) {
            var store = KeyStore.getInstance("PKCS12");
            store.load(input, password);
            var aliases = store.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (store.getKey(alias, password) instanceof PrivateKey
                        && store.getCertificate(alias) instanceof X509Certificate certificate) {
                    certificate.checkValidity();
                    return new String(password);
                }
            }
            throw new GeneralSecurityException();
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
