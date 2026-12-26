package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AgentPlatformTest {
    record Target(String key) {}

    static final BindingStore<Target, Target> STORE = new BindingStore<>("linux",
            f -> new Target(f.text("key")), f -> new Target(f.text("key")));
    int volumes, cards, systemSelections, listings, cardChecks;
    final java.util.ArrayList<String> explicitSelections = new java.util.ArrayList<>();
    Target volume = new Target("private-volume");
    Target card = new Target("private-adapter");
    Map<String, Target> candidates = Map.of("beta", new Target("other"), "alpha", card);

    final AgentPlatform.Disk<Target> disk = new AgentPlatform.Disk<>() {
        public Target bindSystem() {
            systemSelections++;
            return volume;
        }
        public Target bind(String input) {
            explicitSelections.add(input);
            return volume;
        }
        public String displayName(Target target) { return target.key(); }
        public DiskSampler reopen(Target target) {
            assertEquals(volume, target);
            volumes++;
            return DiskSampler.reopen(new DiskSampler.Source() {
                public String identity() { return fail(); }
                public DiskSampler.Value capacity(String id) { return fail(); }
            });
        }
    };
    final AgentPlatform.Network<Target> network = new AgentPlatform.Network<>() {
        public Map<String, Target> candidates() {
            listings++;
            return candidates;
        }
        public Target bind(String name) {
            cardChecks++;
            return candidates.get(name);
        }
        public NetworkSampler reopen(Target target) {
            assertEquals(card, target);
            cards++;
            return NetworkSampler.reopen(new NetworkSampler.Identity() {}, () -> fail());
        }
    };
    final AgentPlatform<Target, Target> platform = new AgentPlatform<>("linux", STORE, () -> fail(),
            () -> fail(), disk, network, (v6, expired) -> fail());

    @Test
    void assembleOnlyGrantedSources() throws Exception {
        var names = List.of("memory", "disk", "network", "tcp");
        for (int mask = 0; mask < 16; mask++) {
            var caps = new java.util.ArrayList<>(Binding.CPU);
            for (int i = 0; i < names.size(); i++) {
                if ((mask & (1 << i)) != 0) caps.add(names.get(i));
            }
            volumes = cards = 0;
            var binding = new Binding("https://127.0.0.1:443", "test", UUID.randomUUID().toString(), "dummy", caps);
            var channel = platform.channel(null, new BindingStore.Saved<>(binding,
                    caps.contains("disk") ? volume : null, caps.contains("network") ? card : null));
            assertNotNull(channel.sampler());
            assertEquals(caps.contains("memory"), channel.memory() != null);
            assertEquals(caps.contains("disk"), channel.disk() != null);
            assertEquals(caps.contains("network"), channel.network() != null);
            assertEquals(caps.contains("tcp"), channel.tcp() != null);
            assertEquals(caps.contains("disk") ? 1 : 0, volumes);
            assertEquals(caps.contains("network") ? 1 : 0, cards);
        }
    }

    @Test
    void incompleteBuildFailsClosed() {
        var limited = new AgentPlatform<>("linux", STORE, platform.cpu(), null, null, null, null);
        for (String name : List.of("memory", "disk", "network", "tcp", "other")) {
            assertThrows(IOException.class, () -> limited.check(List.of("cpu", name)));
        }
        assertThrows(IOException.class, () -> new AgentPlatform<>("linux", STORE, null, null, null, null, null)
                .check(Binding.CPU));
        assertThrows(IOException.class, () -> new AgentPlatform<>("windows", STORE, platform.cpu(), null, null, null, null)
                .check(Binding.CPU));
    }
}
