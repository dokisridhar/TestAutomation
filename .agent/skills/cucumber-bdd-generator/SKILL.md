---
name: cucumber-bdd-generator
description: Rules and templates for writing declarative, business-readable Gherkin feature files for the applications under test (Oracle EBS, Oracle Fusion and other ERP systems). Use when creating, reviewing or refactoring .feature files and step wording.
---

> **ON HOLD:** AGENTS.md currently asks agents to look only for major technical roadblocks. The workflow, rules and checklists in this skill are not in force until AGENTS.md is rebuilt. Apply them only if the user asks.

# Cucumber BDD Generator (Enterprise ERP)

A feature file describes **what the business does and expects**, never how the UI is operated. Someone in the business should be able to sign it off without knowing that Selenium or SikuliX exist.

## 1. Golden rules
1. **Describe domain outcomes, not mechanics.** No clicks, keys, images, coordinates, waits, locators, tab counts or window handles.
2. **One behaviour per scenario.** A scenario tests a single business rule or flow, with 3–8 steps and exactly one `When` block.
3. **Third person, present tense.** Write "the buyer creates…", not "I click…".
4. **Given = state, When = action, Then = observable business result.** A `Then` checks an outcome, such as a status, a number, a message or a created document.
5. **No secrets or environment details.** Use roles ("a System Administrator"), never usernames, passwords or URLs.
6. **Reuse step wording.** Search the existing steps before inventing new ones, and keep one consistent vocabulary (§4).
7. **Parameterise business data** with `"quoted strings"`, `<outline>` examples or data tables, never hardcoded inside step definitions.

## 2. Mechanical vs declarative

| ❌ Mechanical (rejected) | ✅ Declarative (accepted) |
|---|---|
| When the user clicks the image "po_new.png" | When the buyer starts a new standard purchase order |
| And presses Tab 3 times and types "ACME" | And the buyer selects supplier "ACME Corp" |
| And presses Ctrl+S | And the buyer saves the purchase order |
| Then the status bar image is visible | Then the purchase order is saved with status "Incomplete" |
| Given the user opens https://ebs/OA_HTML/AppsLogin | Given the buyer is signed in to the application |
| When the user waits 10 seconds for Forms | When the buyer opens the Purchase Orders form |
| And the user clicks responsibility link | When the user selects the responsibility "Purchasing, Vision Operations (USA)" |

## 3. Templates

```gherkin
@Regression @PO
Feature: Standard purchase order creation
  As a buyer
  I want to raise standard purchase orders
  So that approved suppliers can deliver goods against a commitment

  Background:
    Given the buyer is signed in with the "Purchasing, Vision Operations (USA)" responsibility

  Scenario: Buyer saves a standard purchase order for an approved supplier
    When the buyer opens the Purchase Orders form
    And the buyer creates a standard purchase order for supplier "Advanced Network Devices"
    And the buyer adds a line for item "AS54888" with quantity 10
    And the buyer saves the purchase order
    Then the purchase order is saved with status "Incomplete"

  Scenario Outline: Buyer cannot save a purchase order without a required field
    When the buyer opens the Purchase Orders form
    And the buyer creates a standard purchase order without <missing field>
    And the buyer saves the purchase order
    Then the buyer is told that <missing field> is required

    Examples:
      | missing field |
      | a supplier    |
      | a ship-to     |
```

## 4. Shared vocabulary (reuse these phrases)

| Concept | Phrase |
|---------|--------|
| Sign in | `the user logs in with valid credentials` / `the <role> is signed in` |
| Responsibility | `the user selects the responsibility "<name>"` |
| Open a form | `launches the "<Menu > Path>" form` / `the <role> opens the <Form name> form` |
| Save | `the <role> saves the <document>` |
| Query | `the <role> finds the <document> "<number>"` |
| Outcome | `the <document> is saved with status "<status>"`, `the <role> is told that <message>` |

## 5. Tags
- Suite: `@Smoke` (fast, critical path), `@Regression`.
- Module: `@SysAdmin`, `@GL`, `@AP`, `@AR`, `@PO`, `@INV`, `@OM`, `@HR`, `@Mobile`.
- Special: `@selftest` (runs offline against `mock-oaf`; no live application), `@wip` (left out of the dry-run gate; never commit `@wip` to main).
- The default runner tag is `@Login`; select others with `-Dcucumber.filter.tags="@PO and not @wip"`.

## 6. Review checklist
- [ ] No UI mechanics (search for: click, press, tab, image, png, button, field, wait, seconds, xpath, css).
- [ ] Each scenario title states the business rule.
- [ ] `Then` steps check business-visible results.
- [ ] No credentials, URLs or instance names.
- [ ] Steps reuse the existing vocabulary, and new phrases are justified.
- [ ] `./mvnw test -Dcucumber.execution.dry-run=true -Dmaven.test.failure.ignore=false` passes once the glue code exists.
