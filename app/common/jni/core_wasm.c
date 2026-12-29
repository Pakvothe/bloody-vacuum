// Blood has no 32-bit Android target, so there the core is WebAssembly turned into C by wasm2c. Its memory is separate:
// input and output are copied. One instance, one call at a time; after a trap the instance is thrown away.
#include <pthread.h>
#include <stdbool.h>
#include <string.h>
#include "core.h"
#include "wasm-rt-impl.h"
#include "wasm-rt-exceptions.h"
#include "blood_core_wasm.h"

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static w2c_core core;
static bool ready;

int32_t core_call(uint32_t op, const uint8_t *in, uint32_t n, uint8_t *out, uint32_t cap) {
    pthread_mutex_lock(&lock);
    volatile int32_t r = CORE_FAILED;
    if (wasm_rt_impl_try() == 0) {
        if (!ready) {
            wasm_rt_init();
            wasm2c_core_instantiate(&core);
            w2c_core_0x5F_wasm_call_ctors(&core);
            ready = true;
        }
        u32 a = w2c_core_blood_alloc(&core, n ? n : 1, 16), b = w2c_core_blood_alloc(&core, cap ? cap : 1, 16);
        if (a && b) {
            memcpy(core.w2c_memory.data + a, in, n);
            int32_t got = (int32_t) w2c_core_bloody_call(&core, op, a, n, b, cap);
            if (got > 0 && (uint32_t) got <= cap) memcpy(out, core.w2c_memory.data + b, (size_t) got);
            r = got;
        }
        if (a) w2c_core_blood_free(&core, a, n ? n : 1);
        if (b) w2c_core_blood_free(&core, b, cap ? cap : 1);
    } else if (ready) {
        wasm2c_core_free(&core);
        ready = false;
    }
    pthread_mutex_unlock(&lock);
    return r;
}
