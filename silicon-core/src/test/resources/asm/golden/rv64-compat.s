# GNU-compatible R-type mnemonics with an immediate operand on RV64 (including the W forms) and a
# long conditional branch.
	.text
start:
	or gp, gp, 1
	sll a0, a0, 63
	srl a1, a1, 40
	sra a2, a2, 33
	addw a0, a1, -1
	sllw a2, a3, 31
	srlw a4, a5, 1
	sraw a6, a7, 2
	addw a0, a1, a2
	beq a0, a1, far
	.zero 8192
far:	bne a0, zero, start

	.bss
	.align 3
	.dword 0, 0
