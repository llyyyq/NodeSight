package io.github.llyyyq.nodesight.agent.windows;

import io.github.llyyyq.nodesight.agent.core.BindingStore;

public final class WindowsBinding {
    private WindowsBinding() {}

    public static final BindingStore<WindowsDisk.Target, WindowsNetwork.Target> STORE =
            new BindingStore<>("windows",
                    f -> new WindowsDisk.Target(f.text("driveRoot"), f.uuid("volumeGuid"),
                            f.number("serialNumber"), f.text("fileSystem")),
                    f -> new WindowsNetwork.Target(f.number("luid"), f.uuid("guid"),
                            Math.toIntExact(f.number("type")), f.text("permanentAddress")));
}
