package com.dualaudio.player.rivulet

/**
 * Ponte JNI para librivulet-engine.so (rivulet-engine embutido).
 *
 * As funções são implementadas em rivulet_jni.c (NDK). O ServerStart BLOQUEIA
 * a thread — o [RivuletEngine] chama numa thread dedicada.
 */
object RivuletNative {
    init {
        // Carrega a lib real primeiro (librivulet-engine.so) e depois o glue.
        // A ordem garante que o dlopen do glue encontre os símbolos.
        System.loadLibrary("rivulet-engine")
    }

    /** Retorna a versão do servidor (ex: "4.21.0"). */
    external fun serverVersion(): String

    /**
     * Inicia o servidor. BLOQUEIA a thread até ServerStop. Retorna 0 ok,
     * 1 erro de init, 2 já rodando.
     */
    external fun serverStart(logPath: String?, envJSON: String?): Int

    /** Para o servidor. Seguro chamar quando não está rodando. */
    external fun serverStop(): Int

    /**
     * Carrega o glue JNI (rivulet_jni). O load real da lib Go é feito por
     * dlopen dentro das chamadas extern — mas o Android precisa que o .so
     * do glue esteja no caminho de libs nativas, então carregamos aqui.
     */
    fun loadGlue() {
        System.loadLibrary("rivulet_jni")
    }
}
