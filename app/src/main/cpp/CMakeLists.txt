cmake_minimum_required(VERSION 3.22)
project(ainucleus_jni CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# رؤوس llama.cpp المتطابقة مع المكتبات المجمّعة مسبقاً في jniLibs
include_directories(${CMAKE_CURRENT_SOURCE_DIR}/include)

# مكتبات llama.cpp المجمّعة مسبقاً (تُحزم في APK من jniLibs)
set(JNILIBS_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI})

add_library(llama SHARED IMPORTED)
set_target_properties(llama PROPERTIES IMPORTED_LOCATION ${JNILIBS_DIR}/libllama.so)

add_library(ggml SHARED IMPORTED)
set_target_properties(ggml PROPERTIES IMPORTED_LOCATION ${JNILIBS_DIR}/libggml.so)

# ============================================================
# الإصلاح الجذري لفشل dlopen «cannot locate symbol llama_backend_init»:
# الربط الصريح بـ libllama.so و libggml.so يضيف DT_NEEDED إلى
# libainucleus_jni.so، فيصبح dlopen ذاتياً: الرابط يحمّل التبعيات
# ويحل كل الرموز بنفسه بغض النظر عن ترتيب System.loadLibrary.
# ============================================================
add_library(ainucleus_jni SHARED native_llama.cpp)

find_library(log-lib log)
target_link_libraries(ainucleus_jni
    llama
    ggml
    ${log-lib}
)

# منع أي رمز غير محلول وقت الربط — إن فشل البناء هنا فذلك تشخيص مبكر
target_link_options(ainucleus_jni PRIVATE -Wl,--no-undefined)
