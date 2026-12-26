package io.github.llyyyq.nodesight.agent.core;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;

public final class Agent {
    private Agent() {}

    public static int start(String[] args, String platform, CpuSampler.Source source, MemorySampler.Source memory) {
        return start(args, new AgentPlatform<>(platform, BindingStore.CURRENT, source, memory, null, null, null));
    }

    public static <D extends Record, N extends Record> int start(String[] args, AgentPlatform<D, N> platform) {
        return start(args, platform, args.length > 0 && "bind".equals(args[0]) ? AgentConsole.terminal() : null);
    }

    private static final List<String> OPTIONS = List.of("memory", "disk", "network", "tcp");

    static <D extends Record, N extends Record> int start(String[] args, AgentPlatform<D, N> platform,
                                                         AgentConsole console) {
        try {
            if (args.length >= 4 && args[0].equals("bind")) {
                var options = new HashSet<String>();
                for (int i = 4; i < args.length; i++) {
                    if (!args[i].startsWith("--") || !OPTIONS.contains(args[i].substring(2))
                            || !options.add(args[i].substring(2))) {
                        return usage();
                    }
                }
                var enabled = new ArrayList<>(Binding.CPU);
                OPTIONS.stream().filter(options::contains).forEach(enabled::add);
                platform.check(enabled);
                require(console != null);
                bind(Path.of(args[1]), args[2], Path.of(args[3]), platform, enabled, console);
            } else if (args.length == 2 && args[0].equals("run")) {
                var saved = platform.store().load(Path.of(args[1]));
                var binding = saved.binding();
                platform.check(binding.capabilities());
                try (var client = client(Base64.getDecoder().decode(binding.certificate()))) {
                    platform.channel(client, saved).run();
                }
            } else {
                return usage();
            }
            return 0;
        } catch (Exception | LinkageError failure) {
            System.err.println("操作失败，请核对本机权限、绑定、中心地址和证书。");
            return 1;
        }
    }

    private static int usage() {
        System.err.println("bind <data-dir> <center-url> <certificate.cer> [--memory] [--disk] [--network] [--tcp]"
                + " | run <data-dir>");
        return 2;
    }

    static void bind(Path dir, String url, Path cert, String platform,
                     Supplier<String> consent, Supplier<char[]> secret) throws Exception {
        bind(dir, url, cert, platform, false, consent, secret);
    }

    static void bind(Path dir, String url, Path cert, String platform, boolean memory,
                     Supplier<String> consent, Supplier<char[]> secret) throws Exception {
        var legacy = new AgentPlatform<>(platform, BindingStore.CURRENT, null, null, null, null, null);
        bind(dir, url, cert, legacy, memory ? Binding.CPU_MEMORY : Binding.CPU, new AgentConsole() {
            public void print(String text) { System.out.print(text); }
            public String line() { return consent.get(); }
            public char[] secret() { return secret.get(); }
        });
    }

    private static boolean cancelled(String input) {
        return input == null || "q".equalsIgnoreCase(input);
    }

    private static String safeName(String text) throws IOException {
        require(text != null && text.codePoints().anyMatch(c ->
                !Character.isWhitespace(c) && !Character.isSpaceChar(c)));
        require(text.codePoints().noneMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                || Character.getType(c) == Character.SURROGATE || c == 0x2028 || c == 0x2029 || c == 0xfffd));
        return text;
    }

    private static <D extends Record> D select(AgentPlatform.Disk<D> disk, String input) throws IOException {
        return input.isEmpty() ? disk.bindSystem() : disk.bind(safeName(input));
    }

    private static <D extends Record, N extends Record> void bind(Path dir, String url, Path cert,
            AgentPlatform<D, N> platform, List<String> enabled, AgentConsole console) throws Exception {
        var target = Binding.target(url);
        require(Files.notExists(Binding.destination(dir), LinkOption.NOFOLLOW_LINKS));
        require(Files.size(cert) <= 32768);
        byte[] bytes = CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(Files.readAllBytes(cert))).getEncoded();
        try (var client = client(bytes)) {
            String input = null;
            D volume = null;
            if (enabled.contains("disk")) {
                console.print("卷根或精确挂载点（回车选系统卷，q 取消）> ");
                input = console.line();
                if (cancelled(input)) {
                    return;
                }
                volume = select(platform.disk(), input);
                require(volume != null);
                console.print("已选卷 " + safeName(platform.disk().displayName(volume)) + "\n");
            }
            String name = null;
            N card = null;
            if (enabled.contains("network")) {
                var candidates = Map.copyOf(platform.network().candidates());
                var names = candidates.keySet().stream().sorted().toList();
                require(!names.isEmpty());
                for (int i = 0; i < names.size(); i++) {
                    console.print((i + 1) + ". " + safeName(names.get(i)) + "\n");
                }
                console.print("网卡编号（回车或 q 取消）> ");
                String answer = console.line();
                if (cancelled(answer) || answer.isEmpty()) {
                    return;
                }
                require(answer.matches("[1-9][0-9]{0,9}"));
                int number = Integer.parseInt(answer);
                require(number <= names.size());
                name = names.get(number - 1);
                card = candidates.get(name);
                console.print("已选网卡 " + name + "\n");
            }
            String certificate = Base64.getEncoder().encodeToString(bytes);
            // 以最短合法凭据排除已知超限，兑换后仍对完整记录重新校验。
            var minimum = new Binding(url, certificate, "00000000-0000-0000-0000-000000000000", "x", enabled);
            platform.store().encode(minimum, volume, card);
            console.print(preview(url, platform.name(), enabled));
            if (!"YES".equals(console.line())) {
                return;
            }
            if (volume != null) {
                require(volume.equals(select(platform.disk(), input)));
            }
            if (card != null) {
                require(card.equals(platform.network().bind(name)));
            }
            require(Files.notExists(Binding.destination(dir), LinkOption.NOFOLLOW_LINKS));
            console.print("一次性绑定码 > ");
            var request = request(target, platform.name(), enabled, console.secret());
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (var stream = response.body()) {
                if (response.statusCode() != 201) {
                    System.err.println("绑定未成功，HTTP " + response.statusCode());
                    throw new IOException();
                }
                var node = parse(new String(stream.readNBytes(4097), java.nio.charset.StandardCharsets.UTF_8));
                var binding = new Binding(url, certificate, field(node, "deviceId"), field(node, "credential"), enabled);
                platform.store().save(dir, binding, volume, card);
            } catch (Exception failure) {
                if (response.statusCode() == 201) {
                    System.err.println("凭据未确认保存，请在中心核查并撤销遗留绑定。");
                }
                throw failure;
            }
            console.print("绑定已保存。\n");
        }
    }

    private static String preview(String url, String platform, List<String> enabled) {
        return "目标 " + url + "，平台 " + platform + "，能力 " + enabled
                + "。上报设备和会话编号、授权编号 epoch、序号、UTC 采集时间、整机 CPU 百分比"
                + (enabled.contains("memory") ? "、整机物理内存总量和可用量（字节）" : "")
                + (enabled.contains("disk") ? "、选定卷总量和当前用户可用量（字节）" : "")
                + (enabled.contains("network") ? "、选定网卡接收和发送速率（字节/秒）" : "")
                + (enabled.contains("tcp") ? "、本机 TCP ESTABLISHED 连接数（个）" : "")
                + "或缺失原因。每 5 秒采样，10 秒心跳，历史保留 24 小时。\n输入 YES 同意绑定及运行时上报，其他输入取消 > ";
    }

    private static HttpRequest request(URI target, String platform, List<String> enabled, char[] code)
            throws IOException {
        require(code != null);
        try {
            require(code.length > 0);
            var body = JSON.createObjectNode().put("platform", platform);
            body.set("capabilities", JSON.valueToTree(enabled));
            return HttpRequest.newBuilder(target.resolve("/api/v1/devices/bind"))
                    .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + new String(code))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        } finally {
            Arrays.fill(code, (char) 0);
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
