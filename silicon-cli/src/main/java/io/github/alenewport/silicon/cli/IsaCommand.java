package io.github.alenewport.silicon.cli;

import io.github.alenewport.silicon.isa.Assembler;
import io.github.alenewport.silicon.isa.IsaCpu;
import io.github.alenewport.silicon.isa.IsaLoader;
import io.github.alenewport.silicon.isa.IsaSpec;
import io.github.alenewport.silicon.isa.Program;
import io.github.alenewport.silicon.machine.Cpu;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/** {@code silicon isa}: the bundled ISA-designer CPUs. */
@Command(name = "isa", mixinStandardHelpOptions = true, description = "List or run the bundled ISA-designer CPUs.",
        subcommands = {IsaCommand.ListCpus.class, IsaCommand.Run.class})
final class IsaCommand implements Runnable {
    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Override
    public void run() {
        throw new CommandLine.ParameterException(spec.commandLine(), "missing subcommand: list or run");
    }

    @Command(name = "list", mixinStandardHelpOptions = true, description = "List the bundled CPUs.")
    static final class ListCpus implements Callable<Integer> {
        @Override
        public Integer call() {
            for (String id : IsaLoader.BUNDLED) {
                IsaSpec s = IsaLoader.bundled(id);
                System.out.printf("%-8s %-9s %2d-bit words, %7d x %2d-bit memory cells, %2d instructions: %s\n", id, s.name(),
                        s.wordSize(), s.memoryCells(), s.cellBits(), s.instructions().size(), s.description());
            }
            return 0;
        }
    }

    @Command(name = "run", mixinStandardHelpOptions = true,
            description = {"Assemble a program for a bundled CPU, run it until it halts and print the final registers.",
                    "Exit status: 0 when halted, 124 when the step budget runs out, 125 on a CPU fault."})
    static final class Run implements Callable<Integer> {
        private static final int MAX_DUMP = 4096;

        @Option(names = "--cpu", required = true, paramLabel = "NAME", description = "CPU id from 'silicon isa list'.")
        String cpu;

        @Parameters(index = "0", paramLabel = "PROGRAM", description = "Assembly source for that CPU.")
        Path program;

        @Option(names = "--max-steps", paramLabel = "N", defaultValue = "10000000", converter = Toolchain.Number.class,
                description = "Instruction budget (default: ${DEFAULT-VALUE}).")
        long maxSteps;

        @Option(names = "--dump", paramLabel = "ADDR[:N]",
                description = "Also print N (default 1, at most " + MAX_DUMP + ") memory cells from ADDR, a number or label. Repeatable.")
        List<String> dumps = new ArrayList<>();

        @Override
        public Integer call() throws Exception {
            if (!IsaLoader.BUNDLED.contains(cpu)) throw new SiliconCli.Failure("unknown CPU '" + cpu + "'; have " + String.join(", ", IsaLoader.BUNDLED), 2);
            if (maxSteps <= 0) throw new SiliconCli.Failure("--max-steps must be positive", 2);
            IsaSpec spec = IsaLoader.bundled(cpu);
            Assembler.Result r = Assembler.assemble(spec, Toolchain.readText(program));
            r.diagnostics().forEach(d -> System.err.println(program + ":" + d));
            if (!r.ok()) throw new SiliconCli.Failure(null, 1);
            Program p = r.program();
            List<long[]> ranges = new ArrayList<>();
            for (String d : dumps) ranges.add(range(d, p, spec));

            IsaCpu c = new IsaCpu(spec);
            c.load(p);
            c.reset(p.entry());
            IsaCpu.Stop stop = c.run(maxSteps);
            System.out.printf("%s after %d instructions, %d cycles\n", stop == IsaCpu.Stop.HALTED ? "halted" : "stopped", c.instret(), c.cycles());
            for (Cpu.Register reg : c.registers())
                System.out.printf("%-6s = 0x%0" + Math.max(1, (reg.width() + 3) / 4) + "x  (%d)\n", reg.name(), reg.value(), reg.value());
            for (long[] range : ranges) {
                StringBuilder b = new StringBuilder(String.format("mem[0x%x..0x%x]:", range[0], range[0] + range[1] - 1));
                for (long a = range[0]; a < range[0] + range[1]; a++) b.append(' ').append(c.readMemory(a));
                System.out.print(b.append('\n'));
            }
            System.out.flush();
            return switch (stop) {
                case HALTED -> 0;
                case FAULT -> throw new SiliconCli.Failure("CPU fault: " + c.fault(), RunCommand.GUEST_FAILURE);
                case LIMIT -> throw new SiliconCli.Failure("step budget of " + maxSteps + " exhausted; raise it with --max-steps", RunCommand.TIMEOUT);
            };
        }

        /** Parses ADDR[:N] (ADDR a number or a program label) into {address, count}, checked against memory. */
        private static long[] range(String text, Program p, IsaSpec spec) {
            int colon = text.indexOf(':');
            String where = colon < 0 ? text : text.substring(0, colon);
            long count;
            Long addr = p.symbols().get(where);
            try {
                count = colon < 0 ? 1 : Toolchain.parseNumber(text.substring(colon + 1));
                if (addr == null && !where.isEmpty() && Character.isDigit(where.charAt(0))) addr = Toolchain.parseNumber(where);
            } catch (CommandLine.TypeConversionException e) {
                throw new SiliconCli.Failure("--dump " + text + ": " + e.getMessage(), 2);
            }
            if (addr == null) throw new SiliconCli.Failure("--dump " + text + ": no label '" + where + "'", 2);
            if (count < 1 || count > MAX_DUMP || addr < 0 || addr > spec.memoryCells() - count)
                throw new SiliconCli.Failure("--dump " + text + ": outside memory (" + spec.memoryCells() + " cells) or more than " + MAX_DUMP + " cells", 2);
            return new long[]{addr, count};
        }
    }
}
