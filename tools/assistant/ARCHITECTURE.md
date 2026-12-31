# Test Automation Assistant: architecture and details

There are two agents here, and both take the same task file:

- **`Assistant.java`** works from screenshots alone. It is described first.
- **`HybridAgent.java`** uses the project's Java Forms agent to do the work and the vision model as a reviewer. See
  [Hybrid agent](#hybrid-agent-forms-agent-first-vision-second), which includes a worked example.

## Vision-only agent

The vision agent drives an Oracle Forms window (EBS R12.2) from a plain-language task file. It sees Forms through
screenshots, decides with a local Ollama vision model, and acts with `java.awt.Robot` (real mouse and keyboard).
It does not use OCR or the project's Java Forms agent. It is a single-file Java program, separate from the Cucumber
framework.

## Files

| Path | Purpose |
|---|---|
| `Assistant.java` | The vision-only agent: loop, prompts, guards, screen, mouse, keyboard, progress window |
| `Demo.java` | Teach by doing: records a demonstration and drafts skills from it |
| `HybridAgent.java` | The hybrid agent. Reuses `Assistant.java` for the model, screen, keyboard and progress window |
| `shared/forms.md` | Forms knowledge given to the model: keys, working rules, how to open forms, window notes |
| `tasks/*.txt` | One plain-language task per file |
| `BusyProbe.java` | Diagnostic only: logs the Forms mouse cursor through the Java Forms agent |
| `target/assistant/<timestamp>/` | Output of each run: `run.log` and numbered screenshots |

## Running it

Run from the project root, with Ollama running and Forms open where the task expects it:

```sh
java -cp target/lib/gson-2.15.0.jar tools/assistant/Assistant.java \
     --pid <forms pid> tools/assistant/tasks/create-requisition.txt
```

| Option | Meaning | Default |
|---|---|---|
| `--pid` | Process id of the Forms client (required); `jps -l` shows it as `com.sun.javaws.Main` | none |
| `--model` | Ollama model with vision | `gemma4:31b-mlx` |
| `--width` | Width of the captured Forms area in points | 1025 |
| `--dry-run` | Plan and choose the first action, but do not perform it | off |

The captured area starts at x=0, y=28 and is 876 high. The Forms window must be there. The progress window opens
to its right. Do not use the mouse or keyboard during a run.

A written task names the skill to use on a `Skill: <name>` line; no skill is assumed. `OpenForms.java` without
`--responsibility` or `--menu` takes what was last chosen on the web page, and stops if there is none.

**A run of the requisition task creates a real requisition and submits it for approval.**

## Flow

```
task file + shared/forms.md
        |
   PLAN (once)          model: instruction -> numbered steps
        |
   first LOOK           model: where is the cursor?
        |
 +------v------------------------------------------------------------+
 | 1. DECIDE  model: skill, task, plan, history, screenshot          |
 |            -> one JSON action                                     |
 | 2. GUARDS  Java checks the action (see below)                     |
 | 3. LOCATE  model: target description -> box -> screen point       |  clicks and cells only
 | 4. ACT     Robot: keys, typing, clicks                            |
 | 5. WAIT    for a popup if one is expected, then for a still screen|
 | 6. LOOK    model: did it work, where is the cursor, popup, error? |
 +------+------------------------------------------------------------+
        +--> repeat until "done", a failure, Stop, or 70 actions
```

## Model calls

All calls go to `http://localhost:11434/api/chat` with temperature 0, a 16384-token context, thinking off and a
3-minute timeout.

| Call | When | Returns |
|---|---|---|
| Plan | Once | `{"steps":[...]}` |
| Decide | Every action | `step, why, action, key, target, text, header, column, row` |
| Locate | Before each click | `box_2d [ymin,xmin,ymax,xmax]` on a 0-1000 scale; the centre is clicked |
| Look | After each performed action (twice if no cursor is seen, because it blinks) | `window, area, field, value, ok, popup, error, observed` |
| Read values | `read` actions, before saving, after approval | The values asked for |

Decide leaves out the screenshot when the last look reported success, a known cursor field and no popup or error.
It always uses the screenshot for the first action and before accepting `done` or `ask`.

**Prompt order matters for speed.** The instructions, skill, task and plan form the system prompt, which does not
change during a run, so Ollama can reuse it from its cache. The history follows: the last 8 entries in full, older
successful ones cut to the action alone.

## Actions

| Action | What the program does |
|---|---|
| `key` | Presses a key or combination (`Tab`, `Ctrl+S`, `Ctrl+L`) |
| `type` | Clicks the header field or table cell first when given, then types. It presses Tab only to bring an off-screen column into view (up to 8 times) |
| `fill` | For fields with a list of values: click, type, Tab. The run stops if Forms rejects the value. For header and line fields it is treated as `type` |
| `pick` | Clicks a row in a list of values, then OK |
| `click`, `doubleclick` | Locates the target and clicks it |
| `menu` | Clicks each item of a path such as `File>Switch Responsibility` |
| `read` | Reads a value from the screen into the history |
| `ask` | Asks you in the progress window (waits up to 10 minutes) |
| `done` | Ends the run |

## Guards

These are enforced in Java, not left to the model.

- **Save:** before Ctrl+S or any save click or menu, you are shown what was typed and what the model sees as
  different, and must type `yes`.
- **Approve:** clicked at most once.
- **Repeats:** the same action three times within the last six asks you (Tab is exempt).
- **Tab:** more than 10 in a row is refused; more than 12 asks you.
- **Typing:** empty text is refused. While typing into the function list, typing stops if the active window changes.
- **Cursor:** clicking the header field that already has the cursor, or Next Block from the lines, is refused.
- **Focus:** Forms is brought to the front before every screenshot and input; if that fails, the run waits for you.

## Waiting

1. **Popup wait** (`awaitChange`): for `fill`, `pick`, `menu`, `doubleclick`, Ctrl+L, Ctrl+S, Ctrl+F11, F4, Enter,
   Esc, and clicks on OK, Approve, Find, Save, Cancel, Yes or No. Waits up to 5 s for the screen to differ from how
   it was before the action.
2. **Settle** (`settle`): waits 400 ms, then compares screenshots every 300 ms until two comparisons in a row show
   no change (about 14 s at most).

Both compare every 4th pixel in each direction; fewer than 20 changed samples counts as unchanged. A screen that
is still while Forms is working can be mistaken for finished.

### Rules for `HybridAgent`

- **After a value is entered** (`defaulted`): Forms can start defaulting late, so it waits until the snapshot has not
  changed, with no wait cursor, for `assistant.defaulting.quiet.millis` (1500; 30 s at most).
- **Window identity** (`follow`): a window whose agent id (`WINDOWS` command) is known is the same window. Without
  that, names decide: Forms adds text before or after a title as a record fills or is queried. A new
  title that keeps the name (the part before " - ") of a known window that is gone is that window. Names listed under
  "Windows of this form" in a skill's notes are accepted too; a person adds one when the agent is unsure.
- **When Forms objects** (`objected`): the model reviews and corrects first, unattended too.

### Busy cursor (under investigation)

Forms changes the mouse cursor while busy, which would be a better signal than the screen. Robot screenshots do
not include the pointer, so it has to be read inside the Forms JVM. The Forms agent has a read-only `CURSOR` command
for this (`FormsAgentClient.cursors()`). `HybridAgent` uses it (below); `Assistant` does **not** yet. To test it, run the probe and save a
record while it watches:

```sh
./mvnw -q compile
java -cp "target/classes:src/test/resources:target/lib/*" tools/assistant/BusyProbe.java 90
```

A Forms client keeps the first agent build it loaded. After changing the agent, restart Forms.

## Performance

Measured on an Apple M5 Pro with 64 GB, one requisition run each with `gemma4:31b-mlx`, before and after the
history and wait changes. Each run prints its own breakdown at the end of `run.log`.

| Activity | Before (24 actions) | After (17 actions) |
|---|---|---|
| Choosing the next action | 119 s | 84 s |
| Checking the result | 95 s | 57 s |
| Waiting for the screen or a popup | 87 s | 47 s |
| Finding where to click | 44 s | 30 s |
| Waiting for the person's answer | 3 s | 59 s |
| Typing, planning, reading values, other | 62 s | 88 s |
| **Total** | **410 s** | **365 s** |

`gemma4:26b-mlx` replies faster but failed the requisition task: it lost track of the form during line entry.

## Limitations

- The window position and size are fixed (see Running it).
- Locating targets depends on the model; columns scrolled out of view cost extra calls.
- Verification is by the model reading the screen, so a misread can pass.
- Built and used on macOS. The Windows paths (window switching in `WindowFront`, browser location, `*.cmd` scripts) have not been run on Windows yet.

## Possible next steps

- Use the busy cursor in the wait. A save showed `Wait Cursor` for about 1.2 s.
- Merge Look and Decide into one call.
- Replay a successful run's actions without asking the model for each.

## Hybrid agent: Forms agent first, vision second

The model plans once. The Java Forms agent finds, fills and reads back the fields. The model looks at the screen only
when a step fails. No OCR is used.

```
task file + shared/forms.md + window, field and button names from the Forms agent
        |
   PLAN (once)            model, text only -> list of steps
        |
 +------v---------------------------------------------+
 | DO the step          Java, through the Forms agent |
 | CHECK it             read the value back           |
 +------+-----------------------------+---------------+
        | ok: next step               | failed
        |                    REVIEW   model: screenshot + field list
        |                             -> corrected steps, or one thing for you to do
        +-----------------------------+
```

### Running it

Run from the project root after `./mvnw compile`, with Ollama running, Forms open and
`forms.agent.enabled=true`. Launching it needs JDK 22 or later, because it compiles `Assistant.java` along with it.

```sh
java -cp "target/classes:src/test/resources:target/lib/*" tools/assistant/HybridAgent.java \
     --pid <forms pid> tools/assistant/tasks/create-requisition.txt
```

| Option | Meaning |
|---|---|
| `--pid` | Process id of the Forms client (required) |
| `--model` | Ollama model with vision (default `gemma4:31b-mlx`) |
| `--dry-run` | Plan and show where each field is, but do nothing |
| `--no-save` | Stop before saving or approving |
| `--no-approve` | Stop before approving |
| `--yes-save` | Save without asking |

**Without `--no-save` or `--no-approve`, the requisition task creates a real requisition and submits it for approval.**

The window position and size come from the Forms agent, so no `--width` is needed. Each run writes `run.log` and any
review screenshots to `target/assistant/hybrid-<timestamp>/`.

### Screenshots and the vision summary

Each value is pictured as it is typed, while its field has the cursor, so a field that later scrolls out of view is
still covered (`Shots.java`). After the last action the fields are cut out of their pictures, put on numbered sheets of
ten, and the model reads them without being told what was entered. The result is a `[VISION SUMMARY]` in the log:
how many read as entered, what differs, and what was not checked. It never pauses or fails a run; the save
confirmation shows the values the agent reads, not the model's opinion.

Every picture is kept in the run folder under `.ta-profile/assistant-runs/` and named by a `SHOT` line in the log, which
the page shows as a link (also under Run history). The pictures show business data.

Separately, before a save, an approval or a creating click, the Forms agent reads every entered supplier, quantity and
price again (`[AGENT CHECK]`, no model involved). A different value stops the run without saving. A field no longer on
screen, for example on another tab, is named in the log and does not stop it.

**Use AI** at the top of the page turns model calls off, even with the server running (`--no-ai` for the run programs
the page starts; opening Forms is an exception, see [AI: what is marked and what changes when it is
off](#ai-what-is-marked-and-what-changes-when-it-is-off)). Read my request is then disabled, and a new Forms skill is
drafted by **Draft without AI**: every field of the form is listed, to be cut down by hand. A web skill cannot be
drafted without the model.

When AI is off or the model server does not answer, the run does without the summary, the status bar messages that have no code, the review of a
failed step and finding a button by sight. Message boxes are still seen by the agent. Planning from a typed
instruction still needs the model.

### How the plan is made

One model call, with no screenshot. It is given:

| Input | What it contributes |
|---|---|
| The task file | What to do and which values to enter |
| `shared/forms.md` | Forms knowledge: keys, opening a function, the Requisitions window |
| The step types below | The only things a plan may contain |
| Window, field and button names from the Forms agent (no values) | Names to use for what is already open |

The plan says what to do, not how: it has no Tabs, clicks or coordinates. A form that is not open yet has no names
to offer, so the model takes them from the task and the skill, and they can differ between runs (`Description` or
`Header Description`, `Supplier Site` for the field Forms calls `Site`). The program matches them to the real fields.

### Steps and who does them

| Step | What the program does |
|---|---|
| `open` | `Ctrl+L`, replaces the `%` in the Find box with the function name; clicks Find and OK if the form does not open by itself |
| `set` | Moves to the field, clears it, types through the agent, presses Tab, reads the value back. Skipped if the value is already there |
| `click` | Clicks where the agent reports the button; vision locates it only if the agent has none by that name |
| `key`, `menu` | Real keyboard; the agent triggers menu entries |
| `read` | Reads the value from the agent |
| `save` | Lists the values the agent reads, asks for `yes`, presses `Ctrl+S`, reads the Number |
| `approve` | Clicks Approve and OK once, then checks that the form has cleared |

With the default configuration, typing goes through the agent (`forms.agent.act.type=true`), while clicks and keys use
the real mouse and keyboard at the positions the agent reports.

Two things the program has to handle itself:

- **Table columns** are reached with Tab along the row, checking the cursor after each press. The agent reports a column
  as inside its window even when the lines area hides it, so a click there can miss.
- **Field names** are matched in the front window first. The Navigator behind also has a `Description` field.

A date read back with a midnight time (`30-DEC-2026 00:00:00`) counts as equal to the date.

### Review and guards

- **Failures end the run; it does not ask.** Any error stops the run at once and is reported. Message boxes are drawn inside
  the Forms main frame, so they are found by their buttons and message text in the agent's snapshot, and closed with OK (alert)
  or Cancel (list). The agent reports the status bar, and a message with a code is judged by rule. One without a code is taken
  from the screen and read by the model, only when something is written on it. FRM-, APP- and ORA- codes other than progress messages are errors. A step the program itself could not do gets up to two
  corrections from vision, then ends the run. The page offers Resume (runs again; fields that hold their value are skipped)
  or Abort. A failed save or approval cannot be resumed.
- The reviewer cannot add a save or approve step.
- A save asks first unless `--yes-save` is given. Approve has no question of its own and is clicked at most once.
- A run stops after 60 steps.

### Example: create and approve a requisition

Run on 26-Dec-2026 against EBS R12.2 (Vision Operations) with `--yes-save`, starting at the Navigator.

Task ([tasks/create-requisition.txt](tasks/create-requisition.txt)): open Requisitions; enter a header description;
on line 1 an item, quantity and need-by date; a supplier and site; save, read the Number and approve.

| # | Planned step | Done by | Time |
|---|---|---|---|
| - | Plan | Model | 3 s |
| 1 | `open Requisitions` | Agent, `Ctrl+L` by keyboard | 14.3 s |
| 2 | `set Description = "test vision"` | Click, then agent typed | 2.2 s |
| 3 | `set Item (line 1) = "AS54888"` | Tab x2, agent typed | 3.0 s |
| 4 | `set Quantity (line 1) = "1"` | Tab x4, agent typed | 4.4 s |
| 5 | `set Need-By (line 1) = "30-DEC-2026"` | Tab x1, agent typed | 2.4 s |
| 6 | `set Supplier (line 1) = "Advanced Network Devices"` | Click, then agent typed | 2.2 s |
| 7 | `set Supplier Site (line 1) = "SANTA CLARA-ERS"` | Agent typed | 1.2 s |
| 8 | `save` | `Ctrl+S` by keyboard | 1.7 s |
| 9 | `read Number` | Agent (15936) | 0 s |
| 10 | `approve` | Agent located Approve and OK, real clicks | 4.5 s |

Total 40 s, with no model review. The requisition saved as 15936 and the form cleared to a blank requisition, which is
what the program takes as approved.

The Tab counts in steps 4 and 5 are the presses added after the one that follows typing, so Item to Quantity is 5 Tabs
and Quantity to Need-By is 2, the same as in the recorded feature `recorded_create_new_pr_and_po_flow_v8.feature`.

The vision-only agent's last measured run of this task took 365 s, including 59 s waiting for answers.

### Limitations

- One clean end-to-end run so far, of this task only. Lines after the first have not been tried.
- A column more than 14 Tabs away is not reached.
- The reviewer can misjudge a navigation problem: it has retried the same step when the cause was in the program.
- When there is no room beside the Forms window, the progress window starts minimized and opens only to ask a question.
- Windows: untried, as for the vision-only agent.

### Reviewer limits and learned fixes

The reviewer (`Review.java`) may only click a tab or close a message, press a navigation key, show the Navigator, or
repeat the failed step or a value already entered. One step outside that rejects its whole answer. It is told what it
has tried, and the same proposal twice ends the attempt.

When a correction works, the program offers to keep it under `## Learned fixes` in the skill's notes (`Fixes.java`).
The next time that step fails, it is applied without the model. Only navigation is kept. In unattended and workflow
runs the log prints the entry instead of asking.

### Model answers

Most calls send a JSON Schema (`Schema.java`), so step types, button names and choices are limited to those listed.
Reading a request into values uses plain JSON: with a schema, `gemma4:31b-mlx` repeated characters inside a value
until the reply limit. A reply cut off at the limit is refused. This model ignores `num_ctx`.

### Checking a change or another model

`SelfTest.java` checks the rules that need no model. `Eval.java` sends `samples.json` and `eval/cases.json` to the
model and reports what it got right. Neither touches EBS. Both state their command at the top of the file.

## A Forms button that opens a web page

`WebHandoff.java` knows no particular page. A skill field with `"type": "page"` describes one, and a new page needs only
such an entry:

| Key | Meaning |
|---|---|
| `label` | The Forms button that opens the page |
| `then` | What is always done after the value, for example `click Finish` |
| `expand` | A link that unfolds the page, when it has one |
| `cursor`, `cursorTab` | Where the cursor goes first (default: the line's first field) |
| `rowBy` | For a record already open: the column that finds the line |

The value says what to do there: `CM54321` (tick that row), `CM13139 x2`, `-CM41020`, `Label=value`, `click Next`, or
`defaults`. On a line field it runs after all lines are entered, from the bottom up. A skill whose **header** has a page
field (`configure-order-line`) works on the record already open.

The run attaches to the Chrome on port 9333, waits for the page, and does the value and then `then`. No button is
special: after any click a Yes/No question is answered **No** and an Error box is read, and the person is asked what else
to do before it is clicked again. A missing option, box or button asks too. When the actions end with the page still open
and nothing says it is done, the person says what next. Unattended runs fail at each of these. Back in Forms it waits out
the "please wait" box and looks for each ticked name in the cursor's column. It does not run with `--no-save`, and is not
retried after a failure; the page is left open.

**Sending a file.** The step `upload "/path" from "Open Document..." and answer "Yes"` clicks the Forms button, chooses
the file on the page that opens, presses Submit, answers Forms only once the page has taken the file, and looks for the
file name on each tab of the window. Forms hands its link to the computer's default browser, which can be the person's
own. On macOS the address is then read from that browser's address bar (Chrome or Edge, addresses of the application's
host only) and opened in the assistant's. Elsewhere the page has to open in the assistant's browser.

Handled controls: table rows with a checkbox or radio button, labelled boxes and lists, buttons and links. A page built
of other controls (pop-up value lists, drag and drop) needs that control added to `WebHandoff.java`, once for all pages.

On OAF pages the outcome is read the way the framework reads it (`PageMessage`, `PageSettle`): a Confirmation box, a
closed tab, or the last button being gone ends the step. A Yes/No question is answered No unless the field says
`"answer": "Yes"`. Search (LOV) popups and table cells labelled only by a column heading are not handled.

**A button pressed after saving** (for example Book Order) is a header field of type `button`: `label` is the Forms
button, `done` is what a message or the Status field shows once it has worked. It runs only when the request asks,
never with `--no-save`, and is never pressed twice.

## Link to the test framework

`FrameworkLink.java`. The framework's folders are only read.

- **Export** (History > Export to framework). A run keeps what each successful step did in `actions.jsonl` beside its log. The export turns that into a `.feature` file in the framework's step phrases, zipped so that the control panel's Import takes it. Only finished Forms runs made with this version can be exported. Lines the framework has no step for (a field value check, a web page, a click found by sight) become comments and are listed, and tab switches are marked to be checked. The file is tagged `@wip`.
- **Import** (no tab in the page for now; `/api/features`, `/api/import`, `/api/import-run`). A feature of the framework, or an uploaded one, becomes steps that `HybridAgent --plan` runs without planning by a model. Cursor-only key presses are dropped because the agent finds each field itself. Lines it cannot do are listed, and then the scenario can only be checked or filled. Later lines of a table, scenario outlines, position clicks, secrets and web steps after Forms are not supported.

**Audit report** (History > Audit report, `Report.java`). One HTML file for a run or a workflow's runs: who ran it, when and against what, the request, each step passed or failed with its screenshots, the records created, the tester's verdict and the run log. It is made from the run's folder; runs made before the `Run by:` line was logged show that as not recorded. The video is not included.

## Namespaces

Skill and workflow files are JSON-LD (W3C). `context.jsonld` declares the prefixes `skill:` and `workflow:`. A
definition names itself with `"@id"` (`skill:<name>` or `workflow:<name>`) and `"@type"` (`Skill` or `Workflow`), and a
workflow step names what it runs in `"ref"`. `samples.json` and the model's task list use the same prefixed names. A
name in the wrong namespace is reported and that workflow does not run. The page and the commands use the bare name.
The program reads the files as plain JSON; rewriting them with a JSON-LD tool could reorder form fields, and the order
matters for the steps.

## Test Automation Assistant (web page, AgentGui)

Run from the project root after `mvn compile`, then open the address it prints. It listens on this computer only, and the address carries a token that changes each start.

```
java -cp "target/classes:src/test/resources:target/lib/*" tools/assistant/AgentGui.java
```

```
your words -> model: values only -> you check them -> skills/requisitions.json: steps in form order -> HybridAgent --plan
```

| File | Purpose |
|---|---|
| `AgentGui.java` | Local server: reads the request with the model, builds the steps, starts the hybrid agent, relays questions and Stop |
| `gui.html` | The page |
| `skills/requisitions.json` | Field dictionary: value names, field labels, the words people use, and what is required. Its order is the fill order |

The model never names a field or orders a step. "Check only" types nothing; "Fill, do not save" is the default.

**Saved plans.** After a run the page asks whether it did what was wanted; a yes keeps the request as a verified sample (`Verified.java`). The **Saved plans** tab lists these, and **Run** there loads the plan on the Run page and presses Run in the chosen mode, so the question before saving still comes. It stops without running when the skill has changed, a date is in the past or the values have a problem.

Limits: only Requisitions is set up; a new form needs a dictionary and, at present, a change to `AgentGui.dictionary()`; more than one line has not been tried on the live form.

## How a request finds its skill

A skill here belongs to this program. It is not a skill of a coding assistant: the `.json` is read by the program, and
the `.md` notes are put into its model's prompt.

**Typed on the Run page**, in this order:

1. A saved, verified request with the same wording is reused and the model is not asked (`AgentGui.verified`), unless
   its skill has changed since.
2. Otherwise one model call (`AgentGui.understand`) is given every skill and workflow: its `about` line and its value
   names with their aliases. The `.md` notes are not part of this call.
3. The model answers with **one** name, or `none`. There is no score, keyword match or ranking in the code, which only
   checks that the name exists. The model is told that a task fits only when it does the same thing to the same kind of
   record, never to pick the nearest one, and to prefer a workflow that covers a whole chain of documents.
4. For a workflow, a second call reads the values of each step (`partValues`).

**Partial fit**, when a skill is picked but does not match the request exactly:

| Case | What happens |
|---|---|
| A required value is missing | The page asks for it before the values are used |
| A value is vague ("a few") | The page asks, offering choices. Single skills only, not workflows |
| An optional value is missing | It is left empty and its step is not run |
| A detail has no field in the skill | Listed as "Will be left out". This relies on the model reporting it |
| No skill fits | Nothing runs; the Teach page opens to teach one |

**Several skills could fit.** The person is not asked to choose between them.

- Skills that sound alike (purchase order, blanket purchase order, AutoCreate) are told apart by the model from their
  `about` lines and value names. If it picks the wrong one, improve those in the `.json`.
- A chain of documents needs a workflow in `workflows/`. The model does not combine skills on its own.
- Two unrelated tasks in one request get at most one of them. The other may show under "Will be left out", but nothing
  in the code guarantees it, so give one task per request.

**Written task files** (`HybridAgent --task-file`) are not matched at all. The first `Skill: <name>` line names the
skill. With no such line, or a name that does not exist, only `shared/forms.md` is used.

With **Use AI** off, the person picks the skill in Fill in by hand.

## Teach by doing

**Teach > Start recording** records one demonstration and **Stop and draft** turns it into skills (`Demo.java`). Forms is
recorded through the Forms agent and the web pages through the Chrome on port 9333, with the framework's own recorders.
A skill keeps where the person ended up: a corrected value, a cleared record (F5 to F8) and searches in lists of values
are left out and listed. Approve is never a step; it only marks that approval is allowed. Each record made is a skill, and
a later one that enters a number shown by an earlier one takes it through a workflow. A web page opened by a Forms button
becomes a `page` field. A value picked from a Forms list of values is read from the field when the list closes, and a
run types it into the field, taking the exact entry if a list opens. Error boxes (and errors and warnings on web pages)
are listed with the draft and written to the skill's notes. Status bar messages are not read.

## Skills, run history and timing

- **One skill per transaction.** `skills/<id>.json` lists the values (in the order they are entered) and `skills/<id>.md` holds notes about that form. `shared/forms.md` is the general part, read for every task.
- **Optional keys.** `before` and `after` in the dictionary are extra steps (`click`, `key`, `menu`, `open`) run before and after the fields. `number` is the field that holds the record's number; `record` is what is created.
- **No skill.** The model answers "none" and nothing runs. The page can draft a skill from a function name or from the open form; the person checks it and saves it.
- **Switching forms.** With another form in front, the Navigator is shown with View > Show Navigator. A "save changes?" question is never answered by the program: a run stops and can be resumed; teaching a skill waits for the person.
- **Saved record.** A run stops if the form already shows a record number, so it is not typed over.
- **History.** Logs are in `.ta-profile/assistant-runs/` (git-ignored, survives `mvn clean`). They include the values entered. The page builds its timing view from them.
- **App.** `tools/assistant/gui.sh start|stop|restart|status`; on Windows `tools\assistant\gui.cmd` and `gui.cmd stop`.

## Flows: several transactions in one run

A step of a workflow may name another workflow. When the files are loaded its steps take that step's place, so a run, the step list and Resume see only skills, and an edit to the linked workflow reaches every flow that uses it. In the file that links it, `2.3.number` is the number from step 3 of the workflow at step 2, and `"to": "1.header.po"` fills a field of its step 1. `end` and `wait` on the link apply to its last step. A workflow cannot contain itself.

A workflow is a file in `workflows/`, with its notes beside it. No code is needed for a new one. See `workflows/requisition-to-autocreate-po.json`.

| Key | Meaning |
|---|---|
| `uses` | The skill that supplies the fields of the first record |
| `about` | What the whole chain does; the model matches requests against it |
| `finish` | What the first record needs before the chain goes on: `approve` (default) or `save` |
| `approve` | `true` to offer "Fill, save and approve" |
| `capture` | Name under which the first record's number is kept |
| `then` | The steps that follow |

Steps in `then` (`{name}` in any text is replaced by a captured, asked or header value):

| Step | Parts |
|---|---|
| `open` | `name` (function), `window` (title expected in front, if it differs) |
| `set` | `field`, `line`, `value` |
| `click` | `target` |
| `key` | `key` |
| `menu` | `path` |
| `selectall` | `window`: ticks every "Select Line" box |
| `read` | `field`, `as` (keeps the value) |
| `wait` | `seconds` |
| `ask` | `question`, `as`: asks the person during the run, or pauses for work done by hand |
| `save`, `approve` | `number` (field holding the record's number), `record` |

## Unattended runs

```sh
tools/assistant/run-unattended.sh forms --yes-save task.txt
tools/assistant/run-unattended.sh web plan.json
tools\assistant\run-unattended.cmd forms --yes-save task.txt   (Windows)
```

`run-unattended.sh` without arguments lists the options. It checks that the screen is unlocked and Ollama answers (Forms only), keeps the Mac awake, opens Forms unless `--pid` is given, and runs the agent with `--unattended`.

With `--unattended`, `HybridAgent` never asks. Whatever would have asked ends the run: a failed step that vision cannot correct, a save without `--yes-save`, a value that vision reads differently before saving, a list with no value to pick, an `ask` step, and a Forms window that stays behind after three tries.

`HybridAgent` exit codes, with or without the option: 0 done (including a stop asked for by `--no-save` or `--no-approve`), 1 failed, 2 stopped, 3 approval not confirmed. A failed run can leave a saved record behind, so read the log before running it again.

The script runs one task file, not a workflow from `workflows/`; those are still started from the web page.

The web page has the same option as a tick box beside Run, for single runs and workflows.

## AI: what is marked and what changes when it is off

"AI" here means the local Ollama model. This section was written from the code on 31-Dec-2026; the AI-off behaviour has
not been run end to end against EBS.

### What is marked as coming from the model

There is no single marker. Model output is labelled in some places, mostly in words, and not in others.

| Where | How it is marked |
|---|---|
| Top of the page | A chip with the model's name, next to **Use AI** |
| Run log and Run page | `N model reviews` list, each line green, blue or orange; `[VISION SUMMARY]` lines |
| History, who did each step | Badges `VISION`, `AGENT, VISION FIX` and `VISION REVIEW` |
| Audit report | A "Checks by the model" list, when there were any |
| Skill review | Each issue found by the model starts with `AI:` |
| AI feedback on a run | "From *model*, reading the run log. Check it before acting on it." |
| Sample request | "Sample request worded by the model"; only the sentence is the model's, the values come from saved samples |
| Name not found during a run | "The model suggests the first: ..." in the question |

Not marked:

- **Values read from a typed request.** On Check values they look the same as values typed by hand. Only the wait
  message ("Reading your request with the model") and "Read in N s" show where they came from.
- **A drafted web skill**, and a Forms skill drafted with AI on: the draft says "Check it", not that the model wrote it.
- **A name the model suggested, once picked.** The log says the name was corrected, not that the model suggested it,
  and the suggestion is not counted in the model reviews.
- **Saved samples, saved plans and the audit report** do not record whether the values were read by the model, or
  whether AI was on for the run.

### What changes when Use AI is off

The model never fills fields or orders the steps of a run started from the page: the Java Forms agent does that from
the skill, with AI on or off. Fill in by hand, samples, saved plans, data files, workflows, checks before saving
(`[AGENT CHECK]`), message boxes, History, export and the audit report do not use the model.

| Area | With AI off |
|---|---|
| Read my request (and ⌘/Ctrl+Enter) | Disabled. Use Fill in by hand, a sample or a saved plan. A typed sentence that matches a verified request is also not loaded this way, although that needs no model |
| Sample request | The program writes the sentence; the values are the same |
| Vision summary after a run | Skipped, so entered values are not checked a second time from pictures |
| Status bar | Messages with a code are still read, by the agent. One without a code is not read |
| A failed step | No review or automatic correction; you get the choices to pick from, and an unattended run fails. Learned fixes still apply |
| A button the agent cannot find | Not located by sight; the step fails |
| A value cut off in its field | Not opened in the editor to picture the whole value |
| A name with no match (responsibility, menu) | You pick from the closest names, with no model suggestion |
| A failed step on a web page | No suggested name; the step fails |
| Teach, Forms | Draft without AI lists every field. Record a demonstration does not use the model |
| Teach, web page | Record it instead (Teach > Start recording), which needs no model. Only drafting from a typed example request stops with "AI is turned off" |
| Skill review on save | Built-in checks only; the page says so |
| AI feedback on a run | Not asked for automatically. The button reports that AI is off, unless an earlier answer was kept |

**The status bar.** The agent reports it as `STATUS` lines, read from the items the status bar paints. A message with a
code (FRM-, APP-, ORA-) is judged by rule with AI on or off. A message with no code still needs the model. A Forms
client that was already open keeps the older agent until Forms is restarted. Reading the lines was checked on a live Requisitions window on 31-Dec-2026; a run
stopping on a coded message has not been tried.

The same run-time rows apply when AI is on but the model server does not answer. Read my request then fails with an
error instead of being disabled.

The switch takes effect for the next run. A run already going keeps the setting it started with.

### Where the switch is not honoured

- **Opening Forms.** `AgentGui.opener` starts `OpenForms.java` without the setting. If the Forms window has not appeared
  after `assistant.prompt.after.seconds` (20), it sends a screenshot of the whole screen to the local model to find a
  Java security prompt, even with AI off. To fix: pass the setting to `OpenForms.java` and have it skip that look; a
  Java prompt the stored images do not match then has to be accepted by hand.
- **Command line.** The switch belongs to the page. `HybridAgent.java` and `WebTask.java` started by hand use the model
  unless given `--no-ai`. `run-unattended.sh` and `.cmd` do not accept `--no-ai`, and for Forms they stop as not ready
  when Ollama does not answer. `Assistant.java` (vision-only) and `Eval.java` cannot work without the model.

## What the Forms agent does not report: `Inspect.java`

The snapshot lists only the component types the agent knows by class name. `Inspect.java` asks the agent (version 13,
`INSPECT`) for everything on screen, including items a component paints itself, tooltips, read-only state and what is
scrolled out of sight, and prints what the snapshot leaves out. It is read-only, prints no field values and saves
nothing. A Forms client keeps the agent it first loaded, so reopen Forms after the agent is rebuilt.

```
java -cp 'target/classes:src/test/resources:target/lib/*' tools/assistant/Inspect.java
```

Run once on a live Sales Orders lines screen. It only reports: acting on the items it finds is not built.

Agent version 14 adds, for painted controls: `TOOLS` lists toolbar buttons (named by label, else help text) and the
entries of lists the snapshot leaves out, and a `CLICK` that matches no component presses the only one of that name (a
list entry is double-clicked). The assistant's click step uses it. A search box whose accessible name is a whole
instruction plus its label is now called by the label; the long name still works. Version 15 fixes `TOOLS`, which answered nothing in 14 (a nested class that was not packaged into Forms), and adds
recording: a press on a toolbar button or list entry is recorded by name and written as `in Forms the user presses the
toolbar button "..."` or `in Forms the user opens the list entry "..."` (double click), replayed by `pressNamed` in the
feature run and the step replay; the assistant's draft takes either as a click by name. Not yet run on a live form.

Version 16 reads any titled `LWWindow` as a window. Before it, a descriptive flexfield pop-up (`FlexWindow`) was not
one: its title was read as a label and its fields and buttons belonged to the whole Forms screen. Not yet run on a live
pop-up.
Scrolled-out fields are still listed like visible ones.

Version 17 reads trees (`oracle.ewt.dTree.DTree`) and grids (`oracle.ewt.grid.Grid`) as `TREE` and `CELL` lines of the
snapshot. A tree line's name is its path (`Contract Groups > Service`), only open branches are listed; a cell's name is
its column, its text the value, its role `row N`. `CLICK @tree` and `CLICK @cell` select, open, expand or collapse one
(the click index says which; more than one match presses nothing). A grid row out of sight is scrolled into view; when the named column is out of sight to the side, the row is pressed through a cell in sight (from version 18). A
recording writes `in Forms the user expands the tree entry "..."`, `... selects the grid row where "Column" is "value"`
or, when the value repeats or is empty, `... selects row 3 of the grid column "Column"`; the assistant's draft writes a
click step such as `expand tree entry Service`. Cells are recognised by the grid's English wording (`Row N Cell value`).
A press within 18 px left of a branch's entry is on its expand button and recorded as expand or collapse (from
version 19; version 17 looked inside the entry and recorded an unnamed click).
On the Contracts LaunchPad, reading, expanding and collapsing a branch and selecting a row by number worked (version
17); a real mouse click on a grid cell was recorded by column and value. Opening by double click and replaying a press by
value have not been tried.
Up to 20,000 cells or entries of one grid or tree are read (from version 20; the earlier 3,000 cut a LaunchPad grid of
104 rows and 29 columns short).
Version 21: a control under another canvas or tab panel is hidden and is no longer listed, typed into or clicked (Forms
stacks whole tab panels, and only skipping covered canvases of one parent let the pages underneath through). A field
Forms does not let you edit has ` read-only` at the end of its role; it is still reported as enabled.
Opening a row by double click was tried live with version 21. Version 22: a field scrolled sideways out of a page that
another page covers is hidden too. Version 22 brought the point to the canvas's edge, where a grid's scrollbar lies over
it, and so also dropped fields scrolled out of the page on screen; version 23 brings it to the canvas's middle. A field
scrolled out of the page on screen stays listed. When two columns have one heading side by side (Bill To and Ship To `Location`), the
assistant takes the left one and counts lines down it.

Forms sets `java.awt.syncLWRequests`, so a cursor move leaves the old field at once while holding the AWT tree lock; a
list or message opened there then deadlocks the client (seen when typing left the attachment Category). Version 25 has
the flag off while the agent acts, types only once the cursor has reached the field, and answers with an error when
something else took it.
