#ifndef ANNEX_CORE_H
#define ANNEX_CORE_H
#include <stdint.h>
#include <stddef.h>
uint64_t annex_create(int32_t initiator, const uint8_t *secret, size_t secret_len, const uint8_t *pairing, size_t pairing_len);
intptr_t annex_call(uint64_t handle, int32_t operation, const uint8_t *input, size_t length, uint8_t *output, size_t capacity);
void annex_destroy(uint64_t handle);
#endif
