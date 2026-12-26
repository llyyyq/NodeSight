package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;

import static io.github.llyyyq.nodesight.agent.core.Protocol.require;

/** 平台只提供惰性来源。可选适配器缺省表示该构建不支持相应能力。 */
public record AgentPlatform<D extends Record, N extends Record>(
        String name, BindingStore<D, N> store, CpuSampler.Source cpu, MemorySampler.Source memory,
        Disk<D> disk, Network<N> network, TcpSampler.Source tcp) {
    public interface Disk<T> {
        T bindSystem() throws IOException;
        T bind(String input) throws IOException;
        String displayName(T target);
        DiskSampler reopen(T target) throws IOException;
    }

    public interface Network<T> {
        Map<String, T> candidates() throws IOException;
        T bind(String name) throws IOException;
        NetworkSampler reopen(T target) throws IOException;
    }

    void check(List<String> capabilities) throws IOException {
        require(("windows".equals(name) || "linux".equals(name)) && store != null && store.supports(name));
        require(capabilities.contains("cpu"));
        for (String capability : capabilities) {
            require(switch (capability) {
                case "cpu" -> cpu != null;
                case "memory" -> memory != null;
                case "disk" -> disk != null;
                case "network" -> network != null;
                case "tcp" -> tcp != null;
                default -> false;
            });
        }
    }

    Channel channel(HttpClient client, BindingStore.Saved<D, N> saved) throws IOException {
        var enabled = saved.binding().capabilities();
        check(enabled);
        var volume = enabled.contains("disk") ? disk.reopen(saved.disk()) : null;
        var card = enabled.contains("network") ? network.reopen(saved.network()) : null;
        require(!enabled.contains("disk") || volume != null);
        require(!enabled.contains("network") || card != null);
        return new Channel(client, saved.binding(), new CpuSampler(cpu),
                enabled.contains("memory") ? new MemorySampler(memory) : null,
                card, volume, enabled.contains("tcp") ? new TcpSampler(tcp) : null);
    }
}
