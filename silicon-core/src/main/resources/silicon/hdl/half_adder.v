// Half adder from gate primitives, with an exhaustive self-checking testbench.
module half_adder(input a, input b, output sum, output carry);
  xor g_sum (sum, a, b);
  and g_carry (carry, a, b);
endmodule

module tb_half_adder;
  reg a, b;
  wire sum, carry;
  integer i, errors = 0;

  half_adder dut (.a(a), .b(b), .sum(sum), .carry(carry));

  initial begin
    for (i = 0; i < 4; i = i + 1) begin
      {a, b} = i;
      #1 $display("a=%b b=%b sum=%b carry=%b", a, b, sum, carry);
      if ({carry, sum} !== a + b) errors = errors + 1;
    end
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
