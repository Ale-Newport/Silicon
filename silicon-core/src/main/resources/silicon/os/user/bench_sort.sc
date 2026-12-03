// bench_sort: quicksort 3000 pseudo-random even numbers, then binary-search 1000 keys. Self-checks:
// the result is ordered and a permutation of the input (sum and xor kept); every present key is
// found where it belongs and absent (odd) keys are not found.

const int N = 3000;
int data[3000];

void quicksort(int* a, int lo, int hi) {
    while (lo < hi) {
        int p = a[(lo + hi) / 2], i = lo, j = hi;
        while (i <= j) {
            while (a[i] < p) i++;
            while (a[j] > p) j--;
            if (i <= j) {
                int t = a[i];
                a[i] = a[j];
                a[j] = t;
                i++;
                j--;
            }
        }
        if (j - lo < hi - i) {   // recurse into the smaller part
            quicksort(a, lo, j);
            lo = i;
        } else {
            quicksort(a, i, hi);
            hi = j;
        }
    }
}

int bsearch(int* a, int n, int key) {
    int lo = 0, hi = n - 1;
    while (lo <= hi) {
        int mid = (lo + hi) / 2;
        if (a[mid] == key) return mid;
        if (a[mid] < key) lo = mid + 1;
        else hi = mid - 1;
    }
    return -1;
}

int main() {
    uint sum = 0, x = 0;
    for (int i = 0; i < N; i++) {
        data[i] = (int)(rand_next() & 0xFFFF) * 2;
        sum += (uint)data[i];
        x ^= (uint)data[i];
    }
    uint start = cycles();
    quicksort(data, 0, N - 1);
    int found = 0;
    bool ok = true;
    for (int k = 0; k < 1000; k++) {
        int key = data[(k * 7919) % N];
        int at = bsearch(data, N, key);
        if (at < 0 || data[at] != key) ok = false;
        else found++;
        if (bsearch(data, N, key + 1) >= 0) ok = false;
    }
    uint elapsed = cycles() - start;
    uint sum2 = 0, x2 = 0;
    for (int i = 0; i < N; i++) {
        if (i > 0 && data[i - 1] > data[i]) ok = false;
        sum2 += (uint)data[i];
        x2 ^= (uint)data[i];
    }
    if (sum2 != sum || x2 != x || found != 1000) ok = false;
    printf("bench sort:     %s %8u cycles (%d items, %d searches)\n", ok ? "ok    " : "FAILED", elapsed, N, found);
    return ok ? 0 : 1;
}
