// sanctuary_jvmhook.c —— 我们自己的 JVM 原生 hook（对应 AV 的 jvmHook-*.arcane）
//
// v2（2026-11-10）：v1 改的是"当前线程的 JNIEnv 表指针"，而 install() 是在
// Attach Listener 线程上跑的 —— 对服务端主线程毫无作用。v2 改成**原地覆盖全局共享表**：
//   HotSpot 所有线程的 *env 指向同一张 JNINativeInterface_（只读常量表），
//   用 VirtualProtect 把那一页改成可写，直接替换 SetObjectField/SetFloatField/SetDoubleField
//   三个入口。这样任何线程的 JNI 写都会进我们的桩。
//
// 注意：覆盖前必须把原始函数指针单独存下来（不能再从表里取，表已经被改过了）。
//
// v3（2026-12-01）—— 把"检测到了什么"变成可测、可看：
//   1) install() 里补 (*env)->GetJavaVM(env, &g_vm)：之前 g_vm 只在 Agent_OnAttach 里赋值，
//      走 System.load + install() 时恒为 NULL，于是 install_jvmti_gate() 恒返回 -31，
//      JVMTI 表门**从来没有装上过**（而且返回值被忽略，日志里也看不出来）。
//   2) 新增诊断导出：allowed / gate / lastSite / diag，配合 Java 侧 statusLine。
//   3) 新增离线测试导出（类 sanctuary.jvmhook.HookTest）：直接经**已打补丁的表**写字段，
//      让"检测是否命中"可以在没有 Minecraft 的 JVM 里断言。
//
// 构建：native/build.ps1（zig cc，无需 MSVC）
// 测试：native/test.ps1

#include <windows.h>
/* windows.h 把 GetClassName 定义成 GetClassNameA/W 宏（winuser.h），
 * 会和 JNI 表里的 GetClassName 撞名；这里先取消宏，后面用的是 JNI 版本。 */
#ifdef GetClassName
#undef GetClassName
#endif
#include <jni.h>
#include <jvmti.h>
#include <stdint.h>
#include <string.h>
#include <stdio.h>

static int install_jvmti_gate(JNIEnv* env);

static JavaVM* g_vm = NULL;
static jclass g_runtime_class = NULL;
static jmethodID g_native_field_write = NULL;
static int g_installed = 0;
static int g_install_code = 0;

// 原始函数指针（覆盖前抓下来，之后所有转发都用它们）
static jclass (JNICALL *o_FindClass)(JNIEnv*, const char*);
static jclass (JNICALL *o_NewGlobalRef)(JNIEnv*, jobject);
static jmethodID (JNICALL *o_GetStaticMethodID)(JNIEnv*, jclass, const char*, const char*);
static jstring (JNICALL *o_NewStringUTF)(JNIEnv*, const char*);
static jboolean (JNICALL *o_CallStaticBooleanMethod)(JNIEnv*, jclass, jmethodID, ...);
static void (JNICALL *o_DeleteLocalRef)(JNIEnv*, jobject);
static void (JNICALL *o_SetObjectField)(JNIEnv*, jobject, jfieldID, jobject);
static void (JNICALL *o_SetFloatField)(JNIEnv*, jobject, jfieldID, jfloat);
static void (JNICALL *o_SetDoubleField)(JNIEnv*, jobject, jfieldID, jdouble);
/* C1（2026-12-01）：静态字段写也要过门 —— 判据状态（PROTECTED/EXEMPT/SEALED_HEALTH）
 * 都是 static，只挂实例版等于留了一条"改判据"的路。 */
static void (JNICALL *o_SetStaticObjectField)(JNIEnv*, jclass, jfieldID, jobject);
static void (JNICALL *o_SetStaticIntField)(JNIEnv*, jclass, jfieldID, jint);
static void (JNICALL *o_SetStaticLongField)(JNIEnv*, jclass, jfieldID, jlong);
static void (JNICALL *o_SetStaticFloatField)(JNIEnv*, jclass, jfieldID, jfloat);
static void (JNICALL *o_SetStaticDoubleField)(JNIEnv*, jclass, jfieldID, jdouble);

// ---- 诊断计数（2026-12-01） ----
static volatile LONG g_allowed = 0;
static volatile LONG g_blocked = 0;
static char g_last_site[64] = "none";
static char g_last_jvmti_op[32] = "none";

static void note_site(const char* site) {
    if (site == NULL) {
        return;
    }
    snprintf(g_last_site, sizeof(g_last_site), "%s", site);
}

// 让 Java 侧决定这次字段写要不要丢
static int java_allows(JNIEnv* env, jobject obj, const char* site) {
    note_site(site);
    if (env == NULL || obj == NULL || g_runtime_class == NULL || g_native_field_write == NULL
            || o_NewStringUTF == NULL || o_CallStaticBooleanMethod == NULL) {
        InterlockedIncrement(&g_allowed);   // 拿不到策略时放行，避免把游戏写坏
        return 1;
    }
    jstring jsite = o_NewStringUTF(env, site);
    if (jsite == NULL) {
        InterlockedIncrement(&g_allowed);
        return 1;
    }
    jboolean allowed = o_CallStaticBooleanMethod(env, g_runtime_class, g_native_field_write, obj, jsite);
    if (o_DeleteLocalRef != NULL) {
        o_DeleteLocalRef(env, jsite);
    }
    if (allowed == JNI_TRUE) {
        InterlockedIncrement(&g_allowed);
        return 1;
    }
    InterlockedIncrement(&g_blocked);
    return 0;
}

// ---- 桩 ----
static void JNICALL hook_SetObjectField(JNIEnv* env, jobject obj, jfieldID field, jobject value) {
    if (java_allows(env, obj, "jni.SetObjectField")) {
        o_SetObjectField(env, obj, field, value);
    }
}

static void JNICALL hook_SetFloatField(JNIEnv* env, jobject obj, jfieldID field, jfloat value) {
    if (java_allows(env, obj, "jni.SetFloatField")) {
        o_SetFloatField(env, obj, field, value);
    }
}

static void JNICALL hook_SetDoubleField(JNIEnv* env, jobject obj, jfieldID field, jdouble value) {
    if (java_allows(env, obj, "jni.SetDoubleField")) {
        o_SetDoubleField(env, obj, field, value);
    }
}

static void JNICALL hook_SetStaticObjectField(JNIEnv* env, jclass cls, jfieldID field, jobject value) {
    if (java_allows(env, (jobject) cls, "jni.SetStaticObjectField")) {
        o_SetStaticObjectField(env, cls, field, value);
    }
}

static void JNICALL hook_SetStaticIntField(JNIEnv* env, jclass cls, jfieldID field, jint value) {
    if (java_allows(env, (jobject) cls, "jni.SetStaticIntField")) {
        o_SetStaticIntField(env, cls, field, value);
    }
}

static void JNICALL hook_SetStaticLongField(JNIEnv* env, jclass cls, jfieldID field, jlong value) {
    if (java_allows(env, (jobject) cls, "jni.SetStaticLongField")) {
        o_SetStaticLongField(env, cls, field, value);
    }
}

static void JNICALL hook_SetStaticFloatField(JNIEnv* env, jclass cls, jfieldID field, jfloat value) {
    if (java_allows(env, (jobject) cls, "jni.SetStaticFloatField")) {
        o_SetStaticFloatField(env, cls, field, value);
    }
}

static void JNICALL hook_SetStaticDoubleField(JNIEnv* env, jclass cls, jfieldID field, jdouble value) {
    if (java_allows(env, (jobject) cls, "jni.SetStaticDoubleField")) {
        o_SetStaticDoubleField(env, cls, field, value);
    }
}

// 找到并缓存 GuardRuntime + 回调方法（必须在覆盖表之前做）
// 只抓原始函数指针，不改表
static void capture_table(JNIEnv* env) {
    if (env == NULL || o_FindClass != NULL) {
        return;
    }
    const struct JNINativeInterface_** tablePtr = (const struct JNINativeInterface_**) env;
    struct JNINativeInterface_* table = (struct JNINativeInterface_*) *tablePtr;
    if (table == NULL) {
        return;
    }
    o_FindClass = table->FindClass;
    o_NewGlobalRef = table->NewGlobalRef;
    o_GetStaticMethodID = table->GetStaticMethodID;
    o_NewStringUTF = table->NewStringUTF;
    o_CallStaticBooleanMethod = table->CallStaticBooleanMethod;
    o_DeleteLocalRef = table->DeleteLocalRef;
    o_SetObjectField = table->SetObjectField;
    o_SetFloatField = table->SetFloatField;
    o_SetDoubleField = table->SetDoubleField;
    o_SetStaticObjectField = table->SetStaticObjectField;
    o_SetStaticIntField = table->SetStaticIntField;
    o_SetStaticLongField = table->SetStaticLongField;
    o_SetStaticFloatField = table->SetStaticFloatField;
    o_SetStaticDoubleField = table->SetStaticDoubleField;
}

static int bind_java(JNIEnv* env) {
    if (g_runtime_class != NULL) {
        return 1;
    }
    if (env == NULL) return -11;
    if (o_FindClass == NULL) return -12;
    jclass local = o_FindClass(env, "sanctuary/agent/GuardRuntime");
    if (local == NULL) return -13;
    g_runtime_class = (jclass) o_NewGlobalRef(env, local);
    o_DeleteLocalRef(env, local);
    if (g_runtime_class == NULL) return -14;
    g_native_field_write = o_GetStaticMethodID(env, g_runtime_class, "nativeFieldWrite",
            "(Ljava/lang/Object;Ljava/lang/String;)Z");
    return g_native_field_write != NULL ? 1 : -15;
}

// 原地覆盖全局共享的 JNINativeInterface_ 表
static int install_hook(JNIEnv* env) {
    if (g_installed) {
        return 1;
    }
    if (env == NULL) {
        return 0;
    }
    const struct JNINativeInterface_** tablePtr = (const struct JNINativeInterface_**) env;
    struct JNINativeInterface_* table = (struct JNINativeInterface_*) *tablePtr;
    if (table == NULL) return -22;

    // 1) 先抓原始函数指针
    o_FindClass = table->FindClass;
    o_NewGlobalRef = table->NewGlobalRef;
    o_GetStaticMethodID = table->GetStaticMethodID;
    o_NewStringUTF = table->NewStringUTF;
    o_CallStaticBooleanMethod = table->CallStaticBooleanMethod;
    o_DeleteLocalRef = table->DeleteLocalRef;
    o_SetObjectField = table->SetObjectField;
    o_SetFloatField = table->SetFloatField;
    o_SetDoubleField = table->SetDoubleField;
    o_SetStaticObjectField = table->SetStaticObjectField;
    o_SetStaticIntField = table->SetStaticIntField;
    o_SetStaticLongField = table->SetStaticLongField;
    o_SetStaticFloatField = table->SetStaticFloatField;
    o_SetStaticDoubleField = table->SetStaticDoubleField;

    // 2) 表在只读页里：改页属性后原地写
    DWORD oldProtect = 0;
    if (!VirtualProtect((LPVOID) table, sizeof(*table), PAGE_READWRITE, &oldProtect)) return -23;
    table->SetObjectField = hook_SetObjectField;
    table->SetFloatField = hook_SetFloatField;
    table->SetDoubleField = hook_SetDoubleField;
    table->SetStaticObjectField = hook_SetStaticObjectField;
    table->SetStaticIntField = hook_SetStaticIntField;
    table->SetStaticLongField = hook_SetStaticLongField;
    table->SetStaticFloatField = hook_SetStaticFloatField;
    table->SetStaticDoubleField = hook_SetStaticDoubleField;
    VirtualProtect((LPVOID) table, sizeof(*table), oldProtect, &oldProtect);

    // 3) JVMTI 表门（v3：先把 JavaVM 拿到，install() 路径下原本恒为 NULL）
    install_jvmti_gate(env);
    g_installed = 1;
    return 1;
}

// 导出：System.load 之后由 NativeLoader 调用
// ---- JVMTI gate (2026-11-30) ----
// jvmtiEnv->RedefineClasses / RetransformClasses / AddCapabilities do not go through any
// Java method, so no mixin/transformer can see them. Same trick as the JNI table:
// VirtualProtect the table page and swap the entries in place. The Java side decides
// (GuardRuntime.nativeJvmtiAllowed) - only our own trusted scope is allowed.
static jvmtiEnv* g_jvmti = NULL;
static jvmtiError (JNICALL *o_RedefineClasses)(jvmtiEnv*, jint, const jvmtiClassDefinition*);
static jvmtiError (JNICALL *o_RetransformClasses)(jvmtiEnv*, jint, const jclass*);
static jvmtiError (JNICALL *o_AddCapabilities)(jvmtiEnv*, const jvmtiCapabilities*);
static jmethodID g_jvmti_allowed = NULL;
static volatile LONG g_jvmtiBlocked = 0;
static int g_gate_status = 0;   // 1 = 已装；负值 = 失败码；0 = 未尝试

static int java_jvmti_allows(JNIEnv* env, const char* op) {
    if (op != NULL) {
        snprintf(g_last_jvmti_op, sizeof(g_last_jvmti_op), "%s", op);
    }
    if (env == NULL || g_runtime_class == NULL || g_jvmti_allowed == NULL || o_NewStringUTF == NULL) {
        return 0;
    }
    jstring jop = o_NewStringUTF(env, op);
    if (jop == NULL) return 0;
    jboolean ok = o_CallStaticBooleanMethod(env, g_runtime_class, g_jvmti_allowed, jop);
    if (o_DeleteLocalRef != NULL) o_DeleteLocalRef(env, jop);
    return ok == JNI_TRUE;
}

/* ---- C1/C2（2026-12-01）：按目标类过滤 + 静默拒绝 ----
 *
 * C1：只有"改写我们自己的包"才拒；net/minecraft、宿主、其它 mod 一律转发。
 *     这样不会再把别人的 retransform 打死（旧策略一律拒 → 对方吃 InternalError）。
 * C2：拒绝时返回 JVMTI_ERROR_NONE（调用方以为成功，JVM 不应用），不再抛 InternalError。
 *
 * 判据只看类名，不看调用者身份 —— 换任何 mod 做同样的事，结果一样。
 */
static JNIEnv* jni_env_or_null(void) {
    JNIEnv* env = NULL;
    if (g_vm != NULL) {
        (*g_vm)->GetEnv(g_vm, (void**) &env, JNI_VERSION_1_8);
    }
    return env;
}

static int is_guard_name(const char* name) {
    if (name == NULL) {
        return 0;
    }
    return strncmp(name, "a_silly_cat/golems_arsenal/", 27) == 0
        || strncmp(name, "sanctuary/agent/", 16) == 0;
}

/*
 * JNI 没有 GetClassName（那是 Win32 的 API）；取类名走 JVMTI 的 GetClassSignature：
 *   a_silly_cat.golems_arsenal.guard.Anchor → "La_silly_cat/golems_arsenal/guard/Anchor;"
 * 失败一律当"不是守卫类"（fail-open）：宁可放过一次，也不要因为拿不到签名把别人的
 * retransform 全拒了。
 */
static int class_is_guard(jclass cls) {
    if (cls == NULL || g_jvmti == NULL) {
        return 0;
    }
    char* sig = NULL;
    if ((*g_jvmti)->GetClassSignature(g_jvmti, cls, &sig, NULL) != JVMTI_ERROR_NONE || sig == NULL) {
        return 0;
    }
    const char* name = sig;
    if (*name == 'L') {
        name++;
    }
    int hit = is_guard_name(name);
    (*g_jvmti)->Deallocate(g_jvmti, (unsigned char*) sig);
    return hit;
}

static int touches_guard_classes(jint n, const jclass* classes) {
    if (classes == NULL) {
        return 0;
    }
    for (jint i = 0; i < n; i++) {
        if (class_is_guard(classes[i])) {
            return 1;
        }
    }
    return 0;
}

static int touches_guard_redefinitions(jint n, const jvmtiClassDefinition* defs) {
    if (defs == NULL) {
        return 0;
    }
    for (jint i = 0; i < n; i++) {
        if (class_is_guard(defs[i].klass)) {
            return 1;
        }
    }
    return 0;
}

static jvmtiError JNICALL hook_RedefineClasses(jvmtiEnv* e, jint n, const jvmtiClassDefinition* d) {
    JNIEnv* env = jni_env_or_null();
    // 非守卫类：直接转发（C1）。env 拿不到时也无法问 trusted，按"不拦"处理。
    if (!touches_guard_redefinitions(n, d)) {
        return o_RedefineClasses(e, n, d);
    }
    if (env != NULL && java_jvmti_allows(env, "RedefineClasses")) {
        return o_RedefineClasses(e, n, d);
    }
    InterlockedIncrement(&g_jvmtiBlocked);
    return JVMTI_ERROR_NONE;   // C2：静默
}

static jvmtiError JNICALL hook_RetransformClasses(jvmtiEnv* e, jint n, const jclass* c) {
    JNIEnv* env = jni_env_or_null();
    if (!touches_guard_classes(n, c)) {
        return o_RetransformClasses(e, n, c);
    }
    if (env != NULL && java_jvmti_allows(env, "RetransformClasses")) {
        return o_RetransformClasses(e, n, c);
    }
    InterlockedIncrement(&g_jvmtiBlocked);
    return JVMTI_ERROR_NONE;   // C2：静默
}

/* C1：AddCapabilities 不再一刀切拒绝 —— 后 attach 的 agent（JFR/调优工具）要靠它。
 * 真正的门在 Redefine/Retransform 上，按类过滤。 */
static jvmtiError JNICALL hook_AddCapabilities(jvmtiEnv* e, const jvmtiCapabilities* c) {
    return o_AddCapabilities(e, c);
}

static int install_jvmti_gate(JNIEnv* env) {
    if (g_jvmti != NULL) {
        g_gate_status = 1;
        return 1;
    }
    if (g_vm == NULL) {
        g_gate_status = -31;
        return -31;
    }
    if ((*g_vm)->GetEnv(g_vm, (void**) &g_jvmti, JVMTI_VERSION_1_2) != JNI_OK || g_jvmti == NULL) {
        g_gate_status = -32;
        return -32;
    }
    if (o_GetStaticMethodID == NULL || g_runtime_class == NULL) {
        g_gate_status = -33;
        return -33;
    }
    g_jvmti_allowed = o_GetStaticMethodID(env, g_runtime_class, "nativeJvmtiAllowed", "(Ljava/lang/String;)Z");
    if (g_jvmti_allowed == NULL) {
        g_gate_status = -33;
        return -33;
    }
    const struct jvmtiInterface_1_** p = (const struct jvmtiInterface_1_**) g_jvmti;
    struct jvmtiInterface_1_* table = (struct jvmtiInterface_1_*) *p;
    if (table == NULL) {
        g_gate_status = -34;
        return -34;
    }
    o_RedefineClasses = table->RedefineClasses;
    o_RetransformClasses = table->RetransformClasses;
    o_AddCapabilities = table->AddCapabilities;
    DWORD oldP = 0;
    if (!VirtualProtect((LPVOID) table, sizeof(*table), PAGE_READWRITE, &oldP)) {
        g_gate_status = -35;
        return -35;
    }
    table->RedefineClasses = hook_RedefineClasses;
    table->RetransformClasses = hook_RetransformClasses;
    table->AddCapabilities = hook_AddCapabilities;
    VirtualProtect((LPVOID) table, sizeof(*table), oldP, &oldP);
    g_gate_status = 1;
    return 1;
}

/* ---- C5（2026-12-01）：表项巡检 ----
 *
 * 我们换掉的表项本身也是内存：对手可以再换回去，或者把我们的 hook inline 掉。
 * 这里把"表应该长什么样"变成可查询的事实，并提供 repair 入口。
 * 判据只看指针是否仍是我们的函数 —— 不认任何 mod 名字。
 */
static int jvmti_table_intact(void) {
    if (g_jvmti == NULL) {
        return -1;
    }
    struct jvmtiInterface_1_* table = *((struct jvmtiInterface_1_**) g_jvmti);
    if (table == NULL) {
        return -1;
    }
    return (table->RedefineClasses == hook_RedefineClasses
            && table->RetransformClasses == hook_RetransformClasses
            && table->AddCapabilities == hook_AddCapabilities) ? 1 : 0;
}

static int jni_table_intact(void) {
    JNIEnv* env = jni_env_or_null();
    if (env == NULL) {
        return -1;
    }
    const struct JNINativeInterface_* table = *((const struct JNINativeInterface_**) env);
    if (table == NULL) {
        return -1;
    }
    return (table->SetObjectField == hook_SetObjectField
            && table->SetFloatField == hook_SetFloatField
            && table->SetDoubleField == hook_SetDoubleField
            && table->SetStaticObjectField == hook_SetStaticObjectField
            && table->SetStaticIntField == hook_SetStaticIntField
            && table->SetStaticLongField == hook_SetStaticLongField
            && table->SetStaticFloatField == hook_SetStaticFloatField
            && table->SetStaticDoubleField == hook_SetStaticDoubleField) ? 1 : 0;
}

static int repair_tables(void) {
    JNIEnv* env = jni_env_or_null();
    if (env != NULL) {
        struct JNINativeInterface_* jni = *((struct JNINativeInterface_**) env);
        if (jni != NULL) {
            DWORD oldP = 0;
            if (VirtualProtect((LPVOID) jni, sizeof(*jni), PAGE_READWRITE, &oldP)) {
                jni->SetObjectField = hook_SetObjectField;
                jni->SetFloatField = hook_SetFloatField;
                jni->SetDoubleField = hook_SetDoubleField;
                jni->SetStaticObjectField = hook_SetStaticObjectField;
                jni->SetStaticIntField = hook_SetStaticIntField;
                jni->SetStaticLongField = hook_SetStaticLongField;
                jni->SetStaticFloatField = hook_SetStaticFloatField;
                jni->SetStaticDoubleField = hook_SetStaticDoubleField;
                VirtualProtect((LPVOID) jni, sizeof(*jni), oldP, &oldP);
            }
        }
    }
    if (g_jvmti != NULL) {
        struct jvmtiInterface_1_* table = *((struct jvmtiInterface_1_**) g_jvmti);
        if (table != NULL) {
            DWORD oldP = 0;
            if (VirtualProtect((LPVOID) table, sizeof(*table), PAGE_READWRITE, &oldP)) {
                table->RedefineClasses = hook_RedefineClasses;
                table->RetransformClasses = hook_RetransformClasses;
                table->AddCapabilities = hook_AddCapabilities;
                VirtualProtect((LPVOID) table, sizeof(*table), oldP, &oldP);
            }
        }
    }
    return jvmti_table_intact();
}

/** 测试专用：把两张表恢复成原始指针，用来验证巡检确实能发现"被换回去"。 */
static void break_tables_for_test(void) {
    JNIEnv* env = jni_env_or_null();
    if (env != NULL) {
        struct JNINativeInterface_* jni = *((struct JNINativeInterface_**) env);
        if (jni != NULL) {
            DWORD oldP = 0;
            if (VirtualProtect((LPVOID) jni, sizeof(*jni), PAGE_READWRITE, &oldP)) {
                jni->SetObjectField = o_SetObjectField;
                jni->SetFloatField = o_SetFloatField;
                jni->SetDoubleField = o_SetDoubleField;
                jni->SetStaticObjectField = o_SetStaticObjectField;
                jni->SetStaticIntField = o_SetStaticIntField;
                jni->SetStaticLongField = o_SetStaticLongField;
                jni->SetStaticFloatField = o_SetStaticFloatField;
                jni->SetStaticDoubleField = o_SetStaticDoubleField;
                VirtualProtect((LPVOID) jni, sizeof(*jni), oldP, &oldP);
            }
        }
    }
    if (g_jvmti != NULL) {
        struct jvmtiInterface_1_* table = *((struct jvmtiInterface_1_**) g_jvmti);
        if (table != NULL) {
            DWORD oldP = 0;
            if (VirtualProtect((LPVOID) table, sizeof(*table), PAGE_READWRITE, &oldP)) {
                table->RedefineClasses = o_RedefineClasses;
                table->RetransformClasses = o_RetransformClasses;
                table->AddCapabilities = o_AddCapabilities;
                VirtualProtect((LPVOID) table, sizeof(*table), oldP, &oldP);
            }
        }
    }
}

__declspec(dllexport) jint JNICALL Java_sanctuary_agent_NativeLoader_tableIntact(JNIEnv* env, jclass cls) {
    (void) env;
    (void) cls;
    return (jint) jvmti_table_intact();
}

__declspec(dllexport) jint JNICALL Java_sanctuary_agent_NativeLoader_jniTableIntact(JNIEnv* env, jclass cls) {
    (void) cls;
    return (jint) jni_table_intact();
}

__declspec(dllexport) jint JNICALL Java_sanctuary_agent_NativeLoader_repairTables(JNIEnv* env, jclass cls) {
    (void) env;
    (void) cls;
    return (jint) repair_tables();
}

__declspec(dllexport) void JNICALL Java_sanctuary_agent_NativeLoader_testBreakTables(JNIEnv* env, jclass cls) {
    (void) env;
    (void) cls;
    break_tables_for_test();
}

__declspec(dllexport) jint JNICALL Java_sanctuary_agent_NativeLoader_jvmtiBlocked(JNIEnv* env, jclass cls) {    (void) env;
    (void) cls;
    return (jint) g_jvmtiBlocked;
}

__declspec(dllexport) jint JNICALL Java_sanctuary_agent_NativeLoader_install(JNIEnv* env, jclass cls) {
    (void) cls;
    if (env == NULL) {
        g_install_code = -10;
        return -10;
    }
    // v3：install() 是实际使用的路径，JavaVM 必须在这里拿，
    // 否则 install_jvmti_gate() 永远 -31（JVMTI 表门从来没装上）。
    if (g_vm == NULL) {
        if ((*env)->GetJavaVM(env, &g_vm) != JNI_OK || g_vm == NULL) {
            g_install_code = -16;
            return -16;
        }
    }
    capture_table(env);
    int b = bind_java(env);
    if (b != 1) {
        g_install_code = b;
        return b;
    }
    int h = install_hook(env);
    g_install_code = h;
    return h;
}

__declspec(dllexport) jint JNICALL Java_sanctuary_agent_NativeLoader_blocked(JNIEnv* env, jclass cls) {
    (void) env;
    (void) cls;
    return (jint) g_blocked;
}

__declspec(dllexport) jint JNICALL Java_sanctuary_agent_NativeLoader_allowed(JNIEnv* env, jclass cls) {
    (void) env;
    (void) cls;
    return (jint) g_allowed;
}

__declspec(dllexport) jint JNICALL Java_sanctuary_agent_NativeLoader_gate(JNIEnv* env, jclass cls) {
    (void) env;
    (void) cls;
    return (jint) g_gate_status;
}

__declspec(dllexport) jstring JNICALL Java_sanctuary_agent_NativeLoader_lastSite(JNIEnv* env, jclass cls) {
    (void) cls;
    return (*env)->NewStringUTF(env, g_last_site);
}

/**
 * 一行诊断（Java 侧 /ga guard diag 直接贴）。
 * 只包含数字与短名，不含对象标识 —— 可以安全写进日志。
 */
__declspec(dllexport) jstring JNICALL Java_sanctuary_agent_NativeLoader_diag(JNIEnv* env, jclass cls) {
    (void) cls;
    char buf[512];
    snprintf(buf, sizeof(buf),
             "loaded=1 installed=%d code=%d jnitable{allow=%ld deny=%ld last=%s} "
             "jvmti{gate=%d deny=%ld last=%s} policy=c1c2 tables{jvmti=%d,jni=%d} vm=%s",
             g_installed, g_install_code,
             (long) g_allowed, (long) g_blocked, g_last_site,
             g_gate_status, (long) g_jvmtiBlocked, g_last_jvmti_op,
             jvmti_table_intact(), jni_table_intact(),
             g_vm != NULL ? "yes" : "null");
    return (*env)->NewStringUTF(env, buf);
}

// 兼容 -agentpath 路径（可选）
__declspec(dllexport) jint JNICALL Agent_OnAttach(JavaVM* vm, char* options, void* reserved) {
    JNIEnv* env = NULL;
    (void) options;
    (void) reserved;
    g_vm = vm;
    if ((*vm)->GetEnv(vm, (void**) &env, JNI_VERSION_1_8) != JNI_OK) {
        return JNI_ERR;
    }
    capture_table(env);
    if (!bind_java(env)) {
        return JNI_ERR;
    }
    return install_hook(env) ? JNI_OK : JNI_ERR;
}

// ---- 离线测试入口（2026-12-01） ----
//
// 这三个函数只给 native/test 下的 SanctuaryHookTest 用：它们**直接调用 (*env)->SetXxxField**，
// 也就是走"已经被 install() 打过补丁的那张表"，因此能真实验证桩有没有命中。
// 不需要 Minecraft，不需要 agent：只要把 sanctuary.agent.GuardRuntime / NativeLoader 的
// 测试桩放进 classpath 即可（JNI 只按"类名+方法名"绑定）。

static jfieldID lookup_field(JNIEnv* env, jobject target, jstring name, const char* sig) {
    if (env == NULL || target == NULL || name == NULL) {
        return NULL;
    }
    const char* n = (*env)->GetStringUTFChars(env, name, NULL);
    if (n == NULL) {
        return NULL;
    }
    jclass c = (*env)->GetObjectClass(env, target);
    jfieldID f = c == NULL ? NULL : (*env)->GetFieldID(env, c, n, sig);
    (*env)->ReleaseStringUTFChars(env, name, n);
    if (c != NULL) {
        (*env)->DeleteLocalRef(env, c);
    }
    return f;
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_jvmhook_HookTest_writeFloat(JNIEnv* env, jclass cls, jobject target, jstring name, jfloat value) {
    (void) cls;
    jfieldID f = lookup_field(env, target, name, "F");
    if (f == NULL) {
        return -1;
    }
    (*env)->SetFloatField(env, target, f, value);   // ← 经过被打补丁的表
    return 0;
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_jvmhook_HookTest_writeDouble(JNIEnv* env, jclass cls, jobject target, jstring name, jdouble value) {
    (void) cls;
    jfieldID f = lookup_field(env, target, name, "D");
    if (f == NULL) {
        return -1;
    }
    (*env)->SetDoubleField(env, target, f, value);  // ← 经过被打补丁的表
    return 0;
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_jvmhook_HookTest_writeObject(JNIEnv* env, jclass cls, jobject target, jstring name, jobject value) {
    (void) cls;
    jfieldID f = lookup_field(env, target, name, "Ljava/lang/Object;");
    if (f == NULL) {
        return -1;
    }
    (*env)->SetObjectField(env, target, f, value);  // ← 经过被打补丁的表
    return 0;
}

/** 读回避开了门（GetFloatField 没被替换），用来断言"写到底有没有生效"。 */
__declspec(dllexport) jint JNICALL
Java_sanctuary_jvmhook_HookTest_readFloat(JNIEnv* env, jclass cls, jobject target, jstring name, jfloatArray out) {
    (void) cls;
    jfieldID f = lookup_field(env, target, name, "F");
    if (f == NULL || out == NULL) {
        return -1;
    }
    jfloat v = (*env)->GetFloatField(env, target, f);
    (*env)->SetFloatArrayRegion(env, out, 0, 1, &v);
    return 0;
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_jvmhook_HookTest_readDouble(JNIEnv* env, jclass cls, jobject target, jstring name, jdoubleArray out) {
    (void) cls;
    jfieldID f = lookup_field(env, target, name, "D");
    if (f == NULL || out == NULL) {
        return -1;
    }
    jdouble v = (*env)->GetDoubleField(env, target, f);
    (*env)->SetDoubleArrayRegion(env, out, 0, 1, &v);
    return 0;
}

BOOL APIENTRY DllMain(HMODULE module, DWORD reason, LPVOID reserved) {
    (void) module;
    (void) reserved;
    if (reason == DLL_PROCESS_ATTACH) {
        DisableThreadLibraryCalls(module);
    }
    return TRUE;
}
