; Byte-8: sum of an array (8-bit, wraps on overflow) using register-indirect loads.
        .equ COUNT, 5

        LD r0, #0           ; sum
        LD r1, #array       ; pointer
        LD r2, #COUNT       ; elements left
loop:   LD r3, [r1]
        ADD r0, r3
        INC r1
        DEC r2
        JNZ loop
        ST [result], r0
        HLT

array:  .byte 10, 20, 30, 40, 50
result: .byte 0
