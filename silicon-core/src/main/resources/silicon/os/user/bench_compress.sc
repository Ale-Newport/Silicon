// bench_compress: LZ77-style compression of 2 KiB of generated text (64-byte window), then
// decompression. Also run-length codes 2 KiB of run-heavy data. Self-check: both round trips
// reproduce the input exactly and the text really shrinks.
//
// LZ format: a control byte c < 128 is followed by c + 1 literal bytes; c >= 128 is a match of
// length c - 128 + 3 (3..130 bytes) at distance 1 + the next byte (1..256).

const int N = 2048;
const int WINDOW = 64;
char text[2048];
char packed[4096];
char unpacked[2048];
char runs[2048];
char rle[4200];
char unrle[2048];

int lz_compress(char* in, int n, char* out) {
    int o = 0, i = 0, lit_start = 0;
    while (i < n) {
        int best = 0, dist = 0;
        int from = i - WINDOW < 0 ? 0 : i - WINDOW;
        for (int j = from; j < i; j++) {
            int len = 0;
            while (i + len < n && len < 130 && in[j + len] == in[i + len]) len++;
            if (len > best) { best = len; dist = i - j; }
        }
        if (best >= 3) {
            while (lit_start < i) {  // flush pending literals
                int k = i - lit_start > 128 ? 128 : i - lit_start;
                out[o++] = (char)(k - 1);
                for (int m = 0; m < k; m++) out[o++] = in[lit_start++];
            }
            out[o++] = (char)(128 + best - 3);
            out[o++] = (char)(dist - 1);
            i += best;
            lit_start = i;
        } else {
            i++;
        }
    }
    while (lit_start < n) {
        int k = n - lit_start > 128 ? 128 : n - lit_start;
        out[o++] = (char)(k - 1);
        for (int m = 0; m < k; m++) out[o++] = in[lit_start++];
    }
    return o;
}

int lz_decompress(char* in, int n, char* out, int max) {
    int i = 0, o = 0;
    while (i < n) {
        int c = in[i++];
        if (c < 128) {
            if (o + c + 1 > max || i + c + 1 > n) return -1;
            for (int k = 0; k <= c; k++) out[o++] = in[i++];
        } else {
            if (i >= n) return -1;
            int len = c - 128 + 3, dist = in[i++] + 1;
            if (dist > o || o + len > max) return -1;
            for (int k = 0; k < len; k++) { out[o] = out[o - dist]; o++; }
        }
    }
    return o;
}

int rle_compress(char* in, int n, char* out) {
    int o = 0, i = 0;
    while (i < n) {
        int len = 1;
        while (i + len < n && len < 255 && in[i + len] == in[i]) len++;
        out[o++] = (char)len;
        out[o++] = in[i];
        i += len;
    }
    return o;
}

int rle_decompress(char* in, int n, char* out, int max) {
    int o = 0;
    for (int i = 0; i + 1 < n; i += 2) {
        if (o + in[i] > max) return -1;
        for (int k = 0; k < in[i]; k++) out[o++] = in[i + 1];
    }
    return o;
}

int main() {
    const char* words[8];
    words[0] = "silicon ";
    words[1] = "kernel ";
    words[2] = "process ";
    words[3] = "the ";
    words[4] = "memory ";
    words[5] = "page ";
    words[6] = "shell, ";
    words[7] = "trap. ";
    int n = 0;
    while (n < N) {
        const char* w = words[rand_next() % 8];
        while (*w && n < N) text[n++] = *w++;
    }
    for (int i = 0; i < N; i++) runs[i] = (char)('a' + (i / (5 + i / 128)) % 5);
    uint start = cycles();
    int packed_len = lz_compress(text, N, packed);
    int back = lz_decompress(packed, packed_len, unpacked, N);
    int rle_len = rle_compress(runs, N, rle);
    int rle_back = rle_decompress(rle, rle_len, unrle, N);
    uint elapsed = cycles() - start;
    bool ok = back == N && memcmp(text, unpacked, (uint)N) == 0 && packed_len < N / 2
        && rle_len < N && rle_back == N && memcmp(runs, unrle, (uint)N) == 0;
    printf("bench compress: %s %8u cycles (lz %d -> %d bytes, rle %d -> %d)\n", ok ? "ok    " : "FAILED", elapsed, N, packed_len, N, rle_len);
    return ok ? 0 : 1;
}
