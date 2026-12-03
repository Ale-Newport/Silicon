; Byte-8: bubble sort of N unsigned bytes, ascending, using indexed addressing.
        .equ N, 8

        LD r0, #N - 1
        ST [passes], r0
outer:  LD r1, #data        ; pointer to the pair being compared
        LD r2, #N - 1       ; comparisons in this pass
inner:  LD r0, [r1]
        LD r3, [r1 + 1]
        CMP r3, r0          ; C = 1 when r3 < r0 (borrow)
        JNC noswap
        ST [r1], r3
        ST [r1 + 1], r0
noswap: INC r1
        DEC r2
        JNZ inner
        LD r0, [passes]
        DEC r0
        ST [passes], r0
        JNZ outer
        HLT

passes: .byte 0
data:   .byte 5, 3, 200, 0, 17, 17, 1, 99
