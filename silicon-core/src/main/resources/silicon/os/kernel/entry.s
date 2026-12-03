# SiliconOS kernel: entry point, trap entry/exit and small CSR helpers (S-mode, RV32).
#
# The kernel runs with interrupts disabled (sstatus.SIE = 0) and on one kernel stack. Every trap
# from user mode saves the user registers into the trap frame of the current process (sscratch
# points to it; the frame is the start of struct proc), calls trap_handler(frame) on the kernel
# stack and resumes whichever process trap_handler returns.

	.section .text.init
	.globl _start
_start:
	la t0, __bss_start
	la t1, _end
1:	bgeu t0, t1, 2f
	sb zero, 0(t0)
	addi t0, t0, 1
	j 1b
2:	la sp, kstack_top
	la a2, _end
	call kmain
3:	j 3b

	.text
	.globl trap_entry
	.balign 4
trap_entry:
	csrrw t6, sscratch, t6
	sw x1, 4(t6)
	sw x2, 8(t6)
	sw x3, 12(t6)
	sw x4, 16(t6)
	sw x5, 20(t6)
	sw x6, 24(t6)
	sw x7, 28(t6)
	sw x8, 32(t6)
	sw x9, 36(t6)
	sw x10, 40(t6)
	sw x11, 44(t6)
	sw x12, 48(t6)
	sw x13, 52(t6)
	sw x14, 56(t6)
	sw x15, 60(t6)
	sw x16, 64(t6)
	sw x17, 68(t6)
	sw x18, 72(t6)
	sw x19, 76(t6)
	sw x20, 80(t6)
	sw x21, 84(t6)
	sw x22, 88(t6)
	sw x23, 92(t6)
	sw x24, 96(t6)
	sw x25, 100(t6)
	sw x26, 104(t6)
	sw x27, 108(t6)
	sw x28, 112(t6)
	sw x29, 116(t6)
	sw x30, 120(t6)
	csrr t5, sscratch
	sw t5, 124(t6)
	csrr t5, sepc
	sw t5, 128(t6)
	csrw sscratch, t6
	la sp, kstack_top
	mv a0, t6
	call trap_handler
	# fall through: resume the frame returned in a0

# trap_return(frame): enter user mode with the registers saved in frame. Never returns.
	.globl trap_return
trap_return:
	csrw sscratch, a0
	lw t5, 128(a0)
	csrw sepc, t5
	li t5, 0x100
	csrc sstatus, t5
	li t5, 0x20
	csrs sstatus, t5
	mv t6, a0
	lw x1, 4(t6)
	lw x2, 8(t6)
	lw x3, 12(t6)
	lw x4, 16(t6)
	lw x5, 20(t6)
	lw x6, 24(t6)
	lw x7, 28(t6)
	lw x8, 32(t6)
	lw x9, 36(t6)
	lw x10, 40(t6)
	lw x11, 44(t6)
	lw x12, 48(t6)
	lw x13, 52(t6)
	lw x14, 56(t6)
	lw x15, 60(t6)
	lw x16, 64(t6)
	lw x17, 68(t6)
	lw x18, 72(t6)
	lw x19, 76(t6)
	lw x20, 80(t6)
	lw x21, 84(t6)
	lw x22, 88(t6)
	lw x23, 92(t6)
	lw x24, 96(t6)
	lw x25, 100(t6)
	lw x26, 104(t6)
	lw x27, 108(t6)
	lw x28, 112(t6)
	lw x29, 116(t6)
	lw x30, 120(t6)
	lw x31, 124(t6)
	sret

# sbi_call(fn, a0, a1): ecall into the firmware; returns its a0.
	.globl sbi_call
sbi_call:
	mv a7, a0
	mv a0, a1
	mv a1, a2
	ecall
	ret

	.globl read_sstatus
read_sstatus:
	csrr a0, sstatus
	ret
	.globl read_scause
read_scause:
	csrr a0, scause
	ret
	.globl read_sepc
read_sepc:
	csrr a0, sepc
	ret
	.globl read_stval
read_stval:
	csrr a0, stval
	ret
	.globl read_sip
read_sip:
	csrr a0, sip
	ret
	.globl write_sie
write_sie:
	csrw sie, a0
	ret
	.globl write_stvec
write_stvec:
	csrw stvec, a0
	ret
	.globl write_scounteren
write_scounteren:
	csrw scounteren, a0
	ret
# write_satp(value): switch address space and flush the TLB.
	.globl write_satp
write_satp:
	csrw satp, a0
	sfence.vma zero, zero
	ret
	.globl sfence_vma
sfence_vma:
	sfence.vma zero, zero
	ret
	.globl cpu_idle
cpu_idle:
	wfi
	ret
# read_time64(uint* out): out[0] = low word, out[1] = high word of the time CSR (tear-free).
	.globl read_time64
read_time64:
	rdtimeh t1
	rdtime t0
	rdtimeh t2
	bne t1, t2, read_time64
	sw t0, 0(a0)
	sw t1, 4(a0)
	ret
	.globl read_time
read_time:
	rdtime a0
	ret

	.bss
	.balign 16
kstack:
	.space 16384
kstack_top:
