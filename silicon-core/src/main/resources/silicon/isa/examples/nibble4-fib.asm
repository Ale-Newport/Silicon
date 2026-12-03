; Nibble-4: Fibonacci. Leaves F(N) in data cell 'result' (F(7) = 13 fits in 4 bits).
; Data cells are numbered 0..15 and live at addresses 0xF0..0xFF.
        .equ a, 0
        .equ b, 1
        .equ t, 2
        .equ n, 3
        .equ result, 4

start:  LDI 0
        ST a            ; a = F(0)
        LDI 1
        ST b            ; b = F(1)
loop:   LD n
        JZ done         ; while (n != 0)
        ADDI 15         ; n - 1 (15 is -1 in 4 bits)
        ST n
        LD a
        ADD b
        ST t            ; t = a + b
        LD b
        ST a            ; a = b
        LD t
        ST b            ; b = t
        JMP loop
done:   LD a
        ST result
        HLT

        .org 0xF0 + n
        .byte 7         ; N
