# Security Policy

## Supported Versions
Only the latest release on `main` receives security fixes and updates.

## Reporting a Vulnerability
If you discover a security issue in ShellKit (for example, path traversal in archive/tool-pack extraction, unsafe update downloads, log redaction bypasses, or CI/release workflow issues):

1. **Do not** open a public issue with exploit details or unredacted sensitive data.
2. Use GitHub's **Security → Advisories → Report a vulnerability** flow on `delusional-png/shellkit`, or contact the maintainer privately through GitHub.
3. Include the affected version/flavor (`Full` or `PNK-Only`), steps to reproduce, and impact.

## Privacy & Key Safety Rules
- **Never share `prod.keys`, `title.keys`, game dumps (`.nsp`/`.xci`/`.nsz`/`.xcz`), or keystores** in issues, PRs, or logs.
- ShellKit automatically redacts key assignments, local storage paths, and `content://` URIs in exported build logs, but always double-check any log before posting it publicly.
- Only import `.py` or `.sktool.zip` shader fixes from trusted sources—custom tool packs execute Python code inside the app's sandbox.
