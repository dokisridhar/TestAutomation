# Oracle Forms error dialog anchors (optional)

`FormsErrorDetector` checks for these dialogs while the framework is waiting on Forms. When it finds one, the test fails immediately with a screenshot and a best-effort OCR of the message, instead of timing out later.

| File | What to crop |
|------|--------------|
| `frm_error_dialog.png` | The header of the Forms "Error" dialog that shows `FRM-xxxxx` messages. |
| `app_error_dialog.png` | The header of the "Note", "Caution" or "Error" dialog that shows `APP-xxxxx` messages. |

If these files are missing, error detection is turned off and a warning is logged once.
