# Java security dialog anchors (optional)

These anchors let `JavaSecurityDialogHandler` accept the Java / OpenWebStart security prompts that can appear before the Forms canvas loads.

If none of these files exist, the handler logs a warning and skips them. In that case, pre-trust the EBS certificate and code-signing publisher in OpenWebStart Settings → Certificates (or in the Java Control Panel) so the prompts never appear.

| File | What to crop |
|------|--------------|
| `security_warning_dialog.png` | The header or title of the "Do you want to run this application?" or certificate warning dialog. |
| `security_accept_checkbox.png` | The "I accept the risk and want to run this application" checkbox and its label. |
| `security_run_button.png` | The "Run" (or "Accept") button. |

Capture them with the same workflow as `../login/README.md`.
