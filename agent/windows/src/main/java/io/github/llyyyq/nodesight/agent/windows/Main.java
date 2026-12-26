package io.github.llyyyq.nodesight.agent.windows;

import io.github.llyyyq.nodesight.agent.core.Agent;

public final class Main {
    public static void main(String[] args) {
        System.exit(Agent.start(args, "windows", new WindowsCpu(), new WindowsMemory()));
    }
}
