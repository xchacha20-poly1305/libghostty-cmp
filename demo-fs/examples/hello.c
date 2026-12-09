#include <stdio.h>
#include <stdlib.h>

static void print_gradient(int steps) {
    for (int i = 0; i < steps; i++) {
        int r = (i * 255) / (steps - 1);
        int g = 110;
        int b = 255 - r;
        printf("\x1b[48;2;%d;%d;%dm  \x1b[0m", r, g, b);
    }
    putchar('\n');
}

int main(void) {
    puts("Hello from C inside libghostty-cmp!");
    print_gradient(16);
    return EXIT_SUCCESS;
}
