# Skill: Oracle web (OAF) pages

- Web tasks only look things up. Never choose a name that saves, submits, changes or deletes anything.
- Names are the visible text of a link, button or tab, or the label beside a field.

## Buttons and menus
- A named button or link is looked for where the focus is: in the open dialog when there is one, else on the current page.
- Pages can share a title. The page in front is the one meant.
- "Menu > Submenu > Function" is followed one level at a time, also when the names repeat.

## Procedures
The program runs these by itself before a web skill's own steps. Start each with its name (### name), then a When: line, then one action per line starting with "- ".
When: the responsibility contains "..."  |  When: the function contains "..." (the menu path)  |  When: a skill asks for it
Actions: click "Name"  |  set "Field" to "value"  |  choose "value" in "Field"
