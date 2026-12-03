package io.github.alenewport.silicon.cli;

import io.github.alenewport.silicon.asm.AsmException;
import io.github.alenewport.silicon.elf.LinkException;
import java.io.PrintWriter;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/** Entry point of the {@code silicon} command-line tool. */
@Command(name = "silicon", mixinStandardHelpOptions = true, versionProvider = SiliconCli.Version.class,
        description = "Headless simulation, compilation and testing for Silicon virtual computers.",
        subcommands = {SimCommand.class, AsmCommand.class, LinkCommand.class, DisasmCommand.class, CcCommand.class, RunCommand.class,
                IsaCommand.class, BootCommand.class, CommandLine.HelpCommand.class})
public final class SiliconCli implements Runnable {
    static final class Version implements CommandLine.IVersionProvider {
        @Override
        public String[] getVersion() {
            String v = SiliconCli.class.getPackage().getImplementationVersion();
            return new String[]{"Silicon " + (v == null ? "dev" : v) + " (Java " + Runtime.version() + ")"};
        }
    }

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    /** A command failed: print {@code message} (if any) as one error line and exit with {@code code}. */
    static final class Failure extends RuntimeException {
        final int code;

        Failure(String message, int code) {
            super(message, null, false, false);
            this.code = code;
        }
    }

    /** The configured command line: errors print one clear line each instead of a stack trace. */
    public static CommandLine commandLine() {
        return new CommandLine(new SiliconCli()).setParameterExceptionHandler((ex, args) -> {
            CommandLine cmd = ex.getCommandLine();
            cmd.getErr().println("error: " + ex.getMessage() + " (see '" + cmd.getCommandSpec().qualifiedName() + " --help')");
            cmd.getErr().flush();
            return 2;
        }).setExecutionExceptionHandler((ex, cmd, parsed) -> {
            PrintWriter err = cmd.getErr();
            switch (ex) {
                case Failure f -> {
                    if (f.getMessage() != null) err.println("error: " + f.getMessage());
                    err.flush();
                    return f.code;
                }
                case AsmException a -> a.diagnostics().forEach(err::println);
                case LinkException l -> l.problems().forEach(p -> err.println("error: " + p));
                case NoSuchFileException n -> err.println("error: " + n.getFile() + ": no such file");
                case AccessDeniedException a -> err.println("error: " + a.getFile() + ": permission denied");
                default -> err.println("error: " + (ex.getMessage() != null ? ex.getMessage() : ex.toString()));
            }
            err.flush();
            return 1;
        });
    }

    public static void main(String[] args) {
        System.exit(commandLine().execute(args));
    }
}
