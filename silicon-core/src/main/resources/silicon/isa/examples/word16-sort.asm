; Word-16: insertion sort of N signed 16-bit words, ascending.
        .equ N, 10

        LI r1, array        ; base address
        LI r2, 1            ; i
        LI r7, N
outer:  BGE r2, r7, done    ; for (i = 1; i < N; i++)
        ADD r3, r2, r2      ; byte offset of a[i]
        ADD r3, r3, r1      ; p = &a[i]
        LW r4, 0(r3)        ; key = a[i]
inner:  BEQ r3, r1, place   ; reached a[0]
        LW r5, -2(r3)       ; a[j-1]
        BGE r4, r5, place   ; a[j-1] <= key: stop
        SW r5, 0(r3)        ; shift a[j-1] up
        ADDI r3, r3, -2
        JMP inner
place:  SW r4, 0(r3)
        ADDI r2, r2, 1
        JMP outer
done:   HLT

array:  .word 5, -3, 200, 0, -32768, 17, 17, 1, 32767, -1
