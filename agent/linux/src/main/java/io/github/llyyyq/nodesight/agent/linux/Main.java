package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.Agent;

public final class Main {
    public static void main(String[] args) {
        System.exit(Agent.start(args, "linux", new LinuxCpu(), new LinuxMemory()));
    }
}
