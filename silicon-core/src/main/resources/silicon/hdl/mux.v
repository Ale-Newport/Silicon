// Parameterized 2:1 and 4:1 multiplexers.
module mux2 #(parameter W = 8) (input [W-1:0] a, input [W-1:0] b, input s, output [W-1:0] y);
  assign y = s ? b : a;
endmodule

module mux4 #(parameter W = 8) (input [W-1:0] d0, d1, d2, d3, input [1:0] s, output reg [W-1:0] y);
  always @(d0 or d1 or d2 or d3 or s)
    case (s)
      2'b00: y = d0;
      2'b01: y = d1;
      2'b10: y = d2;
      2'b11: y = d3;
      default: y = {W{1'bx}};
    endcase
endmodule

module tb_mux;
  reg [7:0] a, b;
  reg s;
  reg [1:0] s4;
  wire [7:0] y2, y4;
  wire [3:0] n4;
  integer i, errors = 0;

  mux2 m2 (.a(a), .b(b), .s(s), .y(y2));
  mux4 m4 (.d0(8'h10), .d1(8'h21), .d2(8'h32), .d3(8'h43), .s(s4), .y(y4));
  mux4 #(.W(4)) narrow (4'd1, 4'd2, 4'd4, 4'd8, s4, n4);

  initial begin
    a = 8'hAA; b = 8'hA5;
    s = 0; #1 $display("mux2 s=%b y=%h", s, y2);
    if (y2 !== a) errors = errors + 1;
    s = 1; #1 $display("mux2 s=%b y=%h", s, y2);
    if (y2 !== b) errors = errors + 1;
    s = 1'bx; #1 $display("mux2 s=%b y=%b (bits that agree survive)", s, y2);
    for (i = 0; i < 4; i = i + 1) begin
      s4 = i;
      #1 $display("mux4 s=%d y=%h narrow=%b", s4, y4, n4);
      if (y4 !== 8'h10 + 8'h11 * i || n4 !== 1 << i) errors = errors + 1;
    end
    s4 = 2'bz1; #1 $display("mux4 s=%b y=%h", s4, y4);
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
