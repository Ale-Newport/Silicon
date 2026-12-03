; Byte-8: n! (mod 256) with a shift-and-add multiply subroutine called via CALL/RET.
start:  LD r0, #1           ; accumulator
        LD r1, [n]          ; counter
floop:  CMP r1, #0
        JZ fdone
        CALL mul            ; r0 = r0 * r1
        DEC r1
        JMP floop
fdone:  ST [result], r0
        HLT

; mul: r0 = r0 * r1 (low 8 bits). Clobbers r2, r3; preserves r1.
mul:    PUSH r1
        MOV r2, r1          ; multiplier
        LD r3, #0           ; product
mloop:  CMP r2, #0
        JZ mdone
        SHR r2              ; C = lowest multiplier bit
        JNC mskip
        ADD r3, r0
mskip:  SHL r0
        JMP mloop
mdone:  MOV r0, r3
        POP r1
        RET

n:      .byte 5
result: .byte 0
