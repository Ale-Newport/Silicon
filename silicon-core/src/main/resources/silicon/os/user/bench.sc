// bench: runs every guest benchmark in turn and summarises. Each benchmark checks its own result
// and prints the cycles it took (read with rdcycle, so time spent in the kernel and in other
// processes while it ran is included).

int main(int argc, char** argv) {
    const char* names[8];
    names[0] = "bench_arith";
    names[1] = "bench_sort";
    names[2] = "bench_matmul";
    names[3] = "bench_recurse";
    names[4] = "bench_compress";
    names[5] = "bench_image";
    names[6] = "bench_graph";
    names[7] = "bench_parallel";
    int passed = 0, failed = 0;
    uint start = cycles();
    for (int i = 0; i < 8; i++) {
        int pid = spawn(names[i], null);
        int status = -1;
        if (pid < 0) printf("bench: cannot run %s: %s\n", names[i], strerror(pid));
        else wait(pid, &status, 0);
        if (status == 0) passed++;
        else failed++;
    }
    printf("bench: %d passed, %d failed, %u cycles in total\n", passed, failed, cycles() - start);
    return failed;
}
