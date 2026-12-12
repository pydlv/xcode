# Proof Language (`xcode`) — IntelliJ IDEA Plugin

Starter JetBrains IntelliJ Platform plugin for `.proof` files in `xcode`.

## Features

- **Syntax highlighting** for `.proof` files (keywords, built-in types, built-in tactics/helpers, operators, numbers, strings, `//` and `/* */` comments), customizable under **Settings | Editor | Color Scheme | Proof**.
- **Brace matching & comment toggling** (`()`, `[]`, `{}`, `//`, `/* */`).
- **Live Lean 4 LSP integration** via a direct stdio JSON-RPC 2.0 client (works in both **IntelliJ IDEA Ultimate** and **Community** 2024.2+).
- **End-of-line goal state annotations** (`$/lean/plainGoal`) transpiled back from Lean 4 into `.proof` syntax when possible (falling back gracefully to raw Lean notation for unsupported constructs).
- **Inline diagnostics** combining fast `.proof` ANTLR parse checks and Lean 4 `publishDiagnostics` mapped back to `.proof` lines.

## Building & Running

### Build the installable plugin `.zip`

```powershell
.\gradlew.bat :intellij-plugin:buildPlugin
```

The installable archive is written to `intellij-plugin/build/distributions/intellij-plugin-0.1.0.zip`.
Install it in IntelliJ IDEA Ultimate (2024.2+) via **Settings | Plugins | ⚙ | Install Plugin from Disk...**.

### Launch a sandbox IDE

```powershell
.\gradlew.bat :intellij-plugin:runIde
```

### Run tests

```powershell
.\gradlew.bat :jvmTest :intellij-plugin:test
```

## Connecting Lean 4

The plugin discovers Lean 4 automatically in this order:
1. Custom executable path in **Settings | Tools | Proof Language (xcode)**
2. `lake serve` inside a **Lake workspace directory** (configured in **Settings | Tools | Proof Language (xcode)**, or discovered automatically by walking up for `lakefile.toml` / `lakefile.lean`)
3. `-Dxcode.lean.path=...` JVM property (automatically passed to `runIde` and `test` if the Gradle cache exists)
4. Cached Gradle download under `~/.gradle/xcode-lean/lean-<version>/bin/lean`
5. `lean --server` from `~/.elan/bin` or `PATH`

### Option A: Zero-setup core Lean 4 via Gradle

```powershell
.\gradlew.bat :intellij-plugin:downloadLean
```

This downloads and caches an official Lean 4 release (default `4.36.0`, override with `-PleanVersion=...`) into `~/.gradle/xcode-lean/`. Once cached, open `samples/proof/AddRightCongr.proof` to see live end-of-line goals transpiled back to `.proof` syntax.

### Option B: External `elan` + Mathlib Lake workspace (for `import Mathlib`)

Proofs with `import Mathlib` (such as `samples/proof/OneOverNLimZero.proof`) require a Lake project with Mathlib's `.olean` cache:

1. Install [`elan`](https://github.com/leanprover/elan) (on Windows PowerShell: `curl.exe -O --location https://elan.lean-lang.org/elan-init.ps1; powershell -ExecutionPolicy Bypass -f elan-init.ps1; Remove-Item elan-init.ps1`, then reopen your terminal).
2. Create a Mathlib workspace (`lake new mathlib-workspace math`), then inside it run `lake exe cache get`.
3. Point **Settings | Tools | Proof Language (xcode) | Lake workspace directory** at that folder (or place `.proof` files inside it). The plugin will launch `lake serve` in that workspace automatically.
