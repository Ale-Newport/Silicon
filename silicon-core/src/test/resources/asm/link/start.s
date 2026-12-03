# Linker fixture: entry point, assembled by the Silicon assembler. Sets up a stack, calls main
# and stops with ebreak (a0 holds main's result).
	.section .text.init, "ax", @progbits
	.globl _start
_start:
	la sp, stack_top
	call main
	ebreak

	.bss
	.p2align 4
stack:	.zero 4096
stack_top:
