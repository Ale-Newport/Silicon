// 3-to-8 decoder with an active-high enable.
module decoder3to8(input [2:0] a, input en, output [7:0] y);
  assign y = en ? 8'b1 << a : 8'b0;
endmodule

module tb_decoder;
  reg [2:0] a;
  reg en;
  wire [7:0] y;
  integer i, errors = 0;

  decoder3to8 dut (.a(a), .en(en), .y(y));

  initial begin
    en = 1;
    for (i = 0; i < 8; i = i + 1) begin
      a = i;
      #1 $display("a=%d y=%b", a, y);
      if (y !== (8'b1 << i)) errors = errors + 1;
    end
    en = 0; #1 $display("disabled y=%b", y);
    if (y !== 0) errors = errors + 1;
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
