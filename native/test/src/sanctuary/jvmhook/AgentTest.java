package sanctuary.jvmhook;

/** agent 测试的 main：什么都不做，只是为了触发 premain。 */
public final class AgentTest {
    private AgentTest() {
    }

    public static void main(String[] args) {
        System.out.println("AGENT_TEST_MAIN");
    }
}
