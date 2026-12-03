// bench_parallel: counts the primes below 100000 with 4 worker processes, each sieving a quarter
// of the range (segmented sieve) and returning its count as its exit status. Self-check: the
// total is pi(100000) = 9592. With one hart the workers time-share the CPU under the
// scheduler, so this measures multiprocess overhead rather than speed-up.

const int LIMIT = 100000;
const int WORKERS = 4;
char seg[25000];

int count_primes(int lo, int hi) {
    for (int i = 0; i < hi - lo; i++) seg[i] = 1;
    for (int p = 2; p * p < hi; p++) {
        bool prime = true;
        for (int d = 2; d * d <= p; d++) if (p % d == 0) { prime = false; break; }
        if (!prime) continue;
        int first = (lo + p - 1) / p * p;
        if (first < p * p) first = p * p;
        for (int m = first; m < hi; m += p) seg[m - lo] = 0;
    }
    int n = 0;
    for (int i = 0; i < hi - lo; i++) if (seg[i] && lo + i >= 2) n++;
    return n;
}

int main(int argc, char** argv) {
    int chunk = LIMIT / WORKERS;
    if (argc == 3 && strcmp(argv[1], "worker") == 0) {
        int k = atoi(argv[2]);
        return count_primes(k * chunk, (k + 1) * chunk);
    }
    uint start = cycles();
    int pids[4];
    char ids[4][2];
    char* args[4];
    bool ok = true;
    for (int k = 0; k < WORKERS; k++) {
        ids[k][0] = (char)('0' + k);
        ids[k][1] = 0;
        args[0] = "bench_parallel";
        args[1] = "worker";
        args[2] = ids[k];
        args[3] = null;
        pids[k] = spawn("bench_parallel", args);
        if (pids[k] < 0) ok = false;
    }
    int total = 0;
    for (int k = 0; k < WORKERS; k++) {
        int status = 0;
        if (pids[k] > 0 && wait(pids[k], &status, 0) == pids[k]) total += status;
        else ok = false;
    }
    uint elapsed = cycles() - start;
    if (total != 9592) ok = false;
    printf("bench parallel: %s %8u cycles (%d processes, %d primes)\n", ok ? "ok    " : "FAILED", elapsed, WORKERS, total);
    return ok ? 0 : 1;
}
