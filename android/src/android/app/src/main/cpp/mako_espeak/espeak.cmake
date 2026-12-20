# makoMuse: eSpeak NG, which turns text into the phonemes Piper voices read (sherpa-onnx 2.x no
# longer does). scripts/android/fetch-espeak.sh puts its source, at a pinned commit, in
# cpp/espeak-ng; only the library is built here, without audio output, MBROLA, Klatt or the
# data (the English data is compiled by the fetch script into assets/mako/espeak-ng-data).
set(MAKO_ESPEAK_SRC ${CMAKE_CURRENT_LIST_DIR}/../espeak-ng)
if(NOT EXISTS ${MAKO_ESPEAK_SRC}/CMakeLists.txt)
    message(FATAL_ERROR "eSpeak NG is missing: run scripts/android/fetch-espeak.sh (build-natives.sh does)")
endif()

foreach(_off BUILD_SHARED_LIBS COMPILE_INTONATIONS ENABLE_TESTS ESPEAK_BUILD_MANPAGES
        USE_ASYNC USE_MBROLA USE_LIBSONIC USE_LIBPCAUDIO USE_KLATT USE_SPEECHPLAYER)
    set(${_off} OFF CACHE BOOL "makoMuse: eSpeak NG as a phonemizer only" FORCE)
endforeach()
add_subdirectory(${MAKO_ESPEAK_SRC} ${CMAKE_CURRENT_BINARY_DIR}/espeak-ng EXCLUDE_FROM_ALL)

add_library(mako_espeak SHARED
    ${CMAKE_CURRENT_LIST_DIR}/mako_phonemes.c
    ${CMAKE_CURRENT_LIST_DIR}/mako_espeak_jni.c
)
target_include_directories(mako_espeak PRIVATE ${MAKO_ESPEAK_SRC}/src/include)
target_link_libraries(mako_espeak PRIVATE espeak-ng)
