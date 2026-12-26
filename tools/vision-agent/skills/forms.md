# Skill: working in Oracle Forms (EBS R12.2)

## Keyboard first
Moving between fields: click the field you need. To type into a line, give its column heading and the program clicks the cell. Tab is only advice: it helps to leave a field you just filled, and to scroll the row sideways to a column that is off screen (do not use the scrollbar). For a field in another block, click it or use block navigation. For other functions, use the keyboard shortcut.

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
- Default values such as Operating Unit, Type and Status are not data: a form showing only those is already empty. Clear a block (F7) only if it has data.
- If a "save changes?" question appears, ask the user.
- If there is an error, report it, then choose the next step based on what the error says.
- If the instruction is unclear or more than one field matches, ask the user.
- Do not click Approve before the requisition is saved and has a Number. Click Approve only once. After OK in the approval window the form clears to a blank requisition; that is expected, so do not retry.

## How Forms behaves
- The cursor shows as a thin caret or highlighted text. A yellow field is only a required field, and a dark blue marker is only the current record.
- Tab validates the value and moves on. It can scroll the lines sideways or switch tab page; the value is still entered.
- Forms fills some fields itself (record numbers, defaults, values derived from another field).
- A list of values opens with Ctrl+L from its field. It has a Find box, a Find button, the rows and an OK button.

## Opening a form
First rule: the instruction must name the function (a form name, a menu path, or the window that is already open). If it does not, never start the transaction: do not open a form, type or save anything. Ask the user which function to use. Do not guess it from the data.

There are two ways, both from the Navigator. Use the one that matches the instruction.

By menu path, when the instruction gives one such as "A->B->C":
- Each name is a row in the function list, indented under the one before it. The last name is the function that opens the form.
- Click A and press Enter to open it, then do the same for B under it. Click the function and press Enter to open the form.
- A row with + is closed and a row with - is already open: do not press Enter on an open menu, it closes it. Double click also opens or closes a menu.
- "A->B" means two different rows, even with the same name. If B is not under A, ask the user.
- Use the function list on the left, not the Top Ten List.

By function name, when the instruction gives only a name such as "Requisitions":
- Press Ctrl+L in the Navigator. The "Form Functions" window opens with a Find box that holds % and a list of functions.
- Type the name in the Find box (header is false). The box then reads like "Requisitions%" and the list narrows. Do not press Tab.
- The form can open by itself while the name is being typed, when only one row is left. If the window is already open, type nothing more and go to the next step.
- Otherwise click the row whose text is exactly the name, then click OK. "Requisition Summary" and "Requisition Templates" are not "Requisitions".
- If the exact name is not listed, click Find. If it is still not there, ask the user.

Also:
- F4 closes an open form. On the bare Navigator F4 exits Oracle Applications, so never press it there.
- Switching responsibility has no shortcut (see above).

## Requisitions window
- "Description" means the header Description below Number, not the lines column, and not Operating Unit, where a new form starts.
- Line 1 already exists. Columns in Tab order: Num, Type, Item, Rev, Category, Description, UOM, Quantity, Price, Need-By.
- Tab from the header Description lands on line 1 Num. Shift+PageDown from a line opens Distributions.
- Supplier and Site are below the lines, on the right. They belong to the current line but Tab does not reach them. Never Tab to them. For each, click the field (this click is needed, because nothing is typed into the field itself), then press Ctrl+L.
