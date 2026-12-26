package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.Agent;
import io.github.llyyyq.nodesight.agent.core.AgentPlatform;
import io.github.llyyyq.nodesight.agent.core.DiskSampler;
import io.github.llyyyq.nodesight.agent.core.NetworkSampler;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

public final class Main {
    public static void main(String[] args) {
        System.exit(Agent.start(args, platform()));
    }

    static AgentPlatform<LinuxDisk.Target, LinuxNetwork.Target> platform() {
        return new AgentPlatform<>("linux", LinuxBinding.STORE, new LinuxCpu(), new LinuxMemory(),
                new Disk(), new Network(), LinuxTcp.source());
    }

    private static final class Disk implements AgentPlatform.Disk<LinuxDisk.Target> {
        @Override
        public LinuxDisk.Target bindSystem() throws IOException {
            return LinuxDisk.bindSystem();
        }

        @Override
        public LinuxDisk.Target bind(String input) throws IOException {
            Path mount = Path.of(input);
            if (!mount.isAbsolute() || !mount.equals(mount.normalize()) || !mount.toString().equals(input)) {
                throw new IOException();
            }
            return LinuxDisk.bind(mount);
        }

        @Override
        public String displayName(LinuxDisk.Target target) {
            return target.mountPoint();
        }

        @Override
        public DiskSampler reopen(LinuxDisk.Target target) {
            return LinuxDisk.reopen(target);
        }
    }

    private static final class Network implements AgentPlatform.Network<LinuxNetwork.Target> {
        @Override
        public Map<String, LinuxNetwork.Target> candidates() throws IOException {
            return LinuxNetwork.candidates();
        }

        @Override
        public LinuxNetwork.Target bind(String name) throws IOException {
            return LinuxNetwork.bind(name);
        }

        @Override
        public NetworkSampler reopen(LinuxNetwork.Target target) {
            return LinuxNetwork.reopen(target);
        }
    }
}
