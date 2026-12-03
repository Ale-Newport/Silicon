// D flip-flop with asynchronous active-high reset.
module dff_reset(input clk, input rst, input d, output reg q);
  always @(posedge clk or posedge rst)
    if (rst) q <= 1'b0;
    else q <= d;
endmodule

module tb_dff_reset;
  reg clk = 0, rst = 0, d = 0;
  wire q;
  integer errors = 0;

  dff_reset dut (.clk(clk), .rst(rst), .d(d), .q(q));

  always #5 clk = ~clk;

  initial begin
    #1 $display("t=%0t before any edge q=%b", $time, q);
    if (q !== 1'bx) errors = errors + 1;
    d = 1; @(posedge clk); #1 $display("t=%0t captured d=1 q=%b", $time, q);
    if (q !== 1) errors = errors + 1;
    #2 rst = 1; #1 $display("t=%0t async reset mid-cycle q=%b", $time, q);
    if (q !== 0) errors = errors + 1;
    @(posedge clk); #1 $display("t=%0t clock while reset q=%b", $time, q);
    if (q !== 0) errors = errors + 1;
    rst = 0; @(posedge clk); #1 $display("t=%0t released q=%b", $time, q);
    if (q !== 1) errors = errors + 1;
    d = 0; @(negedge clk); #1 $display("t=%0t falling edge ignored q=%b", $time, q);
    if (q !== 1) errors = errors + 1;
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
