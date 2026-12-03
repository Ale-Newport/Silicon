// A 4-bit counter with synchronous reset, and a testbench that drives and prints it.
// Run Testbench simulates tb_counter; its signals appear in the Timing Diagram.
// (q + 1 is arithmetic, so this design cannot open as a schematic; see full-adder.v for one that can.)
module counter(input clk, input rst, output reg [3:0] q);
  always @(posedge clk)
    if (rst) q <= 0;
    else q <= q + 1;
endmodule

module tb_counter;
  reg clk = 0, rst = 1;
  wire [3:0] q;
  counter dut(.clk(clk), .rst(rst), .q(q));

  always #5 clk = ~clk;

  initial begin
    #12 rst = 0;
    repeat (18) @(negedge clk) $display("t=%0t q=%d", $time, q);
    $finish;
  end
endmodule
