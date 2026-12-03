; Byte-8: r0 = 6 x 7 by adding 6 seven times, then halt.
; Debug (F6) and Step (F10) to watch r0 grow and r1 count down in the CPU view.
        LD r0, #0       ; product
        LD r1, #7       ; additions left
        LD r2, #6       ; the number to add
loop:   ADD r0, r2
        DEC r1
        JNZ loop        ; repeat until r1 reaches zero
        HLT
