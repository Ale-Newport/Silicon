# Symbol references that need relocations (external, global or other-section symbols), checked
# against llvm-mc including the relocation types, offsets and addends.
	.text
	.globl entry
	.type entry, @function
entry:
	call ext
	call local
	call entry
	tail ext
	jal ext
	j entry
	la a0, buf
	lla a1, buf + 12
	la a2, ext
	lw a3, buf
	sh a3, ext, t1
	lui a4, %hi(buf)
	addi a4, a4, %lo(buf)
	lw a5, %lo(buf + 4)(a4)
	sw a5, %lo(ext - 4)(a4)
	lui a6, %hi(ext + 0x800)
.Lpc:	auipc a7, %pcrel_hi(buf)
	addi a7, a7, %pcrel_lo(.Lpc)
	sw a7, %pcrel_lo(.Lpc)(a7)
local:	ret
	.size entry, . - entry

	.section .rodata
table:	.word entry, local, buf + 4, ext - 2
	.word local - entry, buf - entry, ext - local
	.half buf - entry
	.byte table - entry
	.dword entry

	.data
	.globl buf
	.type buf, @object
buf:	.zero 16
	.size buf, 16
	.weak wk
wk:	.word 0
	.word wk

	.bss
	.globl zeros
zeros:	.zero 64
	.p2align 3
tail_bss: .skip 8
