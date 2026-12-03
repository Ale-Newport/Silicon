// Register file: four 8-bit registers, one write port and two combinational read ports.
// Register 0 always reads as zero (writes to it are ignored).
module register_file(input clk, input we, input [1:0] waddr, input [7:0] wdata,
                     input [1:0] raddr_a, input [1:0] raddr_b,
                     output reg [7:0] rdata_a, output reg [7:0] rdata_b);
  reg [7:0] r1, r2, r3;

  always @(posedge clk)
    if (we)
      case (waddr)
        2'd1: r1 <= wdata;
        2'd2: r2 <= wdata;
        2'd3: r3 <= wdata;
      endcase

  always @* begin
    case (raddr_a) 2'd0: rdata_a = 8'd0; 2'd1: rdata_a = r1; 2'd2: rdata_a = r2; default: rdata_a = r3; endcase
    case (raddr_b) 2'd0: rdata_b = 8'd0; 2'd1: rdata_b = r1; 2'd2: rdata_b = r2; default: rdata_b = r3; endcase
  end
endmodule

module tb_register_file;
  reg clk = 0, we = 0;
  reg [1:0] waddr, ra, rb;
  reg [7:0] wdata;
  wire [7:0] da, db;
  integer i, errors = 0;

  register_file dut (.clk(clk), .we(we), .waddr(waddr), .wdata(wdata),
                     .raddr_a(ra), .raddr_b(rb), .rdata_a(da), .rdata_b(db));

  always #5 clk = ~clk;

  initial begin
    we = 1;
    for (i = 0; i < 4; i = i + 1) begin
      waddr = i; wdata = 8'h11 * (i + 1);
      @(negedge clk);
    end
    we = 0; waddr = 1; wdata = 8'hEE;
    @(negedge clk);
    for (i = 0; i < 4; i = i + 1) begin
      ra = i; rb = 3 - i;
      #1 $display("r%0d=%h r%0d=%h", ra, da, rb, db);
      if (da !== (i == 0 ? 8'h00 : 8'h11 * (i + 1))) errors = errors + 1;
    end
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
