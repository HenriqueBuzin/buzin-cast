#include "vega_pairing_fields.h"
#include <assert.h>

/* Test the local integer-to-field adapter with synthetic bytes only. */
static void check_width(size_t width) {
    unsigned char bytes[257], buffer[258];
    for (size_t i = 0; i < sizeof(bytes); ++i) bytes[i] = (unsigned char)(i + 1);
    for (size_t count = 1; count <= width; ++count) {
        memset(buffer, 0xA5, sizeof(buffer));
        assert(store_pairing_field(buffer + 1, width, bytes, (int)count));
        assert(buffer[0] == 0xA5 && buffer[width + 1] == 0xA5);
        for (size_t i = 0; i < width - count; ++i) assert(buffer[1 + i] == 0);
        assert(!memcmp(buffer + 1 + width - count, bytes, count));
    }

    memset(buffer, 0xA5, sizeof(buffer));
    assert(!store_pairing_field(buffer, width, NULL, 1));
    assert(!store_pairing_field(buffer, width, bytes, 0));
    assert(!store_pairing_field(buffer, width, bytes, -1));
    assert(!store_pairing_field(buffer, width, bytes, (int)width + 1));
    for (size_t i = 0; i < sizeof(buffer); ++i) assert(buffer[i] == 0xA5);
}

int main(void) {
    check_width(16);
    check_width(256);
    return 0;
}
