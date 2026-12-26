package io.github.llyyyq.nodesight.agent.core;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.Supplier;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;

public final class Agent {
    private Agent() {}

    public static int start(String[] args, String platform, CpuSampler.Source source, MemorySampler.Source memory) {
        return start(args, new AgentPlatform<>(platform, BindingStore.CURRENT, source, memory, null, null, null));
    }

    public static <D extends Record, N extends Record> int start(String[] args, AgentPlatform<D, N> platform) {
        try {
            if ((args.length == 4 || args.length == 5 && "--memory".equals(args[4])) && args[0].equals("bind")) {
                platform.check(args.length == 5 ? Binding.CPU_MEMORY : Binding.CPU);
                var console = System.console();
                require(console != null);
                bind(Path.of(args[1]), args[2], Path.of(args[3]), platform.name(), args.length == 5,
                        () -> console.readLine("输入 YES 同意绑定及运行时上报，其他输入取消 > "),
                        () -> console.readPassword("一次性绑定码 > "));
            } else if (args.length == 2 && args[0].equals("run")) {
                var saved = platform.store().load(Path.of(args[1]));
                var binding = saved.binding();
                platform.check(binding.capabilities());
                try (var client = client(Base64.getDecoder().decode(binding.certificate()))) {
                    platform.channel(client, saved).run();
                }
            } else {
                System.err.println("bind <data-dir> <center-url> <certificate.cer> [--memory] | run <data-dir>");
                return 2;
            }
            return 0;
        } catch (Exception failure) {
            System.err.println("操作失败，请核对本机权限、绑定、中心地址和证书。");
            return 1;
        }
    }

    static void bind(Path dir, String url, Path cert, String platform,
                     Supplier<String> consent, Supplier<char[]> secret) throws Exception {
        bind(dir, url, cert, platform, false, consent, secret);
    }

    static void bind(Path dir, String url, Path cert, String platform, boolean memory,
                     Supplier<String> consent, Supplier<char[]> secret) throws Exception {
        var capabilities = memory ? Binding.CPU_MEMORY : Binding.CPU;
        var target = Binding.target(url);
        require(Files.notExists(Binding.destination(dir), LinkOption.NOFOLLOW_LINKS));
        require(Files.size(cert) <= 32768);
        byte[] bytes = CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Files.readAllBytes(cert))).getEncoded();
        try (var client = client(bytes)) {
            System.out.printf("目标 %s，平台 %s，能力 %s。上报设备和会话编号、授权编号 epoch、序号、UTC 采集时间、"
                    + "整机 CPU 百分比%s或缺失原因。每 5 秒采样，10 秒心跳，历史保留 24 小时。%n",
                    url, platform, capabilities, memory ? "、整机物理内存总量和可用量（字节）" : "");
            if (!"YES".equals(consent.get())) {
                return;
            }
            char[] code = secret.get();
            require(code != null && code.length > 0);
            HttpRequest request;
            try {
                var body = JSON.createObjectNode().put("platform", platform);
                body.set("capabilities", JSON.valueToTree(capabilities));
                request = HttpRequest.newBuilder(target.resolve("/api/v1/devices/bind"))
                        .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + new String(code))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
            } finally {
                Arrays.fill(code, (char) 0);
            }
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 201) {
                System.err.println("绑定未成功，HTTP " + response.statusCode());
                throw new IOException();
            }
            try {
                var node = parse(response.body());
                new Binding(url, Base64.getEncoder().encodeToString(bytes), field(node, "deviceId"),
                        field(node, "credential"), capabilities).save(dir);
            } catch (Exception failure) {
                System.err.println("凭据未确认保存，请在中心核查并撤销遗留绑定。");
                throw failure;
            }
            System.out.printf("绑定已保存。%n");
        }
    }

    static HttpClient client(byte[] bytes) throws Exception {
        var factory = CertificateFactory.getInstance("X.509");
        var cert = (X509Certificate) factory.generateCertificate(new ByteArrayInputStream(bytes));
        cert.checkValidity();
        require(cert.getBasicConstraints() < 0);
        var store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("center", cert);
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        var context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        var params = new SSLParameters();
        params.setEndpointIdentificationAlgorithm("HTTPS");
        return HttpClient.newBuilder().sslContext(context).sslParameters(params).proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
    }
}
