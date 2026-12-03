// SiliconC runtime library: prototypes for the helpers in lib/csr.s (assembly).

extern uint csr_read_mstatus(void);
extern void csr_write_mstatus(uint value);
extern uint csr_read_misa(void);
extern uint csr_read_mie(void);
extern void csr_write_mie(uint value);
extern uint csr_read_mip(void);
extern void csr_write_mip(uint value);
extern uint csr_read_mtvec(void);
extern void csr_write_mtvec(uint value);
extern uint csr_read_mepc(void);
extern void csr_write_mepc(uint value);
extern uint csr_read_mcause(void);
extern void csr_write_mcause(uint value);
extern uint csr_read_mtval(void);
extern void csr_write_mtval(uint value);
extern uint csr_read_mscratch(void);
extern void csr_write_mscratch(uint value);
extern void csr_set_mstatus(uint bits);
extern void csr_clear_mstatus(uint bits);
extern void csr_set_mie(uint bits);
extern void csr_clear_mie(uint bits);
extern void csr_set_mip(uint bits);
extern void csr_clear_mip(uint bits);
extern uint csr_read_cycle(void);
extern uint csr_read_instret(void);
extern void cpu_wfi(void);
extern void cpu_fence(void);
