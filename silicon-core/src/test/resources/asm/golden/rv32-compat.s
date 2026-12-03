# GNU-compatible forms used by riscv-tests: R-type mnemonics with an immediate operand, long
# conditional branches and zero data in .bss.
	.equ SHIFT, 3
	.text
start:
	or gp, gp, 1
	and a0, a1, -16
	xor a2, a3, 0x7ff
	add a4, a5, -2048
	slt t0, t1, 5
	sltu t2, t3, 1
	sll gp, gp, 1
	srl a0, a0, 31
	sra a1, a1, SHIFT
	add a0, a1, a2

	# The first branch reaches "mid" exactly once the second one is widened to 8 bytes, the
	# widening then pushes "mid" out of range too: two relaxation rounds.
	bne a2, a3, mid
	beq a0, a1, far
	.zero 4092 - 8
mid:	nop
	blt t0, t1, near
	bgeu t2, t3, far
	beqz a0, far
near:	nop
	.zero 4096
far:	nop
	bltu a0, a1, start
	bge a0, a1, near
	bnez s0, far

	.bss
	.align 3
zeros:	.dword 0
	.word 0, 0
	.half 0
	.byte 0
