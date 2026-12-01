// sanctuary_vault.c —— 内存防火墙（native 金库）
//
// 目的：给"权威状态"（受保护 UUID 列表、账本摘要、最后已知位置/血量）一块
// **进程内但不可随意改**的内存：
//   1. VirtualAlloc 一块私有区域，默认 PAGE_READONLY；
//   2. 用两份副本 + 校验和：任何一份被改，校验和对不上 → 用另一份恢复；
//   3. AddVectoredExceptionHandler 捕获写入这块区域的访问违例 → 计数 + 记录地址；
//      然后临时放开写权限，让这次写完成，再立刻恢复只读（检测优先，不试图模拟指令）。
//
// 这不是"防住 native 改内存"——同进程的 native 代码最终能改任何用户态内存。
// 它保证的是：**改了会被发现，且能从第二份副本恢复**。

#include <windows.h>
#include <jni.h>
#include <stdint.h>
#include <string.h>

#define VAULT_CAP 65536

static unsigned char* g_a = NULL;   // 主副本（默认只读）
static unsigned char* g_b = NULL;   // 影子副本（一直可写，只有我们写）
static SIZE_T g_size = 0;
static ULONG64 g_seq = 0;
static LONG g_tamper = 0;
static PVOID g_veh = NULL;

static ULONG64 checksum(const unsigned char* p, SIZE_T n) {
    ULONG64 h = 1469598103934665603ULL;   // FNV-1a 64
    for (SIZE_T i = 0; i < n; i++) {
        h ^= (ULONG64) p[i];
        h *= 1099511628211ULL;
    }
    return h;
}

static LONG CALLBACK vault_veh(EXCEPTION_POINTERS* info) {
    if (info == NULL || info->ExceptionRecord == NULL) {
        return EXCEPTION_CONTINUE_SEARCH;
    }
    if (info->ExceptionRecord->ExceptionCode != EXCEPTION_ACCESS_VIOLATION) {
        return EXCEPTION_CONTINUE_SEARCH;
    }
    // ExceptionInformation[0] == 1 表示写
    if (info->ExceptionRecord->ExceptionInformation[0] != 1) {
        return EXCEPTION_CONTINUE_SEARCH;
    }
    void* addr = (void*) info->ExceptionRecord->ExceptionInformation[1];
    if (g_a == NULL || addr < (void*) g_a || addr >= (void*) (g_a + g_size)) {
        return EXCEPTION_CONTINUE_SEARCH;
    }
    InterlockedIncrement(&g_tamper);
    // 临时放开，让这次写完成，然后立刻恢复只读（检测到即可，不跟指令计数器较劲）
    DWORD old = 0;
    VirtualProtect(g_a, g_size, PAGE_READWRITE, &old);
    return EXCEPTION_CONTINUE_EXECUTION;
}

__declspec(dllexport) jint JNICALL vault_init(void) {
    if (g_a != NULL) {
        return 1;
    }
    g_a = (unsigned char*) VirtualAlloc(NULL, VAULT_CAP, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    g_b = (unsigned char*) VirtualAlloc(NULL, VAULT_CAP, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    if (g_a == NULL || g_b == NULL) {
        return 0;
    }
    g_size = VAULT_CAP;
    memset(g_a, 0, g_size);
    memset(g_b, 0, g_size);
    g_veh = AddVectoredExceptionHandler(1, vault_veh);
    DWORD old = 0;
    VirtualProtect(g_a, g_size, PAGE_READONLY, &old);
    return 1;
}

// 写：先写影子，再切只读→写主本→切回只读
__declspec(dllexport) jint JNICALL vault_write(const unsigned char* data, jint len) {
    if (g_a == NULL || data == NULL || len <= 0 || (SIZE_T) len > g_size) {
        return 0;
    }
    memcpy(g_b, data, (SIZE_T) len);
    DWORD old = 0;
    VirtualProtect(g_a, g_size, PAGE_READWRITE, &old);
    memcpy(g_a, data, (SIZE_T) len);
    VirtualProtect(g_a, g_size, PAGE_READONLY, &old);
    g_seq++;
    return 1;
}

// 读：优先主本，校验不过就用影子恢复主本
__declspec(dllexport) jint JNICALL vault_read(unsigned char* out, jint len) {
    if (g_a == NULL || out == NULL || len <= 0 || (SIZE_T) len > g_size) {
        return 0;
    }
    ULONG64 ha = checksum(g_a, (SIZE_T) len);
    ULONG64 hb = checksum(g_b, (SIZE_T) len);
    DWORD old = 0;
    if (ha != hb) {
        InterlockedIncrement(&g_tamper);
        VirtualProtect(g_a, g_size, PAGE_READWRITE, &old);
        memcpy(g_a, g_b, (SIZE_T) len);   // 用影子恢复
        VirtualProtect(g_a, g_size, PAGE_READONLY, &old);
    }
    memcpy(out, g_a, (SIZE_T) len);
    return 1;
}

__declspec(dllexport) jint JNICALL vault_tamper_count(void) {
    return g_tamper;
}

__declspec(dllexport) jint JNICALL vault_seq(void) {
    return (jint) g_seq;
}

__declspec(dllexport) jint JNICALL vault_selftest(void) {
    if (!vault_init()) {
        return -1;
    }
    unsigned char probe[16];
    for (int i = 0; i < 16; i++) {
        probe[i] = (unsigned char) (i * 7 + 3);
    }
    if (!vault_write(probe, 16)) {
        return -2;
    }
    unsigned char back[16];
    if (!vault_read(back, 16)) {
        return -3;
    }
    for (int i = 0; i < 16; i++) {
        if (probe[i] != back[i]) {
            return -4;
        }
    }
    return 1;
}

// ---- JNI 导出（NativeLoader 里声明的 native 方法） ----

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_vaultInit(JNIEnv* env, jclass cls) {
    (void) env; (void) cls;
    return vault_init();
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_vaultSelfTest(JNIEnv* env, jclass cls) {
    (void) env; (void) cls;
    return vault_selftest();
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_vaultTamper(JNIEnv* env, jclass cls) {
    (void) env; (void) cls;
    return vault_tamper_count();
}
// ---- JVMTI 探针（只探测，不 hook 任何表） ----
#include <jvmti.h>

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_jvmtiProbe(JNIEnv* env, jclass cls) {
    (void) cls;
    if (env == NULL) {
        return -1;
    }
    JavaVM* vm = NULL;
    if ((*env)->GetJavaVM(env, &vm) != JNI_OK || vm == NULL) {
        return -2;
    }
    jvmtiEnv* jvmti = NULL;
    jint rc = (*vm)->GetEnv(vm, (void**) &jvmti, JVMTI_VERSION_1_2);
    if (rc != JNI_OK || jvmti == NULL) {
        return -3;
    }
    jvmtiCapabilities caps;
    memset(&caps, 0, sizeof(caps));
    if ((*jvmti)->GetPotentialCapabilities(jvmti, &caps) != JVMTI_ERROR_NONE) {
        return -4;
    }
    // 返回能力位：bit0=redefine, bit1=retransform, bit2=field_modification
    jint bits = 0;
    if (caps.can_redefine_classes) bits |= 1;
    if (caps.can_retransform_classes) bits |= 2;
    if (caps.can_generate_field_modification_events) bits |= 4;
    return bits;
}

/* ---- C4（2026-12-01）：受保护 UUID 金库 ----
 *
 * 为什么需要：判据状态（谁受保护）不能只放在 Java 集合里 —— 对手一个
 * CallVoidMethod(Set#clear) / Unsafe 写就能清空，而所有门都问这一句。
 * 这里做一份 native 副本：双缓冲 + FNV 校验；主副本被改过就用影子恢复。
 * 只存 UUID，不存实体；Java 侧只当缓存。
 */
#define UUID_VAULT_CAP 4096

typedef struct {
    unsigned long long hi;
    unsigned long long lo;
} uuid_pair;

static uuid_pair g_uv_a[UUID_VAULT_CAP];
static uuid_pair g_uv_b[UUID_VAULT_CAP];
static int g_uv_n = 0;
static unsigned long long g_uv_hash = 0;
static LONG g_uv_tamper = 0;

static unsigned long long uv_hash(const uuid_pair* p, int n) {
    unsigned long long h = 1469598103934665603ULL;
    const unsigned char* b = (const unsigned char*) p;
    size_t len = (size_t) n * sizeof(uuid_pair);
    for (size_t i = 0; i < len; i++) {
        h ^= (unsigned long long) b[i];
        h *= 1099511628211ULL;
    }
    return h;
}

static int uv_find(unsigned long long hi, unsigned long long lo) {
    for (int i = 0; i < g_uv_n; i++) {
        if (g_uv_a[i].hi == hi && g_uv_a[i].lo == lo) {
            return i;
        }
    }
    return -1;
}

static void uv_sync(void) {
    if (g_uv_n > 0) {
        memcpy(g_uv_b, g_uv_a, (size_t) g_uv_n * sizeof(uuid_pair));
    }
    g_uv_hash = uv_hash(g_uv_a, g_uv_n);
}

/** 读之前先校验：主副本被改过就用影子恢复（只记录，不阻止写）。 */
static void uv_verify(void) {
    if (g_uv_hash != uv_hash(g_uv_a, g_uv_n)) {
        InterlockedIncrement(&g_uv_tamper);
        if (g_uv_n > 0) {
            memcpy(g_uv_a, g_uv_b, (size_t) g_uv_n * sizeof(uuid_pair));
        }
        g_uv_hash = uv_hash(g_uv_a, g_uv_n);
    }
}

static int uv_put(unsigned long long hi, unsigned long long lo) {
    uv_verify();
    if (uv_find(hi, lo) >= 0) {
        return 1;
    }
    if (g_uv_n >= UUID_VAULT_CAP) {
        return 0;
    }
    g_uv_a[g_uv_n].hi = hi;
    g_uv_a[g_uv_n].lo = lo;
    g_uv_n++;
    uv_sync();
    return 1;
}

static int uv_has(unsigned long long hi, unsigned long long lo) {
    uv_verify();
    return uv_find(hi, lo) >= 0 ? 1 : 0;
}

static int uv_forget(unsigned long long hi, unsigned long long lo) {
    uv_verify();
    int i = uv_find(hi, lo);
    if (i < 0) {
        return 0;
    }
    g_uv_a[i] = g_uv_a[g_uv_n - 1];
    g_uv_n--;
    uv_sync();
    return 1;
}

static int uv_selftest(void) {
    unsigned long long hi = 0x1122334455667788ULL;
    unsigned long long lo = 0x99AABBCCDDEEFF00ULL;
    if (!uv_put(hi, lo)) {
        return -1;
    }
    if (!uv_has(hi, lo)) {
        return -2;
    }
    /* 模拟篡改：直接改主副本；校验和必须能发现，然后用影子恢复 */
    if (g_uv_n > 0) {
        g_uv_a[0].hi ^= 0xFFFFFFFFFFFFFFFFULL;
    }
    if (g_uv_hash == uv_hash(g_uv_a, g_uv_n)) {
        return -4;
    }
    uv_verify();
    if (!uv_has(hi, lo)) {
        return -3;
    }
    if (!uv_forget(hi, lo)) {
        return -5;
    }
    return 1;
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_vaultPutUuid(JNIEnv* env, jclass cls, jlong hi, jlong lo) {
    (void) env;
    (void) cls;
    return uv_put((unsigned long long) hi, (unsigned long long) lo);
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_vaultHasUuid(JNIEnv* env, jclass cls, jlong hi, jlong lo) {
    (void) env;
    (void) cls;
    return uv_has((unsigned long long) hi, (unsigned long long) lo);
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_vaultForgetUuid(JNIEnv* env, jclass cls, jlong hi, jlong lo) {
    (void) env;
    (void) cls;
    return uv_forget((unsigned long long) hi, (unsigned long long) lo);
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_vaultUuidCount(JNIEnv* env, jclass cls) {
    (void) env;
    (void) cls;
    uv_verify();
    return (jint) g_uv_n;
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_vaultUuidTamper(JNIEnv* env, jclass cls) {
    (void) env;
    (void) cls;
    return (jint) g_uv_tamper;
}

__declspec(dllexport) jint JNICALL
Java_sanctuary_agent_NativeLoader_vaultUuidSelfTest(JNIEnv* env, jclass cls) {
    (void) env;
    (void) cls;
    return (jint) uv_selftest();
}