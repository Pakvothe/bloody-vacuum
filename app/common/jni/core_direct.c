// Calls the Blood library directly.
#include "core.h"
#include "blood_core.h"

int32_t core_call(uint32_t op, const uint8_t *in, uint32_t n, uint8_t *out, uint32_t cap) {
    int32_t r = bloody_call(op, in, n, out, cap);
    return blood_last_trap_code() != 0 ? CORE_FAILED : r;
}
