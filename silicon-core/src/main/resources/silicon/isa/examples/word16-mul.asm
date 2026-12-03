; Word-16: multiply x * y by shift-and-add (low 16 bits) without the MUL instruction.
        LI r6, args
        LW r1, 0(r6)        ; x
        LW r2, 2(r6)        ; y
        LI r3, 0            ; product
        LI r5, 1
loop:   BEQ r2, r0, done
        AND r4, r2, r5      ; lowest bit of y
        BEQ r4, r0, skip
        ADD r3, r3, r1
skip:   ADD r1, r1, r1      ; x <<= 1
        SHR r2, r2, r5      ; y >>= 1
        JMP loop
done:   SW r3, 4(r6)
        HLT

args:   .word 1234, 56, 0   ; x, y, product
