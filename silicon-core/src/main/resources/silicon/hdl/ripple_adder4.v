// 4-bit ripple-carry adder built from four full-adder instances.
module full_adder(input a, input b, input cin, output sum, output cout);
  wire p;
  assign p = a ^ b;
  assign sum = p ^ cin;
  assign cout = (a & b) | (p & cin);
endmodule

module ripple_adder4(input [3:0] a, input [3:0] b, input cin, output [3:0] sum, output cout);
  wire c1, c2, c3;
  full_adder fa0 (.a(a[0]), .b(b[0]), .cin(cin), .sum(sum[0]), .cout(c1));
  full_adder fa1 (.a(a[1]), .b(b[1]), .cin(c1),  .sum(sum[1]), .cout(c2));
  full_adder fa2 (.a(a[2]), .b(b[2]), .cin(c2),  .sum(sum[2]), .cout(c3));
  full_adder fa3 (.a(a[3]), .b(b[3]), .cin(c3),  .sum(sum[3]), .cout(cout));
endmodule

module tb_ripple_adder4;
  reg [3:0] a, b;
  reg cin;
  wire [3:0] sum;
  wire cout;
  integer i, errors = 0;

  ripple_adder4 dut (.a(a), .b(b), .cin(cin), .sum(sum), .cout(cout));

  initial begin
    for (i = 0; i < 512; i = i + 1) begin
      {cin, a, b} = i;
      #4;
      if ({cout, sum} !== a + b + cin) begin
        $display("FAIL: %0d + %0d + %0d gave %0d", a, b, cin, {cout, sum});
        errors = errors + 1;
      end
    end
    a = 4'd9; b = 4'd8; cin = 1;
    #4 $display("9 + 8 + 1 = %0d (cout=%b sum=%h)", {cout, sum}, cout, sum);
    if (errors == 0) $display("PASS: 512 vectors"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
