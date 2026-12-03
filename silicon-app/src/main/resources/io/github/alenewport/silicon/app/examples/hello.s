# Hello, RISC-V: print a string one byte at a time.
# The runtime calls main and exits with the value left in a0.
        .text
        .globl main
main:
        addi sp, sp, -16
        sw ra, 12(sp)           # putchar is a call, so save our return address
        sw s0, 8(sp)
        la s0, message          # s0 walks along the string
next:
        lbu a0, 0(s0)           # load one byte (unsigned)
        beqz a0, done           # the string ends with a zero byte
        call putchar
        addi s0, s0, 1
        j next
done:
        lw s0, 8(sp)
        lw ra, 12(sp)
        addi sp, sp, 16
        li a0, 0                # exit code 0
        ret

        .data
message:
        .string "Hello, RISC-V! Try Debug (F6) and Step (F10).\n"
