@wip @EBS @pr_po_return @flow:create_new_pr_and_po_flow
Feature: create PR and PO, then return to an empty requisition
  DRAFT generated from a recording. Review the wording, replace mechanical steps by business steps
  where you can, then remove @wip. Secrets are read from configuration, never from this file.

  Scenario: create PR and PO, then return to an empty requisition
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
    And in Forms the user enters "AS54888" in the "Item" field of "Requisitions - [New]"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user enters "1" in the "Quantity Required" field of "Requisitions - [New]"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user enters "26-DEC-2027" in the "Need-By Required" field of "Requisitions - [New]"
    And in Forms the user presses "Tab"
    And in Forms the user enters "Advanced Network Devices" in the "Supplier" field of "Requisitions - [New]"
    And in Forms the user presses "Tab"
    And in Forms the user enters "SANTA CLARA-ERS" in the "Site" field of "Requisitions - [New]"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Commit"
    And in Forms the user captures the "Number" field of "Requisitions - [New]" as "requisition_number"
    And in Forms the user selects "Approve..." in "Forms main frame"
    And in Forms the user selects "OK" in "Forms main frame"
    And in Forms the user closes the "Requisitions" window
    Then the Forms window "Navigator" should be open
    And in Forms the user enters "3" in the "Functions tab page Functions tab page null" field of "Navigator - Purchasing, Vision Operations (USA)"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Tab"
    And in Forms the user presses "Backspace"
    Then the Forms window "Find Requisition Lines" should be open
    And in Forms the user enters "{requisition_number}" in the "Requisition" field of "Find Requisition Lines"
    And in Forms the user presses "Tab"
    And in Forms the user selects "Find" in "AutoCreate Documents"
    And in Forms the user selects "Automatic" in "AutoCreate Documents"
    And in Forms the user selects "Create" in "AutoCreate Documents"
    And in Forms the user captures the "Purchase Order Number" field of "AutoCreate to Purchase Orders" as "po_number"
    And in Forms the user captures the "Purchase Order Revision" field of "AutoCreate to Purchase Orders" as "po_revision"
    And in Forms the user selects "Approve..." in "AutoCreate to Purchase Orders"
    And in Forms the user selects "OK" in "Forms main frame"
    # Back to the Navigator. Confirm these window titles on the first live run.
    And in Forms the user closes the "AutoCreate to Purchase Orders" window
    And in Forms the user closes the "AutoCreate Documents" window
    Then the Forms window "Navigator" should be open
    # TODO: open Requisitions > Requisitions from the Navigator here (depends on this user's Navigator list)
    Then the Forms window "Requisitions - [New]" should be open
    And the "Item" field of "Requisitions - [New]" should be empty
    And the "Quantity Required" field of "Requisitions - [New]" should be empty
