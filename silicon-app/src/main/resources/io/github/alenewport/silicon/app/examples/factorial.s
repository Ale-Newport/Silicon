# Recursive factorial: fact(n) = n * fact(n - 1), fact(0) = 1.
# Each call pushes a 16-byte frame; watch sp move in the CPU view while stepping.
        .text
        .globl main
main:
        addi sp, sp, -16
        sw ra, 12(sp)
        li a0, 7
        call fact               # a0 = 7! = 5040
        lw ra, 12(sp)
        addi sp, sp, 16
        ret                     # exit code 5040

fact:
        bnez a0, recurse
        li a0, 1                # fact(0) = 1
        ret
recurse:
        addi sp, sp, -16
        sw ra, 12(sp)
        sw a0, 8(sp)            # keep n across the call
        addi a0, a0, -1
        call fact               # a0 = fact(n - 1)
        lw t0, 8(sp)
        mul a0, a0, t0          # n * fact(n - 1)
        lw ra, 12(sp)
        addi sp, sp, 16
        ret
