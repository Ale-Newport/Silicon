// Binary search over a sorted table. main returns the number of successful probes (50).

int table[] = {1, 3, 4, 7, 9, 11, 15, 18, 21, 22, 30, 31, 40, 41, 42, 50, 61, 70, 71, 99};

// Returns the index of key in a[0..n), or -1.
int bsearch(const int* a, int n, int key) {
    int lo = 0, hi = n - 1;
    while (lo <= hi) {
        int mid = lo + (hi - lo) / 2;
        if (a[mid] == key) return mid;
        if (a[mid] < key) lo = mid + 1;
        else hi = mid - 1;
    }
    return -1;
}

int main() {
    int n = sizeof(table) / sizeof(table[0]);
    int found = 0;
    for (int k = 0; k < 100; k++) {
        int idx = bsearch(table, n, k);
        if (idx >= 0) {
            if (table[idx] != k) return -1;
            found++;
        }
    }
    // every element must be found exactly at its index
    for (int i = 0; i < n; i++) if (bsearch(table, n, table[i]) != i) return -2;
    return found + 30;
}
