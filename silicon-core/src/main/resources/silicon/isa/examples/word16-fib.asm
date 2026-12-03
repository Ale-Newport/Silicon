; Word-16: the first N Fibonacci numbers as 16-bit words at 'table'.
; r0 is never written, so it holds 0 after reset.
        .equ N, 25

        LI r1, table        ; pointer
        LI r2, 0            ; a
        LI r3, 1            ; b
        LI r4, N            ; count
loop:   SW r2, 0(r1)
        ADD r5, r2, r3      ; t = a + b
        MOV r2, r3
        MOV r3, r5
        ADDI r1, r1, 2
        ADDI r4, r4, -1
        BNE r4, r0, loop
        HLT

        .org 0x100
table:  .space 2 * N
