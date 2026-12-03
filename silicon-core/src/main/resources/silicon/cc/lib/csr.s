# SiliconC runtime library: machine-mode CSR and hint helpers for RV32 (Zicsr).
# Assemble together with the compiler output; prototypes are in lib/csr.sc.
	.text

	.globl csr_read_mstatus
	.balign 4
csr_read_mstatus:
	csrr a0, mstatus
	ret

	.globl csr_write_mstatus
	.balign 4
csr_write_mstatus:
	csrw mstatus, a0
	ret

	.globl csr_read_misa
	.balign 4
csr_read_misa:
	csrr a0, misa
	ret

	.globl csr_read_mie
	.balign 4
csr_read_mie:
	csrr a0, mie
	ret

	.globl csr_write_mie
	.balign 4
csr_write_mie:
	csrw mie, a0
	ret

	.globl csr_read_mip
	.balign 4
csr_read_mip:
	csrr a0, mip
	ret

	.globl csr_write_mip
	.balign 4
csr_write_mip:
	csrw mip, a0
	ret

	.globl csr_read_mtvec
	.balign 4
csr_read_mtvec:
	csrr a0, mtvec
	ret

	.globl csr_write_mtvec
	.balign 4
csr_write_mtvec:
	csrw mtvec, a0
	ret

	.globl csr_read_mepc
	.balign 4
csr_read_mepc:
	csrr a0, mepc
	ret

	.globl csr_write_mepc
	.balign 4
csr_write_mepc:
	csrw mepc, a0
	ret

	.globl csr_read_mcause
	.balign 4
csr_read_mcause:
	csrr a0, mcause
	ret

	.globl csr_write_mcause
	.balign 4
csr_write_mcause:
	csrw mcause, a0
	ret

	.globl csr_read_mtval
	.balign 4
csr_read_mtval:
	csrr a0, mtval
	ret

	.globl csr_write_mtval
	.balign 4
csr_write_mtval:
	csrw mtval, a0
	ret

	.globl csr_read_mscratch
	.balign 4
csr_read_mscratch:
	csrr a0, mscratch
	ret

	.globl csr_write_mscratch
	.balign 4
csr_write_mscratch:
	csrw mscratch, a0
	ret

	.globl csr_set_mstatus
	.balign 4
csr_set_mstatus:
	csrs mstatus, a0
	ret

	.globl csr_clear_mstatus
	.balign 4
csr_clear_mstatus:
	csrc mstatus, a0
	ret

	.globl csr_set_mie
	.balign 4
csr_set_mie:
	csrs mie, a0
	ret

	.globl csr_clear_mie
	.balign 4
csr_clear_mie:
	csrc mie, a0
	ret

	.globl csr_set_mip
	.balign 4
csr_set_mip:
	csrs mip, a0
	ret

	.globl csr_clear_mip
	.balign 4
csr_clear_mip:
	csrc mip, a0
	ret

	.globl csr_read_cycle
	.balign 4
csr_read_cycle:
	csrr a0, cycle
	ret

	.globl csr_read_instret
	.balign 4
csr_read_instret:
	csrr a0, instret
	ret

	.globl cpu_wfi
	.balign 4
cpu_wfi:
	wfi
	ret

	.globl cpu_fence
	.balign 4
cpu_fence:
	fence
	ret
