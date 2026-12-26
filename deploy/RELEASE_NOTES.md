# {{APP_NAME}} {{VERSION}} (`{{TAG}}`)

Download pre-built packages for **The Datasheet** — a distributed, database-agnostic data workbench and multi-language programming platform. Full documentation is available at [thedatasheet.org](https://thedatasheet.org).

## Downloads

Every package bundles a custom JRE, so no separate Java installation is required.

| Platform | Desktop Application | Server / CLI / MCP (`StandAloneServer`) |
| --- | --- | --- |
| **macOS (Apple Silicon)** | `{{APP_NAME}}-{{VERSION}}-macos-aarch64.dmg` | `{{APP_NAME}}-{{VERSION}}-macos-aarch64-server.tar.gz` |
| **macOS (Intel)** | `{{APP_NAME}}-{{VERSION}}-macos-x64.dmg` | `{{APP_NAME}}-{{VERSION}}-macos-x64-server.tar.gz` |
| **Linux (x86_64)** | `{{APP_NAME}}-{{VERSION}}-linux-x64.tar.gz` | `{{APP_NAME}}-{{VERSION}}-linux-x64-server.tar.gz` |
| **Linux (ARM64)** | `{{APP_NAME}}-{{VERSION}}-linux-aarch64.tar.gz` | `{{APP_NAME}}-{{VERSION}}-linux-aarch64-server.tar.gz` |
| **Windows (x86_64)** | `{{APP_NAME}}-{{VERSION}}-windows-x64.zip` | `{{APP_NAME}}-{{VERSION}}-windows-x64-server.zip` |
| **Windows (ARM64)** | `{{APP_NAME}}-{{VERSION}}-windows-aarch64.zip` | `{{APP_NAME}}-{{VERSION}}-windows-aarch64-server.zip` |

Download **`SHA256SUMS.txt`** from the assets list below to verify file integrity.

## Verify Your Download (`SHA256SUMS.txt`)

Place the downloaded archive and `SHA256SUMS.txt` in the same folder, then run:

- **macOS:**
  ```bash
  shasum -a 256 --ignore-missing -c SHA256SUMS.txt
  ```
- **Linux:**
  ```bash
  sha256sum --ignore-missing -c SHA256SUMS.txt
  ```
- **Windows (PowerShell):**
  ```powershell
  Get-FileHash {{APP_NAME}}-{{VERSION}}-windows-x64.zip -Algorithm SHA256
  ```
  Compare the printed hash with the matching entry in `SHA256SUMS.txt`.

## First-Launch Security Prompts (Unsigned Releases)

Because these release binaries are not yet code-signed or notarized, your operating system may display a warning on first launch:

- **macOS (Gatekeeper):** After dragging `Datasheet.app` to Applications, if macOS blocks opening it, go to **System Settings → Privacy & Security** and click **Open Anyway**, or remove the quarantine attribute in Terminal:
  ```bash
  xattr -cr /Applications/Datasheet.app
  ```
- **Windows (SmartScreen):** On the *"Windows protected your PC"* prompt, click **More info** and then **Run anyway**.

## Getting Started and Documentation

- [Getting Started and First Tour](https://thedatasheet.org/getting-started)
- [Tutorial: Building an Application](https://thedatasheet.org/building-applications)
- [Setting Up a Local Datasheet](https://thedatasheet.org/local-setup)
- [Setting Up a Hosted Datasheet](https://thedatasheet.org/hosted-setup)
