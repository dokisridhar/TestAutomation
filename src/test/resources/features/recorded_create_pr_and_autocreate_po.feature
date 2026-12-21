@recorded @wip @EBS @flow:create_pr_and_autocreate_po
Feature: create_pr_and_autocreate_po
  DRAFT generated from a recording. Review the wording, replace mechanical steps by business steps
  where you can, then remove @wip. Secrets are read from configuration, never from this file.

  Scenario: create_pr_and_autocreate_po
    Given the user navigates to the Oracle EBS login page
    When the user logs in with valid credentials
    Then the Oracle EBS Home Page should be displayed
    When the user selects "Purchasing, Vision Operations (USA)"
    And the user selects "Purchasing, Vision Operations (USA) › Requisitions"
    And the user selects "Purchasing, Vision Operations (USA) › Requisitions › Requisitions"
    # TODO: the Forms window was opened from the web page. Optionally replace the web clicks above by:
    #   When the user selects the responsibility "<responsibility>"
    #   And launches the "<menu > function>" form
    #   Then the Oracle Forms Navigator window should be active
    And the Oracle Forms window should be open
    And in Forms the user clicks "ItemList of Values" at position 273,319 of the Forms window
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user enters "1" in the "Quantity Required" field of "Requisitions - [New]"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user enters "23-dec-2026" in the "Need-By RequiredList of Values" field of "Requisitions - [New]"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Ctrl+S"
    And in Forms the user clicks "Number" at position 204,147 of the Forms window
    And the user captures the focused field as "requisition_number"
    And in Forms the user clicks "Approve... alt A" at position 789,648 of the Forms window
    And in Forms the user clicks "OK alt O" at position 608,676 of the Forms window
    And in Forms the user clicks "x" at position 855,96 of the Forms window
    And in Forms the user clicks "itoCreate" at position 612,281 of the Forms window
    And in Forms the user clicks "BuyerList of Values" at position 668,160 of the Forms window
    And in Forms the user presses "Delete"
    And in Forms the user clicks "RequisitionList of Values" at position 272,188 of the Forms window
    And in Forms the user enters "15910" in the "RequisitionList of Values" field of "Find Requisition Lines"
    And in Forms the user presses "Tab"
    And in Forms the user clicks "Find alt i" at position 642,658 of the Forms window
    And in Forms the user clicks "Action" at position 563,513 of the Forms window
    And in Forms the user clicks "Document Type" at position 613,539 of the Forms window
    And in Forms the user clicks "Grouping" at position 631,567 of the Forms window
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Enter"
    And in Forms the user clicks "Category" at position 858,626 of the Forms window
    And in Forms the user clicks "Approved" at position 213,151 of the Forms window
    And the user captures the focused field as "purchase_order"
    And in Forms the user clicks "Shipments alt i" at position 896,743 of the Forms window
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user clicks "Category Required" at position 565,543 of the Forms window
    And in Forms the user clicks "Start Date" at position 533,566 of the Forms window
    And in Forms the user clicks "Description Required" at position 733,541 of the Forms window
    And in Forms the user clicks "OK ALT O" at position 704,567 of the Forms window
    And in Forms the user clicks "Contact" at position 919,163 of the Forms window
    And in Forms the user clicks "ar" at position 854,126 of the Forms window
    And in Forms the user clicks "Approve... alt A" at position 1038,745 of the Forms window
    And in Forms the user clicks "[  ]" at position 1064,625 of the Forms window
