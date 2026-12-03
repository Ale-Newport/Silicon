# 1 "third_party/riscv-tests/isa/rv64ua/lrsc.S"
# 1 "<built-in>" 1
# 1 "<built-in>" 3
# 397 "<built-in>" 3
# 1 "<command line>" 1
# 1 "<built-in>" 2
# 1 "third_party/riscv-tests/isa/rv64ua/lrsc.S" 2
 # See LICENSE for license details.

 #*****************************************************************************
 # lrsr.S
 #-----------------------------------------------------------------------------

 # Test LR/SC instructions.


# 1 "third_party/riscv-tests/env/p/riscv_test.h" 1





# 1 "third_party/riscv-tests/env/p/../encoding.h" 1
# 7 "third_party/riscv-tests/env/p/riscv_test.h" 2
# 11 "third_party/riscv-tests/isa/rv64ua/lrsc.S" 2
# 1 "third_party/riscv-tests/isa/macros/scalar/test_macros.h" 1






 #-----------------------------------------------------------------------
 # Helper macros
 #-----------------------------------------------------------------------
# 20 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 # We use a macro hack to simpify code generation for various numbers
 # of bubble cycles.
# 43 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 #-----------------------------------------------------------------------
 # RV64UI MACROS
 #-----------------------------------------------------------------------

 #-----------------------------------------------------------------------
 # Tests for instructions with immediate operand
 #-----------------------------------------------------------------------
# 67 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 # RV32 P-extension register-pair immediate-op tests.
 # rs1 pair = {x13, x12} (even base), rd pair = {x15, x14}.
 # Both halves of result are checked; on mismatch we jump to the same fail
 # label as TEST_CASE, so the reported testnum matches.
# 120 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 #-----------------------------------------------------------------------
 # Tests for an instruction with register operands
 #-----------------------------------------------------------------------







 # P-extension vxsat helpers.
 # vxsat is a sticky CSR (0x009): set to 1 whenever an instruction saturates,
 # never auto-cleared. To verify it deterministically per test we clear it
 # before the instruction and check the expected post-value after.
 # Using the literal CSR address keeps these macros toolchain-independent.
# 168 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 #-----------------------------------------------------------------------
 # Tests for an instruction with register-register operands
 #-----------------------------------------------------------------------
# 188 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 # RV32 P-extension register-pair register-register tests.
 # rs1 pair = {x13, x12} (even base), rd pair = {x15, x14}, rs2 = x11.
 # Both halves of result are checked; on mismatch we jump to the same fail
 # label as TEST_CASE, so the reported testnum matches.
# 285 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 #-----------------------------------------------------------------------
 # Test memory instructions
 #-----------------------------------------------------------------------
# 447 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 #-----------------------------------------------------------------------
 # Test jump instructions
 #-----------------------------------------------------------------------
# 476 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 #-----------------------------------------------------------------------
 # RV64UF MACROS
 #-----------------------------------------------------------------------

 #-----------------------------------------------------------------------
 # Tests floating-point instructions
 #-----------------------------------------------------------------------

 # 16-bit half precision (float16)





 # 32-bit single precision (float)





 # 64-bit double precision (double)
# 878 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 #-----------------------------------------------------------------------
 # Pass and fail code (assumes test num is in gp)
 #-----------------------------------------------------------------------
# 890 "third_party/riscv-tests/isa/macros/scalar/test_macros.h"
 #-----------------------------------------------------------------------
 # Test data section
 #-----------------------------------------------------------------------
# 12 "third_party/riscv-tests/isa/rv64ua/lrsc.S" 2

.macro init; .endm
.section .text.init; .align 6; .weak stvec_handler; .weak mtvec_handler; .globl _start; _start: j reset_vector; .align 2; trap_vector: csrr t5, mcause; li t6, 0x8; beq t5, t6, write_tohost; li t6, 0x9; beq t5, t6, write_tohost; li t6, 0xb; beq t5, t6, write_tohost; la t5, mtvec_handler; beqz t5, 1f; jr t5; 1: csrr t5, mcause; bgez t5, handle_exception; j other_exception; handle_exception: other_exception: 1: ori gp, gp, 1337; write_tohost: sw gp, tohost, t5; sw zero, tohost + 4, t5; j write_tohost; reset_vector: li x1, 0; li x2, 0; li x3, 0; li x4, 0; li x5, 0; li x6, 0; li x7, 0; li x8, 0; li x9, 0; li x10, 0; li x11, 0; li x12, 0; li x13, 0; li x14, 0; li x15, 0; li x16, 0; li x17, 0; li x18, 0; li x19, 0; li x20, 0; li x21, 0; li x22, 0; li x23, 0; li x24, 0; li x25, 0; li x26, 0; li x27, 0; li x28, 0; li x29, 0; li x30, 0; li x31, 0;; csrr a0, mhartid; 1: bnez a0, 1b; la t0, 1f; csrw mtvec, t0; csrwi 0x744, 0x00000008; .align 2; 1:; la t0, 1f; csrw mtvec, t0; csrwi satp, 0; .align 2; 1:; la t0, 1f; csrw mtvec, t0; li t0, (1 << (31 + (64 / 64) * (53 - 31))) - 1; csrw pmpaddr0, t0; li t0, 0x18 | 0x01 | 0x02 | 0x04; csrw pmpcfg0, t0; .align 2; 1:; csrwi mie, 0; la t0, 1f; csrw mtvec, t0; csrwi medeleg, 0; csrwi mideleg, 0; .align 2; 1:; li gp, 0; la t0, trap_vector; csrw mtvec, t0; li a0, 1; slli a0, a0, 31; bgez a0, 1f; fence; li gp, 1; li a7, 93; li a0, 0; ecall; 1:; la t0, stvec_handler; beqz t0, 1f; csrw stvec, t0; li t0, (1 << 0xd) | (1 << 0xf) | (1 << 0xc) | (1 << 0x0) | (1 << 0x8) | (1 << 0x3); csrw medeleg, t0; 1: csrwi mstatus, 0; init; ; ; la t0, 1f; csrw mepc, t0; csrr a0, mhartid; mret; .section .text; 1:

 # get a unique core id
la a0, coreid
li a1, 1
amoadd.w.aqrl a2, a1, (a0)

 # for now, only run this on core 0
1:li a3, 1
bgeu a2, a3, 1b

1: lw a1, (a0)
bltu a1, a3, 1b

 # make sure that sc without a reservation fails.
test_2: li gp, 2; la a0, foo; li a5, 0xdeadbeef; sc.w a4, a5, (a0);; li x7, ((1) & ((1 << (64 - 1) << 1) - 1)); bne a4, x7, fail;





 # make sure the failing sc did not commit into memory
test_3: li gp, 3; lw a4, foo;; li x7, ((0) & ((1 << (64 - 1) << 1) - 1)); bne a4, x7, fail;




 # Disable test case 4 for now. It assumes a <1K reservation granule, when
 # in reality any size granule is valid. After discussion in issue #315,
 # decided to simply disable the test for now.
 # (See https:

## make sure that sc with the wrong reservation fails.
## TODO is this actually mandatory behavior?
 #test_4: li gp, 4; # la a0, foo; # la a1, fooTest3; # lr.w a1, (a1); # sc.w a4, a1, (a0); #; li x7, ((1) & ((1 << (64 - 1) << 1) - 1)); bne a4, x7, fail;
# 57 "third_party/riscv-tests/isa/rv64ua/lrsc.S"
 # have each core add its coreid+1 to foo 1024 times
la a0, foo
li a1, 1<<10
addi a2, a2, 1
1: lr.w a4, (a0)
add a4, a4, a2
sc.w a4, a4, (a0)
bnez a4, 1b
addi a1, a1, -1
bnez a1, 1b

 # wait for all cores to finish
la a0, barrier
li a1, 1
amoadd.w x0, a1, (a0)
1: lw a1, (a0)
blt a1, a3, 1b
fence

 # expected result is 512*ncores*(ncores+1)
test_5: li gp, 5; lw a0, foo; slli a1, a3, 10 -1; 1:sub a0, a0, a1; addi a3, a3, -1; bgez a3, 1b; li x7, ((0) & ((1 << (64 - 1) << 1) - 1)); bne a0, x7, fail;







 # make sure that sc-after-successful-sc fails.
test_6: li gp, 6; la a0, foo; 1:lr.w a1, (a0); sc.w a1, x0, (a0); bnez a1, 1b; sc.w a1, x0, (a0); sc.w a2, x0, (a0); add a1, a1, a2; li x7, ((2) & ((1 << (64 - 1) << 1) - 1)); bne a1, x7, fail;
# 97 "third_party/riscv-tests/isa/rv64ua/lrsc.S"
bne x0, gp, pass; fail: fence; 1: beqz gp, 1b; sll gp, gp, 1; or gp, gp, 1; li a7, 93; addi a0, gp, 0; ecall; pass: fence; li gp, 1; li a7, 93; li a0, 0; ecall

unimp

  .data
 .pushsection .tohost,"aw",@progbits; .align 6; .global tohost; tohost: .dword 0; .size tohost, 8; .align 6; .global fromhost; fromhost: .dword 0; .size fromhost, 8; .popsection; .align 4; .global begin_signature; begin_signature:



coreid: .word 0
barrier: .word 0
foo: .word 0
.skip 1024
fooTest3: .word 0
.align 4; .global end_signature; end_signature:
