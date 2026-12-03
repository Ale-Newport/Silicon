; Nibble-4: multiply x * y by shift-and-add (4-bit result in cell p).
        .equ x, 0
        .equ y, 1
        .equ p, 2

        LDI 0
        ST p
loop:   LD y
        JZ done         ; no multiplier bits left
        SHR             ; C = lowest bit of y
        ST y
        JC addx
        JMP shift
addx:   LD p
        ADD x
        ST p            ; p += x
shift:  LD x
        SHL
        ST x            ; x <<= 1
        JMP loop
done:   HLT

        .org 0xF0
        .byte 3, 5      ; x, y
