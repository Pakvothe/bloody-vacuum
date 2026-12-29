#pragma once
#include <stdint.h>
#define CORE_FAILED (-100)
int32_t core_call(uint32_t op, const uint8_t *in, uint32_t n, uint8_t *out, uint32_t cap);
