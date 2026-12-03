// Serial-in, parallel-out shift register (MSB first) with synchronous load enable.
module shift_register #(parameter N = 8) (input clk, input en, input din, output reg [N-1:0] q, output dout);
  always @(posedge clk)
    if (en) q <= {q[N-2:0], din};
  assign dout = q[N-1];
endmodule

module tb_shift_register;
  reg clk = 0, en = 0, din = 0;
  wire [7:0] q;
  wire dout;
  reg [7:0] pattern = 8'b1011_0010;
  integer i, errors = 0;

  shift_register #(8) dut (.clk(clk), .en(en), .din(din), .q(q), .dout(dout));

  always #5 clk = ~clk;

  initial begin
    en = 1;
    for (i = 7; i >= 0; i = i - 1) begin
      din = pattern[7];
      pattern = pattern << 1;
      @(negedge clk) $display("shifted in %b -> q=%b dout=%b", din, q, dout);
    end
    if (q !== 8'b1011_0010) errors = errors + 1;
    en = 0; din = 0;
    repeat (3) @(negedge clk);
    $display("held q=%b", q);
    if (q !== 8'b1011_0010 || dout !== 1) errors = errors + 1;
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
