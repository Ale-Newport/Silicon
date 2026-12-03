// 4-bit up counter with enable and asynchronous reset.
module counter4(input clk, input rst, input en, output reg [3:0] count, output wrap);
  always @(posedge clk or posedge rst)
    if (rst) count <= 4'd0;
    else if (en) count <= count + 4'd1;
  assign wrap = en && count == 4'd15;
endmodule

module tb_counter4;
  reg clk = 0, rst = 1, en = 0;
  wire [3:0] count;
  wire wrap;
  integer cycle, errors = 0, expected = 1, wrapped_at = -1;

  counter4 dut (.clk(clk), .rst(rst), .en(en), .count(count), .wrap(wrap));

  always #5 clk = ~clk;

  initial begin
    #12 rst = 0; en = 1;
    // Inputs change at falling edges; expected counts the rising edges seen with en = 1.
    for (cycle = 0; cycle < 20; cycle = cycle + 1) begin
      @(negedge clk);
      if (count !== expected[3:0]) errors = errors + 1;
      if (wrap) wrapped_at = $time;
      $write("%h", count);
      if (cycle == 9) en = 0;
      if (cycle == 11) en = 1;
      if (en) expected = expected + 1;
    end
    $display("");
    $display("wrap flagged at t=%0d", wrapped_at);
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
