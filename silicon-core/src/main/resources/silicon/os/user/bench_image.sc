// bench_image: 3x3 box blur of a generated 64x64 grayscale image, computed twice: directly
// (9 reads per pixel) and separably (row sums, then column sums). Self-check: both give the same
// image, a constant image stays constant, and the histogram counts every pixel once.

const int S = 64;
int img[4096];
int direct[4096];
int rows[4096];
int sep[4096];
int hist[256];

int at(int* a, int x, int y) {
    if (x < 0) x = 0;
    if (y < 0) y = 0;
    if (x >= S) x = S - 1;
    if (y >= S) y = S - 1;
    return a[y * S + x];
}

void blur_direct(int* src, int* dst) {
    for (int y = 0; y < S; y++)
        for (int x = 0; x < S; x++) {
            int s = 0;
            for (int dy = -1; dy <= 1; dy++)
                for (int dx = -1; dx <= 1; dx++) s += at(src, x + dx, y + dy);
            dst[y * S + x] = s / 9;
        }
}

void blur_separable(int* src, int* dst) {
    for (int y = 0; y < S; y++)
        for (int x = 0; x < S; x++) rows[y * S + x] = at(src, x - 1, y) + at(src, x, y) + at(src, x + 1, y);
    for (int y = 0; y < S; y++)
        for (int x = 0; x < S; x++) dst[y * S + x] = (at(rows, x, y - 1) + at(rows, x, y) + at(rows, x, y + 1)) / 9;
}

int main() {
    for (int y = 0; y < S; y++)
        for (int x = 0; x < S; x++) img[y * S + x] = ((x * 4) ^ (y * 3) ^ (int)(rand_next() & 31)) & 255;
    uint start = cycles();
    blur_direct(img, direct);
    blur_separable(img, sep);
    for (int i = 0; i < S * S; i++) hist[direct[i]]++;
    uint elapsed = cycles() - start;
    bool ok = true;
    for (int i = 0; i < S * S; i++) if (direct[i] != sep[i] || direct[i] < 0 || direct[i] > 255) ok = false;
    int total = 0;
    for (int i = 0; i < 256; i++) total += hist[i];
    if (total != S * S) ok = false;
    for (int i = 0; i < S * S; i++) img[i] = 77;
    blur_separable(img, sep);
    for (int i = 0; i < S * S; i++) if (sep[i] != 77) ok = false;
    printf("bench image:    %s %8u cycles (%dx%d blur, centre %d)\n", ok ? "ok    " : "FAILED", elapsed, S, S, direct[32 * S + 32]);
    return ok ? 0 : 1;
}
