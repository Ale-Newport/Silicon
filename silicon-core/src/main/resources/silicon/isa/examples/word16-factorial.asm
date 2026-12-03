; Word-16: recursive factorial with CALL/RET and the stack (8! = 40320 fits in 16 bits).
start:  LI r2, n
        LW r1, 0(r2)
        CALL fact
        LI r2, result
        SW r1, 0(r2)
        HLT

; fact: r1 = r1!   (clobbers r2, r3)
fact:   LI r3, 2
        BLTU r1, r3, base   ; n < 2: return 1
        PUSH r1
        ADDI r1, r1, -1
        CALL fact           ; r1 = (n - 1)!
        POP r2
        MUL r1, r1, r2
        RET
base:   LI r1, 1
        RET

n:      .word 8
result: .word 0
