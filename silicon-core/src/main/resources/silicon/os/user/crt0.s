# SiliconOS user runtime start-up and system call stub (U-mode, RV32).
# The kernel enters _start with sp at the top of the stack, a0 = argc, a1 = argv. .bss is zero
# because every page the kernel maps is zeroed.

	.section .text.init
	.globl _start
_start:
	call main
	call exit
1:	j 1b

	.text
# syscall(n, a, b, c): number in a7, arguments in a0..a2, result in a0.
	.globl syscall
syscall:
	mv a7, a0
	mv a0, a1
	mv a1, a2
	mv a2, a3
	ecall
	ret

# cycles(): low word of the cycle counter.
	.globl cycles
cycles:
	rdcycle a0
	ret

# Start the writable data on a fresh page, so code and constants stay read-only.
	.data
	.balign 4096
