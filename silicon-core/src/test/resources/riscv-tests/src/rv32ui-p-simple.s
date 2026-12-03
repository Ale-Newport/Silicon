# 1 "third_party/riscv-tests/isa/rv32ui/simple.S"
# 1 "<built-in>" 1
# 1 "<built-in>" 3
# 395 "<built-in>" 3
# 1 "<command line>" 1
# 1 "<built-in>" 2
# 1 "third_party/riscv-tests/isa/rv32ui/simple.S" 2
 # See LICENSE for license details.

# 1 "third_party/riscv-tests/env/p/riscv_test.h" 1





# 1 "third_party/riscv-tests/env/p/../encoding.h" 1
# 7 "third_party/riscv-tests/env/p/riscv_test.h" 2
# 4 "third_party/riscv-tests/isa/rv32ui/simple.S" 2



# 1 "third_party/riscv-tests/isa/rv32ui/../rv64ui/simple.S" 1
 # See LICENSE for license details.

 #*****************************************************************************
 # simple.S
 #-----------------------------------------------------------------------------

 # This is the most basic self checking test. If your simulator does not
 # pass thiss then there is little chance that it will pass any of the
 # more complicated self checking tests.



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
# 14 "third_party/riscv-tests/isa/rv32ui/../rv64ui/simple.S" 2

.macro init; .endm
.section .text.init; .align 6; .weak stvec_handler; .weak mtvec_handler; .globl _start; _start: j reset_vector; .align 2; trap_vector: csrr t5, mcause; li t6, 0x8; beq t5, t6, write_tohost; li t6, 0x9; beq t5, t6, write_tohost; li t6, 0xb; beq t5, t6, write_tohost; la t5, mtvec_handler; beqz t5, 1f; jr t5; 1: csrr t5, mcause; bgez t5, handle_exception; j other_exception; handle_exception: other_exception: 1: ori gp, gp, 1337; write_tohost: sw gp, tohost, t5; sw zero, tohost + 4, t5; j write_tohost; reset_vector: li x1, 0; li x2, 0; li x3, 0; li x4, 0; li x5, 0; li x6, 0; li x7, 0; li x8, 0; li x9, 0; li x10, 0; li x11, 0; li x12, 0; li x13, 0; li x14, 0; li x15, 0; li x16, 0; li x17, 0; li x18, 0; li x19, 0; li x20, 0; li x21, 0; li x22, 0; li x23, 0; li x24, 0; li x25, 0; li x26, 0; li x27, 0; li x28, 0; li x29, 0; li x30, 0; li x31, 0;; csrr a0, mhartid; 1: bnez a0, 1b; la t0, 1f; csrw mtvec, t0; csrwi 0x744, 0x00000008; .align 2; 1:; la t0, 1f; csrw mtvec, t0; csrwi satp, 0; .align 2; 1:; la t0, 1f; csrw mtvec, t0; li t0, (1 << (31 + (32 / 64) * (53 - 31))) - 1; csrw pmpaddr0, t0; li t0, 0x18 | 0x01 | 0x02 | 0x04; csrw pmpcfg0, t0; .align 2; 1:; csrwi mie, 0; la t0, 1f; csrw mtvec, t0; csrwi medeleg, 0; csrwi mideleg, 0; .align 2; 1:; li gp, 0; la t0, trap_vector; csrw mtvec, t0; li a0, 1; slli a0, a0, 31; bltz a0, 1f; fence; li gp, 1; li a7, 93; li a0, 0; ecall; 1:; la t0, stvec_handler; beqz t0, 1f; csrw stvec, t0; li t0, (1 << 0xd) | (1 << 0xf) | (1 << 0xc) | (1 << 0x0) | (1 << 0x8) | (1 << 0x3); csrw medeleg, t0; 1: csrwi mstatus, 0; init; ; ; la t0, 1f; csrw mepc, t0; csrr a0, mhartid; mret; .section .text; 1:

fence; li gp, 1; li a7, 93; li a0, 0; ecall

unimp

  .data
 .pushsection .tohost,"aw",@progbits; .align 6; .global tohost; tohost: .dword 0; .size tohost, 8; .align 6; .global fromhost; fromhost: .dword 0; .size fromhost, 8; .popsection; .align 4; .global begin_signature; begin_signature:



.align 4; .global end_signature; end_signature:
# 8 "third_party/riscv-tests/isa/rv32ui/simple.S" 2

