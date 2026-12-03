package io.github.alenewport.silicon.app;

import io.github.alenewport.silicon.isa.IsaLoader;

/**
 * Languages of the code workspace, with the file extension and the {@code language} id stored in
 * project sources. ISA assembly sources record their CPU in the id, as {@code isa-asm:byte8}.
 */
enum SourceLang {
    RISCV_ASM("riscv-asm", "RISC-V assembly", ".s"),
    SILICONC("siliconc", "SiliconC", ".sc"),
    VERILOG("verilog", "Verilog", ".v"),
    ISA_ASM("isa-asm", "ISA assembly", ".asm");

    final String id, title, extension;

    SourceLang(String id, String title, String extension) {
        this.id = id;
        this.title = title;
        this.extension = extension;
    }

    /** The language of a file name, or null if the extension is not one of ours. */
    static SourceLang ofFile(String name) {
        String n = name.toLowerCase();
        for (SourceLang l : values()) if (n.endsWith(l.extension)) return l;
        return null;
    }

    /** The language of a project source's {@code language} id, or null if unknown. */
    static SourceLang ofId(String id) {
        String base = id.contains(":") ? id.substring(0, id.indexOf(':')) : id;
        for (SourceLang l : values()) if (l.id.equals(base)) return l;
        return null;
    }

    /** The bundled ISA named in an {@code isa-asm:<cpu>} id or guessed from a file name, defaulting to the first one. */
    static String isaOf(String languageId, String fileName) {
        if (languageId != null && languageId.startsWith("isa-asm:")) {
            String cpu = languageId.substring("isa-asm:".length());
            if (IsaLoader.BUNDLED.contains(cpu)) return cpu;
        }
        for (String cpu : IsaLoader.BUNDLED) if (fileName != null && fileName.toLowerCase().startsWith(cpu)) return cpu;
        return IsaLoader.BUNDLED.getFirst();
    }

    /** The id to store for a source in this language ({@code isa} is the CPU for ISA assembly). */
    String languageId(String isa) { return this == ISA_ASM ? id + ":" + isa : id; }
}
