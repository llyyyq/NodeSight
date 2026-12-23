package io.github.llyyyq.nodesight.center;

import java.io.PrintStream;

public final class NodeSightCenter {
    private static final String USAGE = "Usage: java -jar nodesight-center.jar --version";

    private NodeSightCenter() {
    }

    public static void main(String[] args) {
        int status = run(args, System.out, System.err);
        if (status != 0) {
            System.exit(status);
        }
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 0) {
            out.println(USAGE);
            return 0;
        }
        if (args.length == 1 && "--version".equals(args[0])) {
            String version = NodeSightCenter.class.getPackage().getImplementationVersion();
            out.println("NodeSight Center " + (version == null ? "dev" : version));
            return 0;
        }
        err.println(USAGE);
        return 2;
    }
}
