package io.github.alenewport.silicon.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

/** Entry point of the {@code silicon} command-line tool. */
@Command(name = "silicon", mixinStandardHelpOptions = true, versionProvider = SiliconCli.Version.class,
        description = "Headless simulation, compilation and testing for Silicon virtual computers.",
        subcommands = {SimCommand.class, CommandLine.HelpCommand.class})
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

    /** The configured command line: errors print one clear line instead of a stack trace. */
    public static CommandLine commandLine() {
        return new CommandLine(new SiliconCli()).setExecutionExceptionHandler((ex, cmd, parsed) -> {
            cmd.getErr().println("error: " + ex.getMessage());
            return 1;
        });
    }

    public static void main(String[] args) {
        System.exit(commandLine().execute(args));
    }
}
