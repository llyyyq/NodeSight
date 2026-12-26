package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.BindingStore;

public final class LinuxBinding {
    private LinuxBinding() {}

    public static final BindingStore<LinuxDisk.Target, LinuxNetwork.Target> STORE =
            new BindingStore<>("linux",
                    f -> new LinuxDisk.Target(f.text("mountPoint"), f.text("mountRoot"), f.text("fileSystem"),
                            f.number("inode"), f.uuid("fileSystemUuid")),
                    f -> new LinuxNetwork.Target(f.text("name"), Math.toIntExact(f.number("type")),
                            f.text("permanentAddress")));
}
