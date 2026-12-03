// Run-length compression round trip. main returns the compressed size (= 16).

char input[] = "aaaaabbbcccccccccccd\x01\x01xyzzzz";

// Encodes src[0..n) as (count, byte) pairs with counts up to 255; returns the encoded length.
int rle_encode(const char* src, int n, char* dst) {
    int out = 0;
    int i = 0;
    while (i < n) {
        char c = src[i];
        int run = 1;
        while (i + run < n && src[i + run] == c && run < 255) run++;
        dst[out++] = (char)run;
        dst[out++] = c;
        i += run;
    }
    return out;
}

int rle_decode(const char* src, int n, char* dst) {
    int out = 0;
    for (int i = 0; i < n; i += 2) {
        for (int k = 0; k < src[i]; k++) dst[out++] = src[i + 1];
    }
    return out;
}

int main() {
    int n = sizeof(input) - 1;
    char packed[64];
    char unpacked[64];
    int m = rle_encode(input, n, packed);
    int back = rle_decode(packed, m, unpacked);
    if (back != n) return -1;
    for (int i = 0; i < n; i++) if (unpacked[i] != input[i]) return -2;
    return m;
}
