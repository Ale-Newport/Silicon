// A full adder built from two half adders, and a testbench that prints its truth table.
// Run Testbench prints the table; Open as Schematic turns full_adder into a circuit you can simulate.
module half_adder(input a, input b, output sum, output carry);
  assign sum = a ^ b;
  assign carry = a & b;
endmodule

module full_adder(input a, input b, input cin, output sum, output cout);
  wire s1, c1, c2;
  half_adder h1(.a(a), .b(b), .sum(s1), .carry(c1));
  half_adder h2(.a(s1), .b(cin), .sum(sum), .carry(c2));
  assign cout = c1 | c2;
endmodule

module tb_full_adder;
  reg a, b, cin;
  wire sum, cout;
  integer i;
  full_adder dut(.a(a), .b(b), .cin(cin), .sum(sum), .cout(cout));
  initial begin
    $display("a b cin | cout sum");
    for (i = 0; i < 8; i = i + 1) begin
      {a, b, cin} = i;
      #1 $display("%b %b  %b  |   %b   %b", a, b, cin, cout, sum);
    end
    $finish;
  end
endmodule
