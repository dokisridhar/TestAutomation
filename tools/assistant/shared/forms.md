# Skill: working in Oracle Forms (EBS R12.2)

## Keyboard first
Moving between fields: click the field you need. To type into a line, give its column heading and the program clicks the cell. Tab is only advice: do not press it just to leave a field, because clicking the next field validates the value. Its use is to scroll the row sideways to a column that is off screen (do not use the scrollbar). For a field in another block, click it or use block navigation. For other functions, use the keyboard shortcut.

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

## How Forms behaves
- The cursor shows as a thin caret or highlighted text. A yellow field is only a required field, and a dark blue marker is only the current record.
- Tab validates the value and moves on. It can scroll the lines sideways or switch tab page; the value is still entered.
- Forms fills some fields itself (record numbers, defaults, values derived from another field).
- A field with a list of values (Item, Supplier, Site and the like): when the instruction gives the complete value, use the action fill. Open the list only when the value is partial or the instruction asks for the list.
- A list of values opens with Ctrl+L from its field. It has a Find box, a Find button, the rows and an OK button.
- Some lists open empty (Suppliers): type the name in the Find box, then click Find. Others open with the rows already listed (Supplier Sites): type nothing.
- In both kinds of list, once the row you need is listed, use the action pick on that row, even if it is already highlighted: it selects the row and clicks OK.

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

## Changing responsibility
- Forms disables File > Switch Responsibility while a form is open.
- The program does this by itself: it closes each open form with F4 until only the Navigator is left, then uses File > Switch Responsibility.
- F4 is never pressed on the bare Navigator. If Forms asks to save changes while a form is closing, the person answers.

## Buttons
- A button that is named is looked for on the form that has the cursor, and nowhere else. A dialog such as New Document has its own "Create"; the one on the window behind it is not the same button.
- Several forms can have the same title. The one with the cursor is the one meant, not any window with that name.

## Menu levels
- "Menu > Submenu > Function" is followed one level at a time in the Navigator, also when the names repeat.
- The program does this when a skill's Function is written as a path, or when its Menu ends in the Function's name.

## Attachments
- The paperclip is the toolbar button "Attachments...". It is enabled only where the record the cursor is on can hold attachments, which can be the header and not the lines. Click a field of that record first.
- The Attachments window has Category, Title, Description and Data Type, the tabs Main and Source, and the text box "Short text" for a Short Text attachment.
- Before typing into it, make sure the Attachments window is the one in front: the window behind can have a field of the same name, such as Category.
- Short text attachment: set Category, Title, then Data Type "Short Text", then type the text in "Short text". Do not save unless the instruction says so.
- The categories on offer depend on the record. If Category is refused or its list opens, pick from the list, and ask the user when the instruction's category is not on it.
- File attachment: set Category, Title, then Data Type "File", then the action upload "/path/of/the/file" from "Open Document..." and answer "Yes". On a new attachment Forms opens its page by itself as the cursor leaves Data Type, so put the upload action straight after setting it. The step clicks the button only when Forms has not asked yet, sends the file on the page Forms opens (button Submit), answers Yes to Forms asking whether the file was uploaded, and checks that Forms shows the file name. Use only the path the user gave; ask when there is none. Forms must have been opened from the assistant. On macOS the page may open in your own browser: it is then opened again in the assistant's.

## Procedures
The program runs these by itself before a skill's own steps. Start each with its name (### name), then a When: line, then one action per line starting with "- ".
When: the responsibility contains "..."  |  When: the function contains "..."  |  When: a skill asks for it
Actions: open "Function"  |  click "Button"  |  press Ctrl+L  |  menu "File > ..."  |  set "Field" to "value"  |  clear "Field"  |  pick {name} if a list opens  |  upload "/path/of/file" from "Button"  |  wait 5 seconds

### Change organization
When: the responsibility contains "Inventory"
- open "Change Organization"
- pick {organization} if a list opens
