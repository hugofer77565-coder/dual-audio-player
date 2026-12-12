# CMakeLists.txt — compila rivulet_jni.c (ponte JNI p/ librivulet-engine.so)
cmake_minimum_required(VERSION 3.22.1)
project(rivulet_jni C)

# A lib real (librivulet-engine.so) já está em jniLibs/<abi>/ e é carregada
# dinamicamente pelo linker Android (o símbolo ServerStart é resolvido em
# runtime quando System.loadLibrary("rivulet-engine") roda ANTES do glue).
# O glue só referencia os símbolos; ligamos com -Wl,--allow-shlib-undefined
# (padrão no Android) e deixamos o símbolo para a lib empacotada.

add_library(rivulet_jni SHARED rivulet_jni.c)

# libc++ (o .so Go não usa, mas o libmpv do AAR traz; não interfere)
target_link_libraries(rivulet_jni log)

# Expor o símbolo do glue JNI corretamente (JNI_OnLoad não é necessário —
# o System.loadLibrary("rivulet_jni") resolve as funções Java_... diretamente).
