// Bubble sort and quicksort over pseudo-random data. main returns 1 when both sort correctly.

const int N = 64;

uint seed = 12345;

int next_random() {
    seed = seed * 1103515245u + 12345u;
    return (int)((seed >> 16) & 0x7FFF) - 16384;
}

void bubble_sort(int* a, int n) {
    for (int i = 0; i < n - 1; i++) {
        bool swapped = false;
        for (int j = 0; j < n - 1 - i; j++) {
            if (a[j] > a[j + 1]) {
                int t = a[j];
                a[j] = a[j + 1];
                a[j + 1] = t;
                swapped = true;
            }
        }
        if (!swapped) break;
    }
}

void swap(int* x, int* y) {
    int t = *x;
    *x = *y;
    *y = t;
}

void quick_sort(int* a, int lo, int hi) {
    if (lo >= hi) return;
    int pivot = a[(lo + hi) / 2];
    int i = lo, j = hi;
    while (i <= j) {
        while (a[i] < pivot) i++;
        while (a[j] > pivot) j--;
        if (i <= j) {
            swap(&a[i], &a[j]);
            i++;
            j--;
        }
    }
    quick_sort(a, lo, j);
    quick_sort(a, i, hi);
}

bool sorted(int* a, int n) {
    for (int i = 1; i < n; i++) if (a[i - 1] > a[i]) return false;
    return true;
}

int main() {
    int a[N], b[N];
    int sum = 0;
    for (int i = 0; i < N; i++) {
        a[i] = b[i] = next_random();
        sum += a[i];
    }
    bubble_sort(a, N);
    quick_sort(b, 0, N - 1);
    int sum2 = 0;
    for (int i = 0; i < N; i++) {
        if (a[i] != b[i]) return -2;
        sum2 += a[i];
    }
    return sorted(a, N) && sum == sum2;
}
