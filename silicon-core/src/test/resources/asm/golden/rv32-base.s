# Every RV32 instruction form, pseudo-instruction and directive the assembler supports, with
# numeric branch offsets so no relocations are involved. Assembled by tools/asm-golden/gen.sh.
	.text
start:
	# RV32I register-register
	add a0, a1, a2
	sub t0, t1, t2
	sll s0, s1, s2
	slt x3, x4, x5
	sltu x31, x30, x29
	xor zero, ra, sp
	srl gp, tp, fp
	sra a7, a6, a5
	or s11, s10, s9
	and t6, t5, t4
	# register-immediate
	addi a0, a1, -2048
	addi a0, a1, 2047
	slti a2, a3, -1
	sltiu a4, a5, 0x7ff
	xori s2, s3, 0b101
	ori s4, s5, 017
	andi s6, s7, 'A'
	slli a0, a0, 31
	srli a1, a1, 1
	srai a2, a2, 17
	lui a0, 0xfffff
	lui a1, 0
	auipc a2, 0x12345
	auipc ra, 1048575
	# loads and stores
	lb a0, -1(a1)
	lh a0, 2047(sp)
	lw a0, -2048(s0)
	lbu a0, 0(a1)
	lhu a0, (a1)
	sb a0, 1(a1)
	sh zero, -2(sp)
	sw ra, 12(sp)
	# control transfer with numeric offsets
	beq a0, a1, 16
	bne a0, zero, -4096
	blt a2, a3, 4094
	bge a2, a3, -2
	bltu s0, s1, 0
	bgeu s0, s1, 8
	jal ra, 1048574
	jal zero, -1048576
	jal 2048
	jalr ra, 0(a0)
	jalr t0, -1(t1)
	jalr t0, t1, 12
	jalr a0
	jalr a1, a2
	jr t0
	jr 8(t0)
	ret
	# M extension
	mul a0, a1, a2
	mulh a0, a1, a2
	mulhsu a0, a1, a2
	mulhu a0, a1, a2
	div a0, a1, a2
	divu a0, a1, a2
	rem a0, a1, a2
	remu a0, a1, a2
	# A extension
	lr.w a0, (a1)
	lr.w.aq a0, (a1)
	lr.w.aqrl t0, (t1)
	sc.w a0, a2, (a1)
	sc.w.rl a0, a2, 0(a1)
	amoswap.w a0, a1, (a2)
	amoadd.w a0, a1, (a2)
	amoxor.w.aq a0, a1, (a2)
	amoand.w.rl a0, a1, (a2)
	amoor.w.aqrl a0, a1, (a2)
	amomin.w a0, a1, (a2)
	amomax.w a0, a1, (a2)
	amominu.w a0, a1, (a2)
	amomaxu.w a0, a1, (a2)
	# Zicsr
	csrrw a0, mstatus, a1
	csrrs a0, mtvec, zero
	csrrc a0, 0x7c0, a2
	csrrwi a0, mscratch, 31
	csrrsi a0, sstatus, 1
	csrrci a0, 4095, 0
	csrr a0, mhartid
	csrw mepc, t0
	csrs mie, a0
	csrc mip, a1
	csrwi mstatus, 8
	csrsi mstatus, 2
	csrci sie, 3
	csrw mscratch, 5
	csrr a0, cycle
	csrr a0, cycleh
	csrr a0, instreth
	csrr t0, pmpaddr63
	csrr t0, pmpcfg15
	csrr t0, mhpmcounter31h
	csrr t1, satp
	csrr t1, mcause
	csrr t1, mtval
	csrr t1, misa
	rdcycle a0
	rdtime a1
	rdinstret a2
	rdcycleh a3
	rdtimeh a4
	rdinstreth a5
	# fences and system
	fence
	fence rw, w
	fence i, o
	fence iorw, r
	fence.tso
	fence.i
	ecall
	ebreak
	mret
	sret
	wfi
	sfence.vma
	sfence.vma a0
	sfence.vma a0, a1
	unimp
	# pseudo-instructions
	nop
	mv a0, a1
	not a0, a1
	neg a0, a1
	seqz a0, a1
	snez a0, a1
	sltz a0, a1
	sgtz a0, a1
	beqz a0, 8
	bnez a0, -8
	blez a0, 12
	bgez a0, 16
	bltz a0, 20
	bgtz a0, 24
	bgt a0, a1, 28
	ble a0, a1, 32
	bgtu a0, a1, 36
	bleu a0, a1, 40
	j -1024
	li a0, 0
	li a0, 2047
	li a0, -2048
	li a0, 2048
	li a0, 0x12345678
	li a0, 0x7fffffff
	li a0, 0x80000000
	li a0, 0xffffffff
	li a0, -1
	li a0, 0xfffff800
	li a0, 0x7ffff800
	li a0, 0x1000
	li a0, 0xf800
	li a0, 0xabcd0000
	# expressions and modifiers
	addi a0, a0, 1 + 2 << 3
	addi a0, a0, (1 + 2) << 3
	addi a0, a0, 7 - 2 - 1
	addi a0, a0, 2 * 3 + 4 | 1
	addi a0, a0, -(5 % 3) * ~0
	addi a0, a0, 100 / 7 ^ 3 & 6
	addi a0, a0, 64 >> 2 + 1
	lui a0, %hi(0x12345fff)
	addi a0, a0, %lo(0x12345fff)
	lw a1, %lo(0x800)(a0)
	sw a1, %lo(-1)(a0)
	.equ CONST, 40
	.set OTHER, CONST * 2 - 1
	addi a0, a0, CONST
	addi a0, a0, OTHER
	TWICE = OTHER * 2
	li a0, TWICE
	# local labels resolve inside the section
1:	addi a0, a0, 1
	bnez a0, 1b
	beq a0, a1, 1f
	j 1b
	jal fwd
	call fwd
	tail start
1:	la a0, start
	lla a1, fwd
	lw a2, msg
	sw a2, msg, t0
fwd:	auipc t0, %pcrel_hi(msg)
	lw t1, %pcrel_lo(fwd)(t0)
	sb t1, %pcrel_lo(fwd)(t0)
	addi t1, t0, %pcrel_lo(fwd)
.Lhi:	auipc a0, %pcrel_hi(start + 4)
	addi a0, a0, %pcrel_lo(.Lhi)
	.p2align 4
	nop
	.balign 8
	.align 3
	ret
	.byte 1
	.p2align 2
	ret
	.balign 16, 0xcc
msg:	.ascii "hi\n\t\"\\"
	.asciz "abc", "\x41\101"
	.string ""
	.byte 1, 255, -128, 'z'
	.half 0xffff, -32768
	.short 7
	.word 0xdeadbeef, -1, msg - start
	.long 3
	.dword 0x123456789abcdef0
	.quad -2
	.zero 3
	.space 2, 0x55
	.skip 1
	.fill 2, 4, 0x01020304
	.2byte 1
	.4byte 2
	.8byte 3
	.word . - msg
	.option norvc
	.option push
	.option rvc
	.option pop
	ret
