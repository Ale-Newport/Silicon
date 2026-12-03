# Security Policy

## Supported versions

Security fixes are made on the latest release and on `main`.

## Reporting a vulnerability

Please **do not open a public issue** for security problems.

Report privately through GitHub's
[private vulnerability reporting](https://github.com/Ale-Newport/Silicon/security/advisories/new).
Include the affected version, a description, reproduction steps (for example a project file,
assembly/SiliconC/HDL source or disk image that triggers the problem) and the impact you observed.

You should receive an acknowledgement within 7 days. Once a fix is available it will be released
and credited in the advisory unless you prefer to stay anonymous.

## Scope

Silicon runs untrusted *guest* programs, circuits, HDL and disk images inside a simulator. Of
particular interest are:

- guest code or imported files that escape the simulator (host file, network or process access);
- malformed project, ELF, HDL, assembly or disk-image files that crash the host application,
  hang it, or exhaust memory despite the documented limits;
- problems in the build, release or CI pipeline (for example tampered dependencies).

Simulated guest behaviour that is merely architecturally wrong is a bug, not a vulnerability:
please open a regular issue for it.
