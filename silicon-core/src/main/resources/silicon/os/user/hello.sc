// hello: greets and lists its arguments.
int main(int argc, char** argv) {
    printf("Hello from SiliconOS user space! (pid %d)\n", getpid());
    for (int i = 1; i < argc; i++) printf("argv[%d] = %s\n", i, argv[i]);
    return 0;
}
