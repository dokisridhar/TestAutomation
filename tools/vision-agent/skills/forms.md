# Skill: working in Oracle Forms (EBS R12.2)

## Keyboard first
Use a keyboard shortcut whenever one exists. Use the mouse or a menu only when there is no shortcut.

| Function | Key | Function | Key |
|---|---|---|---|
| Next Field | Tab | Previous Field | Shift+Tab |
| Next Record | Down | Previous Record | Up |
| Next Block | Shift+PageDown | Previous Block | Shift+PageUp |
| Scroll Down | PageDown | Scroll Up | PageUp |
| Save (Commit) | Ctrl+S | List of Values | Ctrl+L |
| Clear Field | F5 | Clear Record | F6 |
| Clear Block | F7 | Clear Form | F8 |
| Enter Query | F11 | Execute Query | Ctrl+F11 |
| Count Query | F12 | Exit / close window | F4 |
| Insert Record | Ctrl+Down | Delete Record | Ctrl+Up |
| Duplicate Field | Shift+F5 | Duplicate Record | Shift+F6 |
| Update Record | Ctrl+U | List Tab Pages | F2 |
| Block Menu | Ctrl+B | Edit | Ctrl+E |
| Display Error | Shift+Ctrl+E | Show Keys | Ctrl+K |
| Print | Ctrl+P | Help | Ctrl+H |
| Accept | Enter | Cancel | Esc |

Switching responsibility has no shortcut: use the menu File > Switch Responsibility.

## Working rules
- Structure is forms > block > record > item. Clear Field, Record, Block and Form clear different levels.
- Before creating a new document, make sure the block is empty. Clear it (F7) only if it has data. Default values such as Operating Unit, Type and Status are not data: a form showing only those is already empty.
- If a "save changes?" question appears, ask the user.
- Before typing, read the field. If it already holds the value, do not type it again: typing adds to what is there. Go on to the next step.
- If the field holds wrong text, clear it (F5) before typing.
- After typing a value in a field, leave the field with Tab so Forms validates it. The program presses this Tab itself after typing, so do not press it again. In a list of values Find box it does not.
- After every action, wait and look for popups, dialogs and status bar messages before the next step.
- If there is an error, report it, then choose the next step based on what the error says. Do not repeat the same action blindly.
- If the instruction is unclear or more than one field matches, ask the user.
- To fill a field with a list of values: put the cursor in the field, press Ctrl+L, pick the row (type part of the value in Find, or double click the row), and confirm it is in the field.
- Do not click Approve before the requisition is saved and has a Number. Click Approve only once.

## Opening a form
- To close an open form press F4, then look again. If it asks to save changes, ask the user.
- When only the Navigator is showing, never press F4: it exits Oracle Applications.
- Follow the hierarchy menu > submenu > submenu. "A->B" means menu A, then submenu B under it. They are two different rows, even when both have the same name.
- Click menu A once to highlight it. If nothing is indented under it, press Enter to open it. Then move with Down to B among the indented rows and press Enter.
- Do not double click a menu again and again: each double click opens or closes it.
- Look for B only under A. If it is not there, report that it does not exist and ask the user. Never go on into another main menu.
- Use Ctrl+L in the Navigator only when the instruction names a function without a menu.
- Use the function list on the left, not the Top Ten List.
- After a form opens, click into it before any Tab or typing, so that the form has the keyboard. When the instruction enters a field in the header, click that field itself, so the form gets the keyboard and the cursor is in the right place. On the Requisitions window that is the header Description, never Operating Unit.
- Before typing into any header field, click that field, even if the cursor seems to be there. The program does this click for a type action marked as header.

## Requisitions window
- A new form starts with the cursor in Operating Unit. Never type the description there.
- "Description" in an instruction means the header Description, below Number. It is not the Description column of the lines. Click that header field before typing.
- Line columns in Tab order: Num, Type, Item, Rev, Category, Description, UOM, Quantity, Price, Need-By. Tab scrolls the lines sideways by itself, so never use the scrollbar.
- To reach Item use the keyboard: from the header press Shift+PageDown (cursor lands on Num), then Tab to Type, then Tab to Item. Check that the cursor is in Item before typing.
- Num is filled in by Forms. Never type in it or clear it. If text lands in Num, put 1 back.
- After the Item is entered and you press Tab, Forms fills Description, UOM, Price. Keep pressing Tab to reach Quantity, then Need-By.
- Tab from Need-By goes to the Source Details tab. That is normal.
- Supplier and Site are below the lines, on the right.
- A new requisition already has an empty line 1. Do not insert a record.
- Supplier and Site are far from the lines in Tab order: click the field, then press Ctrl+L.
