// Gate-level full adder written with continuous assignments.
module full_adder(input a, input b, input cin, output sum, output cout);
  wire p;
  assign p = a ^ b;
  assign sum = p ^ cin;
  assign cout = (a & b) | (p & cin);
endmodule

module tb_full_adder;
  reg a, b, cin;
  wire sum, cout;
  integer i, errors = 0;

  full_adder dut (a, b, cin, sum, cout);

  initial begin
    for (i = 0; i < 8; i = i + 1) begin
      {a, b, cin} = i;
      #1 $display("%b%b%b -> cout=%b sum=%b", a, b, cin, cout, sum);
      if ({cout, sum} !== a + b + cin) errors = errors + 1;
    end
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
