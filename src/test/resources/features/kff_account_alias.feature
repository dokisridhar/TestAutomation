@wip @Forms @KFF
Feature: Key flexfield - enter an account through an alias and fill the segments

  # Verified live (22-Dec-2026) from "the Account Alias field is showing" on. Not yet run end to end from login:
  # the Journals window title carries a timestamp, and the Ctrl+L step needs a focused field (see notes).
  # Precondition: Enter Journals is open on a new journal, line 10, with the cursor in the Account field.

  Scenario: Account alias CASH, then the Department segment, then commit
    When in Forms the user presses "Ctrl+L"
    And in Forms the user enters "CASH" in the "Account Alias" field of "Forms main frame"
    And in Forms the user selects "OK" in "Forms main frame"
    # alias CASH fills Company 01, Account 1110, Sub-Account 0000, Product 000; Department stays empty and is required
    And in Forms the user enters "000" in the "Department" field of "Forms main frame"
    And in Forms the user selects "OK" in "Forms main frame"
    Then the Forms status bar should show no error
