@recorded @wip @EBS @flow:view_item_transactions
Feature: view_item_transactions
  DRAFT generated from a recording. Review the wording, replace mechanical steps by business steps
  where you can, then remove @wip. Secrets are read from configuration, never from this file.

  Scenario: view_item_transactions
    Given the user navigates to the Oracle EBS login page
    When the user logs in with valid credentials
    Then the Oracle EBS Home Page should be displayed
    When the user selects "Inventory, Vision Operations (USA)"
    And the user selects "Transactions"
    And the user selects "Material Transactions"
    # TODO: the Forms window was opened from the web page. Optionally replace the web clicks above by:
    #   When the user selects the responsibility "<responsibility>"
    #   And launches the "<menu > function>" form
    #   Then the Oracle Forms Navigator window should be active
    And the Oracle Forms window should be open
    And in Forms the user enters "m1" in the "" field of "Organizations"
    And in Forms the user clicks the unnamed control at position 312,179 of the Forms window

    # --- loop body, item AS18947: starts at the Item field of the Find window, ends back at the Find window ---
    When the user begins item "AS18947"
    And in Forms the user enters "AS18947" in the "ItemList of Values" field of "Find Material Transactions (M1)"
    And in Forms the user clicks the unnamed control at position 351,150 of the Forms window
    And in Forms the user clicks the unnamed control at position 351,150 of the Forms window
    And in Forms the user clears the field
    And in Forms the user presses "Tab"
    And in Forms the user clicks "Find" at position 764,585 of the Forms window
    And the user skips the rest of the item if the Forms status bar reports no data or an error
    And in Forms the user clicks the unnamed control at position 146,250 of the Forms window
    And in Forms the user clicks "Intransit" at position 207,148 of the Forms window
    And in Forms the user clicks "Reason" at position 289,150 of the Forms window
    And in Forms the user clicks "Transaction" at position 436,147 of the Forms window
    And in Forms the user clicks "ID Transaction" at position 562,157 of the Forms window
    And in Forms the user clicks "Consumption Advice" at position 701,138 of the Forms window
    And in Forms the user presses "F8"
    And the user finishes the item
    # --- loop body, item 75100006: starts at the Item field of the Find window, ends back at the Find window ---
    When the user begins item "75100006"
    And in Forms the user enters "75100006" in the "ItemList of Values" field of "Find Material Transactions (M1)"
    And in Forms the user clicks the unnamed control at position 351,150 of the Forms window
    And in Forms the user clicks the unnamed control at position 351,150 of the Forms window
    And in Forms the user clears the field
    And in Forms the user presses "Tab"
    And in Forms the user clicks "Find" at position 764,585 of the Forms window
    And the user skips the rest of the item if the Forms status bar reports no data or an error
    And in Forms the user clicks the unnamed control at position 146,250 of the Forms window
    And in Forms the user clicks "Intransit" at position 207,148 of the Forms window
    And in Forms the user clicks "Reason" at position 289,150 of the Forms window
    And in Forms the user clicks "Transaction" at position 436,147 of the Forms window
    And in Forms the user clicks "ID Transaction" at position 562,157 of the Forms window
    And in Forms the user clicks "Consumption Advice" at position 701,138 of the Forms window
    And in Forms the user presses "F8"
    And the user finishes the item
    # --- loop body, item 75100007: starts at the Item field of the Find window, ends back at the Find window ---
    When the user begins item "75100007"
    And in Forms the user enters "75100007" in the "ItemList of Values" field of "Find Material Transactions (M1)"
    And in Forms the user clicks the unnamed control at position 351,150 of the Forms window
    And in Forms the user clicks the unnamed control at position 351,150 of the Forms window
    And in Forms the user clears the field
    And in Forms the user presses "Tab"
    And in Forms the user clicks "Find" at position 764,585 of the Forms window
    And the user skips the rest of the item if the Forms status bar reports no data or an error
    And in Forms the user clicks the unnamed control at position 146,250 of the Forms window
    And in Forms the user clicks "Intransit" at position 207,148 of the Forms window
    And in Forms the user clicks "Reason" at position 289,150 of the Forms window
    And in Forms the user clicks "Transaction" at position 436,147 of the Forms window
    And in Forms the user clicks "ID Transaction" at position 562,157 of the Forms window
    And in Forms the user clicks "Consumption Advice" at position 701,138 of the Forms window
    And the user finishes the item
