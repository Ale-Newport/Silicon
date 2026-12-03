// Traffic-light controller: a Moore FSM with a cycle timer and a pedestrian request.
module traffic_light(input clk, input rst, input walk_req, output reg [2:0] light, output walk);
  localparam GREEN = 2'd0, YELLOW = 2'd1, RED = 2'd2;
  localparam GREEN_T = 4'd5, YELLOW_T = 4'd2, RED_T = 4'd4;
  reg [1:0] state;
  reg [3:0] timer;
  reg pending;

  always @(posedge clk or posedge rst)
    if (rst) begin
      state <= GREEN;
      timer <= GREEN_T;
      pending <= 1'b0;
    end else begin
      if (walk_req) pending <= 1'b1;
      if (timer != 0 && !(state == GREEN && pending && timer > 4'd1))
        timer <= timer - 4'd1;
      else
        case (state)
          GREEN:  begin state <= YELLOW; timer <= YELLOW_T; end
          YELLOW: begin state <= RED;    timer <= RED_T; pending <= 1'b0; end
          default: begin state <= GREEN; timer <= GREEN_T; end
        endcase
    end

  // Outputs: one-hot {red, yellow, green}.
  always @*
    case (state)
      GREEN:   light = 3'b001;
      YELLOW:  light = 3'b010;
      default: light = 3'b100;
    endcase

  assign walk = state == RED;
endmodule

module tb_traffic_light;
  reg clk = 0, rst = 1, walk_req = 0;
  wire [2:0] light;
  wire walk;
  integer cycle, greens = 0, errors = 0;

  traffic_light dut (.clk(clk), .rst(rst), .walk_req(walk_req), .light(light), .walk(walk));

  always #5 clk = ~clk;

  initial begin
    #7 rst = 0;
    for (cycle = 0; cycle < 30; cycle = cycle + 1) begin
      walk_req = cycle == 16;
      @(negedge clk);
      case (light) 3'b001: $write("G"); 3'b010: $write("Y"); 3'b100: $write("R"); default: $write("?"); endcase
      if (light == 3'b001) greens = greens + 1;
      if (walk !== (light == 3'b100)) errors = errors + 1;
      if (light != 3'b001 && light != 3'b010 && light != 3'b100) errors = errors + 1;
    end
    $display("");
    $display("green cycles: %0d", greens);
    if (errors == 0) $display("PASS"); else $display("FAIL: %0d errors", errors);
    $finish;
  end
endmodule
