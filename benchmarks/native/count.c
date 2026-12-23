#include <stdio.h>
#include <stdlib.h>
#include <windows.h>
#include "bytes.h"

typedef int64_t (*counter)(const uint8_t *, size_t);

static double run(counter count, const uint8_t *data, size_t size, int64_t expected, int iterations) {
    LARGE_INTEGER frequency, start, stop;
    QueryPerformanceFrequency(&frequency);
    QueryPerformanceCounter(&start);
    for (int i = 0; i < iterations; ++i) {
        int64_t value = count(data, size);
        if (blood_cdylib_last_trap() || value != expected) {
            fprintf(stderr, "Incorrect native result: %s\n", blood_last_trap_msg());
            exit(1);
        }
    }
    QueryPerformanceCounter(&stop);
    return 1e6 * (stop.QuadPart - start.QuadPart) / (frequency.QuadPart * (double)iterations);
}

int main(void) {
    static uint8_t data[1 << 20];
    FILE *input;
    if (fopen_s(&input, "input.bin", "rb") || fread(data, 1, sizeof data, input) != sizeof data) return 1;
    fclose(input);
    if (blood_thread_enter() != 0) return 1;
    int64_t expected = 0;
    for (size_t i = 0; i < sizeof data; ++i) expected += data[i] != 0;

    run(checked_count, data, sizeof data, expected, 500);
    run(count_non_zero, data, sizeof data, expected, 1000);
    puts("sample,checked_us,optimized_us,empty_us");
    for (int i = 0; i < 10; ++i) {
        double checked, optimized;
        if ((i & 1) == 0) checked = run(checked_count, data, sizeof data, expected, 400);
        optimized = run(count_non_zero, data, sizeof data, expected, 2000);
        if (i & 1) checked = run(checked_count, data, sizeof data, expected, 400);
        double empty = run(count_non_zero, data, 0, 0, 1000000);
        printf("%d,%.6f,%.6f,%.6f\n", i + 1, checked, optimized, empty);
    }
    blood_thread_leave();
    return 0;
}
