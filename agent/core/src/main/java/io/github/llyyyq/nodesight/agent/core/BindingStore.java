package io.github.llyyyq.nodesight.agent.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static io.github.llyyyq.nodesight.agent.core.Protocol.JSON;
import static io.github.llyyyq.nodesight.agent.core.Protocol.require;

/** 只有本机配置读写接触目标记录。类型由平台模块固定，不从文件解析类名。 */
public final class BindingStore<D extends Record, N extends Record> {
    static final BindingStore<Record, Record> CURRENT = new BindingStore<>();

    public record Saved<D, N>(Binding binding, D disk, N network) {
        @Override
        public String toString() { return "Saved[redacted]"; }
    }

    public interface Decoder<T> {
        T decode(Fields fields) throws IOException;
    }

    private final String platform;
    private final Decoder<D> disk;
    private final Decoder<N> network;

    private BindingStore() {
        platform = null;
        disk = null;
        network = null;
    }

    public BindingStore(String platform, Decoder<D> disk, Decoder<N> network) {
        if (!("windows".equals(platform) || "linux".equals(platform)) || disk == null || network == null) {
            throw new IllegalArgumentException();
        }
        this.platform = platform;
        this.disk = disk;
        this.network = network;
    }

    boolean supports(String name) {
        return platform == null || platform.equals(name);
    }

    public Saved<D, N> load(Path dir) throws IOException {
        try {
            return decode(Binding.read(dir));
        } catch (IOException | RuntimeException failure) {
            throw new IOException("Invalid local binding");
        }
    }

    public void save(Path dir, Binding binding, D diskTarget, N networkTarget) throws IOException {
        try {
            Binding.publish(dir, encode(binding, diskTarget, networkTarget));
        } catch (IOException | RuntimeException failure) {
            throw new IOException("Cannot save local binding");
        }
    }

    byte[] encode(Binding binding, D diskTarget, N networkTarget) throws IOException {
        ObjectNode node = JSON.valueToTree(binding);
        if (diskTarget != null || networkTarget != null) {
            var targets = node.putObject("targets");
            targets.put("platform", platform);
            if (diskTarget != null) {
                targets.set("disk", JSON.valueToTree(diskTarget));
            }
            if (networkTarget != null) {
                targets.set("network", JSON.valueToTree(networkTarget));
            }
        }
        byte[] bytes = JSON.writeValueAsBytes(node);
        require(bytes.length <= Binding.MAX_BYTES);
        require(new Saved<>(binding, diskTarget, networkTarget).equals(decode(bytes)));
        return bytes;
    }

    private Saved<D, N> decode(byte[] bytes) throws IOException {
        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        var root = new Fields(JSON.readTree(json));
        String center = root.text("center");
        Binding.target(center);
        String certificate = root.text("certificate");
        int size = Base64.getDecoder().decode(certificate).length;
        require(size > 0 && size <= 32768);
        List<String> capabilities = Binding.CPU;
        if (root.node.has("capabilities")) {
            var list = root.take("capabilities");
            require(list.isArray() && list.size() <= 5);
            capabilities = new ArrayList<>();
            for (var item : list) {
                require(item.isTextual());
                capabilities.add(item.textValue());
            }
        }
        var binding = new Binding(center, certificate, root.text("deviceId"), root.text("credential"), capabilities);
        boolean volume = capabilities.contains("disk");
        boolean card = capabilities.contains("network");
        D savedDisk = null;
        N savedNetwork = null;
        if (volume || card) {
            var targets = new Fields(root.take("targets"));
            require(platform != null && platform.equals(targets.text("platform")));
            if (volume) {
                savedDisk = targets.record("disk", disk);
            }
            if (card) {
                savedNetwork = targets.record("network", network);
            }
            targets.end();
        }
        root.end();
        return new Saved<>(binding, savedDisk, savedNetwork);
    }

    /** 每个字段恰好消费一次，未声明的字段和显式 null 都被拒绝。 */
    public static final class Fields {
        private final ObjectNode node;

        private Fields(JsonNode node) throws IOException {
            require(node != null && node.isObject());
            this.node = (ObjectNode) node;
        }

        private JsonNode take(String name) throws IOException {
            var field = node.remove(name);
            require(field != null && !field.isNull());
            return field;
        }

        private void end() throws IOException {
            require(node.isEmpty());
        }

        private <T> T record(String name, Decoder<T> decoder) throws IOException {
            var fields = new Fields(take(name));
            T value = decoder.decode(fields);
            require(value != null);
            fields.end();
            return value;
        }

        public String text(String name) throws IOException {
            var field = take(name);
            require(field.isTextual() && StandardCharsets.UTF_8.newEncoder().canEncode(field.textValue()));
            return field.textValue();
        }

        public long number(String name) throws IOException {
            var field = take(name);
            require(field.isIntegralNumber() && field.canConvertToLong());
            return field.longValue();
        }

        public UUID uuid(String name) throws IOException {
            String text = text(name);
            var uuid = UUID.fromString(text);
            require(uuid.toString().equals(text));
            return uuid;
        }
    }
}
