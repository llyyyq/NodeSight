package io.github.llyyyq.nodesight.agent.windows;

import io.github.llyyyq.nodesight.agent.core.Agent;
import io.github.llyyyq.nodesight.agent.core.AgentPlatform;
import io.github.llyyyq.nodesight.agent.core.DiskSampler;
import io.github.llyyyq.nodesight.agent.core.NetworkSampler;

import java.io.IOException;
import java.util.Map;

public final class Main {
    public static void main(String[] args) {
        System.exit(Agent.start(args, platform()));
    }

    static AgentPlatform<WindowsDisk.Target, WindowsNetwork.Target> platform() {
        return new AgentPlatform<>("windows", WindowsBinding.STORE, new WindowsCpu(), new WindowsMemory(),
                new Disk(), new Network(), WindowsTcp.source());
    }

    private static final class Disk implements AgentPlatform.Disk<WindowsDisk.Target> {
        @Override
        public WindowsDisk.Target bindSystem() throws IOException {
            return WindowsDisk.bindSystem();
        }

        @Override
        public WindowsDisk.Target bind(String input) throws IOException {
            if (!input.matches("[A-Za-z]:\\\\")) {
                throw new IOException();
            }
            return WindowsDisk.bind(input);
        }

        @Override
        public String displayName(WindowsDisk.Target target) {
            return target.driveRoot();
        }

        @Override
        public DiskSampler reopen(WindowsDisk.Target target) {
            return WindowsDisk.reopen(target);
        }
    }

    private static final class Network implements AgentPlatform.Network<WindowsNetwork.Target> {
        @Override
        public Map<String, WindowsNetwork.Target> candidates() throws IOException {
            return WindowsNetwork.candidates();
        }

        @Override
        public WindowsNetwork.Target bind(String name) throws IOException {
            return WindowsNetwork.bind(name);
        }

        @Override
        public NetworkSampler reopen(WindowsNetwork.Target target) {
            return WindowsNetwork.reopen(target);
        }
    }
}
