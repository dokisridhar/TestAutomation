# Forms login & Navigator anchors

The PNG files in this folder are **captured from your EBS environment**. They are not shipped with the starter, because every instance has its own branding, look-and-feel, resolution and fonts.

| File | Required | What to crop |
|------|----------|--------------|
| `forms_window_anchor.png` | Yes | The Oracle Applications Forms window title bar or logo, top-left of the Forms MDI window. |
| `navigator_tree_anchor.png` | Yes | The "Navigator - <Responsibility>" window header, or the Navigator folder icon. |
| `find_profile_modal.png` | Yes (System Administrator > Profile > System) | The "Find System Profile Values" window header. |
| `status_bar_anchor.png` | Optional | The bottom-left Forms message/status area. |

## Capture workflow

Agents follow `.agent/skills/forms-pattern-matcher/SKILL.md`. In short:

1. Set the OS display scaling to **100%** and use the same resolution as the test machine.
2. Open the screen manually, then take a full screenshot:
   `scripts/desktop-helper.sh screenshot`
3. Find the crop box. An agent can analyze the screenshot for you.
4. Crop it into this folder and record its metadata in `../manifest.properties`:
   `scripts/desktop-helper.sh crop --in target/agent-screenshots/<file>.png --region x,y,w,h --name login/forms_window_anchor`
5. Confirm it matches the live screen:
   `scripts/desktop-helper.sh find src/test/resources/images/forms/login/forms_window_anchor.png`

## Crop rules

- Keep crops small and unique, about 20–120 px tall.
- Exclude anything dynamic: dates, user names, instance names, record counts.
- Include a stable text label or icon edge, not a flat colour area.
