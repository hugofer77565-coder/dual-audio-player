// rivulet_jni.c — ponte JNI para librivulet-engine.so (rivulet-engine embutido).
//
// Usa dlopen/dlsym (em vez de link direto) para resolver ServerStart/ServerStop:
// - não exige que o linker ache o símbolo em build/link time
// - permite carregar a lib em runtime com caminho absoluto (filesDir + .so)
// - robusto contra ordem de carregamento no Android

#include <jni.h>
#include <dlfcn.h>
#include <string.h>
#include <android/log.h>

#define LOG_TAG "RivuletJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

typedef char* (*fn_server_version)(void);
typedef int   (*fn_server_start)(char*, char*);
typedef int   (*fn_server_stop)(void);

static void* g_lib = NULL;
static fn_server_version  g_version = NULL;
static fn_server_start    g_start = NULL;
static fn_server_stop     g_stop = NULL;

// Resolve os símbolos da lib. Chamado antes de qualquer uso.
// Usa RTLD_DEFAULT: a lib real é carregada pelo System.loadLibrary("rivulet-engine")
// antes do glue (RivuletNative.init), então os símbolos já estão no processo.
// Retorna 0 em sucesso.
static int ensure_resolved() {
    if (g_lib) return 0;
    g_lib = dlopen("librivulet-engine.so", RTLD_LAZY | RTLD_LOCAL);
    if (!g_lib) {
        // Fallback: procura no espaço de endereçamento do processo inteiro
        // (a lib já foi carregada pelo System.loadLibrary).
        LOGE("dlopen nome falhou (%s), tentando RTLD_DEFAULT", dlerror());
    }
    g_version = (fn_server_version)(g_lib ? dlsym(g_lib, "ServerVersion") : dlsym(RTLD_DEFAULT, "ServerVersion"));
    g_start   = (fn_server_start)(g_lib ? dlsym(g_lib, "ServerStart") : dlsym(RTLD_DEFAULT, "ServerStart"));
    g_stop    = (fn_server_stop)(g_lib ? dlsym(g_lib, "ServerStop") : dlsym(RTLD_DEFAULT, "ServerStop"));
    if (!g_start || !g_stop) {
        LOGE("dlsym ServerStart/ServerStop falhou: %s", dlerror());
        if (g_lib) { dlclose(g_lib); g_lib = NULL; }
        return -1;
    }
    LOGI("símbolos resolvidos (version=%p start=%p stop=%p)",
         (void*)g_version, (void*)g_start, (void*)g_stop);
    return 0;
}

JNIEXPORT jstring JNICALL
Java_com_dualaudio_player_rivulet_RivuletNative_serverVersion(JNIEnv* env, jclass clazz) {
    (void)clazz;
    if (ensure_resolved() != 0 || !g_version) {
        return (*env)->NewStringUTF(env, "desconhecido");
    }
    char* v = g_version();
    if (!v) v = "";
    return (*env)->NewStringUTF(env, v);
}

// ServerStart BLOQUEIA a thread — o Kotlin DEVE chamar isto numa thread própria.
JNIEXPORT jint JNICALL
Java_com_dualaudio_player_rivulet_RivuletNative_serverStart(
    JNIEnv* env, jclass clazz, jstring logPath, jstring envJSON
) {
    (void)clazz;
    if (ensure_resolved() != 0) return -1;

    const char* lp = logPath ? (*env)->GetStringUTFChars(env, logPath, NULL) : NULL;
    const char* ej = envJSON ? (*env)->GetStringUTFChars(env, envJSON, NULL) : NULL;
    LOGI("ServerStart(logPath=%s)", lp ? lp : "(null)");

    int ret = g_start((char*)lp, (char*)ej);

    if (ej) (*env)->ReleaseStringUTFChars(env, envJSON, ej);
    if (lp) (*env)->ReleaseStringUTFChars(env, logPath, lp);
    LOGI("ServerStart retornou %d", ret);
    return ret;
}

JNIEXPORT jint JNICALL
Java_com_dualaudio_player_rivulet_RivuletNative_serverStop(JNIEnv* env, jclass clazz) {
    (void)env; (void)clazz;
    if (ensure_resolved() != 0) return -1;
    LOGI("ServerStop()");
    return g_stop();
}
