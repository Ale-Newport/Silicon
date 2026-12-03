# Linker fixture: code with alignment padding inside a section. Assembled both by clang (with
# relaxation, so the padding is marked by R_RISCV_ALIGN and the distances below become
# relocations) and by the Silicon assembler (exact padding); both must link to the same image.
	.text
	.globl aligned_fn
aligned_fn:
	li a0, 39
	mv t2, ra
	j 1f
	.p2align 5
1:	addi a0, a0, 1
	beqz a0, 2f
	.p2align 4
	addi a0, a0, 1
	call bump
2:	jr t2
	.p2align 3
.Lend:
bump:	addi a0, a0, 1
	ret

	.section .rodata
	.p2align 2
	.globl aligned_span
aligned_span:
	.word .Lend - 1b
