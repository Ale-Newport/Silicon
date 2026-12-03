// 8-bit ALU selected by a case statement on the opcode.
module alu8(input [2:0] op, input [7:0] a, input [7:0] b, output reg [7:0] y, output reg carry, output zero);
  localparam ADD = 3'd0, SUB = 3'd1, AND = 3'd2, OR = 3'd3, XOR = 3'd4, NOT = 3'd5, SHL = 3'd6, SHR = 3'd7;
  always @* begin
    carry = 1'b0;
    case (op)
      ADD: {carry, y} = a + b;
      SUB: {carry, y} = a - b;
      AND: y = a & b;
      OR:  y = a | b;
      XOR: y = a ^ b;
      NOT: y = ~a;
      SHL: {carry, y} = {a, 1'b0};
      SHR: {y, carry} = {1'b0, a};
      default: y = 8'bx;
    endcase
  end
  assign zero = y == 8'd0;
endmodule

module tb_alu8;
  reg [2:0] op;
  reg [7:0] a, b;
  wire [7:0] y;
  wire carry, zero;
  integer errors = 0;

  alu8 dut (.op(op), .a(a), .b(b), .y(y), .carry(carry), .zero(zero));

  initial begin
    a = 8'd200; b = 8'd100;
    op = 0; #1 $display("ADD %d %d -> %d c=%b z=%b", a, b, y, carry, zero);
    if ({carry, y} !== 9'd300) errors = errors + 1;
    op = 1; #1 $display("SUB %d %d -> %d c=%b z=%b", a, b, y, carry, zero);
    if (y !== 8'd100 || carry !== 0) errors = errors + 1;
    op = 2; #1 $display("AND %b %b -> %b", a, b, y);
    if (y !== (a & b)) errors = errors + 1;
    op = 3; #1 $display("OR  %b %b -> %b", a, b, y);
    if (y !== (a | b)) errors = errors + 1;
    op = 4; #1 $display("XOR %b %b -> %b", a, b, y);
    if (y !== (a ^ b)) errors = errors + 1;
    op = 5; #1 $display("NOT %b -> %b", a, y);
    if (y !== ~a) errors = errors + 1;
    op = 6; #1 $display("SHL %b -> %b c=%b", a, y, carry);
    if ({carry, y} !== {a, 1'b0}) errors = errors + 1;
    op = 7; #1 $display("SHR %b -> %b c=%b", a, y, carry);
    if (y !== a >> 1 || carry !== a[0]) errors = errors + 1;
    a = 8'd5; b = 8'd5; op = 1; #1 $display("SUB %d %d -> %d z=%b", a, b, y, zero);
    if (zero !== 1) errors = errors + 1;
    a = 8'd5; b = 8'd6; op = 1; #1 $display("SUB %d %d -> %h c=%b (borrow)", a, b, y, carry);
    if (y !== 8'hFF || carry !== 1) errors = errors + 1;
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
