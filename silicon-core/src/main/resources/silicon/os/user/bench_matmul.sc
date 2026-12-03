// bench_matmul: multiply two 32x32 integer matrices. Self-check without a stored answer:
// (A*B)*v must equal A*(B*v) for a pseudo-random vector v (Freivalds' identity, exact here).

const int N = 32;
int A[32][32];
int B[32][32];
int C[32][32];

int main() {
    for (int i = 0; i < N; i++)
        for (int j = 0; j < N; j++) {
            A[i][j] = (int)(rand_next() % 201) - 100;
            B[i][j] = (int)(rand_next() % 201) - 100;
        }
    uint start = cycles();
    for (int i = 0; i < N; i++)
        for (int j = 0; j < N; j++) {
            int s = 0;
            for (int k = 0; k < N; k++) s += A[i][k] * B[k][j];
            C[i][j] = s;
        }
    uint elapsed = cycles() - start;
    int v[32];
    int bv[32];
    for (int i = 0; i < N; i++) v[i] = (int)(rand_next() % 21) - 10;
    for (int i = 0; i < N; i++) {
        bv[i] = 0;
        for (int k = 0; k < N; k++) bv[i] += B[i][k] * v[k];
    }
    bool ok = true;
    int trace = 0;
    for (int i = 0; i < N; i++) {
        int left = 0, right = 0;
        for (int k = 0; k < N; k++) {
            left += C[i][k] * v[k];
            right += A[i][k] * bv[k];
        }
        if (left != right) ok = false;
        trace += C[i][i];
    }
    printf("bench matmul:   %s %8u cycles (%dx%d, trace %d)\n", ok ? "ok    " : "FAILED", elapsed, N, N, trace);
    return ok ? 0 : 1;
}
