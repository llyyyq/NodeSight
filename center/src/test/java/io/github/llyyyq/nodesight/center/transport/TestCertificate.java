package io.github.llyyyq.nodesight.center.transport;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class TestCertificate {
    private final Path keyStore;
    private final String password = UUID.randomUUID().toString();
    private final SSLContext context = SSLContext.getInstance("TLS");

    private TestCertificate(Path directory) throws Exception {
        keyStore = directory.resolve("device.p12");
        String tool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        var builder = new ProcessBuilder(tool, "-genkeypair", "-alias", "device", "-keyalg", "EC",
                "-groupname", "secp256r1", "-storetype", "PKCS12", "-keystore", keyStore.toString(),
                "-storepass:env", "TEST_STORE_PASSWORD", "-dname", "CN=DeviceTest",
                "-ext", "SAN=IP:127.0.0.1", "-validity", "1");
        builder.environment().put("TEST_STORE_PASSWORD", password);
        var process = builder.redirectErrorStream(true).start();
        if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
            process.destroyForcibly();
            throw new IllegalStateException("Test certificate generation failed");
        }

        var keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(keyStore)) {
            keys.load(input, password.toCharArray());
        }
        var trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("device", keys.getCertificate("device"));
        var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        context.init(null, factory.getTrustManagers(), null);
    }

    public static TestCertificate create(Path directory) throws Exception {
        return new TestCertificate(directory);
    }

    public Path keyStore() {
        return keyStore;
    }

    public String password() {
        return password;
    }

    public HttpClient client() {
        return HttpClient.newBuilder().sslContext(context).connectTimeout(Duration.ofSeconds(5)).build();
    }
}
