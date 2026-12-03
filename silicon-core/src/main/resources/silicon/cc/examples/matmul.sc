// 4x4 integer matrix multiplication. main returns the trace of A*B (= 996).

const int N = 4;

int A[4][4] = {{1, 2, 3, 4}, {5, 6, 7, 8}, {9, 10, 11, 12}, {13, 14, 15, 16}};
int B[4][4] = {{16, 15, 14, 13}, {12, 11, 10, 9}, {8, 7, 6, 5}, {4, 3, 2, 1}};
int C[4][4];

void matmul(int a[4][4], int b[4][4], int c[4][4]) {
    for (int i = 0; i < N; i++) {
        for (int j = 0; j < N; j++) {
            int s = 0;
            for (int k = 0; k < N; k++) s += a[i][k] * b[k][j];
            c[i][j] = s;
        }
    }
}

int main() {
    matmul(A, B, C);
    if (C[0][0] != 80 || C[3][3] != 386) return -1;
    int trace = 0;
    for (int i = 0; i < N; i++) trace += C[i][i];
    return trace;
}
