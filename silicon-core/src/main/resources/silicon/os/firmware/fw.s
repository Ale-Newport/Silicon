# SiliconOS firmware entry (M-mode). Loaded by the host at 0x8000_0000.
# Boot: zero .bss, set up the boot stack and the M-mode trap vector, let fw_main (fw.sc) probe RAM
# and load the kernel from the SFS disk, then delegate traps and drop to S-mode at the kernel.

	.section .text.init
	.globl _start
_start:
	la t0, __bss_start
	la t1, _end
1:	bgeu t0, t1, 2f
	sb zero, 0(t0)
	addi t0, t0, 1
	j 1b
2:	la sp, fw_boot_stack_top
	la t0, fw_trap_stack_top
	csrw mscratch, t0
	la t0, fw_trap
	csrw mtvec, t0
	call fw_main
	# Exceptions 0-8, 12, 13, 15 (everything an S/U program can cause except ecall from S)
	# and the supervisor interrupts go straight to the kernel.
	li t0, 0xB1FF
	csrw medeleg, t0
	li t0, 0x222
	csrw mideleg, t0
	li t0, 7
	csrw mcounteren, t0
	li t0, 0x1800
	csrc mstatus, t0
	li t0, 0x800
	csrs mstatus, t0
	li t0, 0x80100000
	csrw mepc, t0
	la t0, fw_ram_size
	lw a1, 0(t0)
	li a0, 0
	mret

# M-mode trap entry: switch to the trap stack, save the caller-saved registers and let
# fw_handle(regs) decide. regs[4] (a0) and regs[5] (a1) carry SBI results back.
	.balign 4
fw_trap:
	csrrw sp, mscratch, sp
	addi sp, sp, -64
	sw ra, 0(sp)
	sw t0, 4(sp)
	sw t1, 8(sp)
	sw t2, 12(sp)
	sw a0, 16(sp)
	sw a1, 20(sp)
	sw a2, 24(sp)
	sw a3, 28(sp)
	sw a4, 32(sp)
	sw a5, 36(sp)
	sw a6, 40(sp)
	sw a7, 44(sp)
	sw t3, 48(sp)
	sw t4, 52(sp)
	sw t5, 56(sp)
	sw t6, 60(sp)
	mv a0, sp
	call fw_handle
	lw ra, 0(sp)
	lw t0, 4(sp)
	lw t1, 8(sp)
	lw t2, 12(sp)
	lw a0, 16(sp)
	lw a1, 20(sp)
	lw a2, 24(sp)
	lw a3, 28(sp)
	lw a4, 32(sp)
	lw a5, 36(sp)
	lw a6, 40(sp)
	lw a7, 44(sp)
	lw t3, 48(sp)
	lw t4, 52(sp)
	lw t5, 56(sp)
	lw t6, 60(sp)
	addi sp, sp, 64
	csrrw sp, mscratch, sp
	mret

	.bss
	.balign 16
fw_boot_stack:
	.space 4096
fw_boot_stack_top:
	.space 2048
fw_trap_stack_top:
