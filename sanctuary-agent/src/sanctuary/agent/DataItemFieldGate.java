package sanctuary.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 字段级门：把 {@code SynchedEntityData$DataItem.f_135391_} 的 PUTFIELD 换成静态门。
 *
 * <h2>为什么需要它</h2>
 * 对手（toaru/AV 之类）会<b>直接写 DataItem 的 value 字段</b>：
 * <pre>
 *   ((GungnirHealthCell) dataItem).toaru$writeHealthValue(0) →
 *       this.f_135391_ = 0.0f     ← 这一行
 * </pre>
 * 它不经过 {@code setValue/set/assignValue}，所以所有方法门（HEAD @Inject、@ModifyVariable）
 * 都看不见。唯一能"当场拒绝"的位置就是这条 PUTFIELD 本身。
 *
 * <h2>怎么改</h2>
 * <pre>
 *   PUTFIELD f_135391_          →  INVOKESTATIC GuardRuntime.writeDataItemValue(Object,Object)V
 * </pre>
 * 栈形状完全一致（都是消费 objectref + value），<b>不引入分支、不改控制流</b>，
 * 所以不需要 COMPUTE_FRAMES —— 这也是这条改动安全的前提。
 *
 * <p>判据在 {@link GuardRuntime#writeDataItemValue}：只拦"已登记血格 + 值在下降"，
 * 上升/治疗照写；我们自己的写走反射，不经过这里。</p>
 */
public final class DataItemFieldGate {

    /** 目标类（internal name）。 */
    public static final String TARGET = "net/minecraft/network/syncher/SynchedEntityData$DataItem";

    private static final String FIELD = "f_135391_";
    private static final String GUARD = "sanctuary/agent/GuardRuntime";
    private static final String METHOD = "writeDataItemValue";
    private static final String METHOD_DESC = "(Ljava/lang/Object;Ljava/lang/Object;)V";

    private DataItemFieldGate() {
    }

    /** @return 改过的字节；没有命中则返回原数组（调用方原样返回即可）。 */
    public static byte[] apply(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, 0);
        final boolean[] changed = {false};
        ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                MethodVisitor downstream = super.visitMethod(access, name, descriptor, signature, exceptions);
                return new MethodVisitor(Opcodes.ASM9, downstream) {
                    @Override
                    public void visitFieldInsn(int opcode, String owner, String fieldName, String fieldDesc) {
                        if (opcode == Opcodes.PUTFIELD && TARGET.equals(owner) && FIELD.equals(fieldName)) {
                            changed[0] = true;
                            // 栈上是 [objectref, value]；INVOKESTATIC(Object,Object)V 正好按相反顺序消费。
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, GUARD, METHOD, METHOD_DESC, false);
                            return;
                        }
                        super.visitFieldInsn(opcode, owner, fieldName, fieldDesc);
                    }
                };
            }
        };
        reader.accept(visitor, 0);
        return changed[0] ? writer.toByteArray() : bytes;
    }

    /**
     * 2026-12-01：字节里是否已经有我们的门（用于自校验/自愈）。
     *
     * <p>只看"常量池里有没有 {@code writeDataItemValue} 这个符号"——这是技术事实，
     * 不涉及任何 mod 身份。命中说明上一次 transform 的产物还在；没命中而字段写又回来了，
     * 就说明有人把我们覆盖掉了。</p>
     */
    public static boolean containsGate(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        try {
            // 常量池里的方法名是 UTF-8 明文字符串；整类只有几 KB，直接扫。
            String text = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
            return text.contains(METHOD);
        } catch (Throwable t) {
            return false;
        }
    }
}
