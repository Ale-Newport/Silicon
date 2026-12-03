# RV64-only instructions and RV64 behaviour of shared ones, checked against llvm-mc.
	.text
	addiw a0, a1, -2048
	slliw a0, a1, 31
	srliw a0, a1, 0
	sraiw a0, a1, 7
	addw a0, a1, a2
	subw a0, a1, a2
	sllw a0, a1, a2
	srlw a0, a1, a2
	sraw a0, a1, a2
	slli a0, a1, 63
	srli a0, a1, 32
	srai a0, a1, 45
	ld a0, -8(sp)
	lwu a0, 4(sp)
	sd ra, 2040(sp)
	mulw a0, a1, a2
	divw a0, a1, a2
	divuw a0, a1, a2
	remw a0, a1, a2
	remuw a0, a1, a2
	lr.d a0, (a1)
	lr.d.aqrl a0, (a1)
	sc.d a0, a2, (a1)
	sc.d.aq a0, a2, (a1)
	amoswap.d a0, a1, (a2)
	amoadd.d a0, a1, (a2)
	amoxor.d a0, a1, (a2)
	amoand.d a0, a1, (a2)
	amoor.d.rl a0, a1, (a2)
	amomin.d a0, a1, (a2)
	amomax.d a0, a1, (a2)
	amominu.d a0, a1, (a2)
	amomaxu.d.aqrl a0, a1, (a2)
	amoadd.w a0, a1, (a2)
	negw a0, a1
	sext.w a0, a1
	li a0, 0x80000000
	li a0, 0xffffffff
	li a0, -0x80000000
	li a0, 0x7ffff800
	li t3, -8 >> 1
	li t4, 1 << 63 >> 3
	li t5, (1 << 63 << 1) - 1
	csrr a0, satp
	call far
	la a0, data
	ld a1, data
	sd a1, data + 8, t0
	.data
data:	.dword 1, -1, data
	.quad far + 16
	.word 5
