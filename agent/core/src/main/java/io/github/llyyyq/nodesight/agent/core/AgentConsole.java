package io.github.llyyyq.nodesight.agent.core;

/** 目标信息只写入交互终端，绑定码只用无回显输入。 */
interface AgentConsole {
    void print(String text);
    String line();
    char[] secret();

    static AgentConsole terminal() {
        var console = System.console();
        if (console == null) {
            return null;
        }
        return new AgentConsole() {
            public void print(String text) { console.printf("%s", text); }
            public String line() { return console.readLine(); }
            public char[] secret() { return console.readPassword(); }
        };
    }
}
