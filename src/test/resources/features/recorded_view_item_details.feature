@recorded @wip @EBS @flow:view_item_details
Feature: view_item_details
  DRAFT generated from a recording. Review the wording, replace mechanical steps by business steps
  where you can, then remove @wip. Secrets are read from configuration, never from this file.

  Scenario: view_item_details
    Given the user navigates to the Oracle EBS login page
    When the user logs in with valid credentials
    Then the Oracle EBS Home Page should be displayed
    When the user selects "Purchasing, Vision Operations (USA)"
    And the user selects "Items"
    And the user selects "Master Items"
    # TODO: the Forms window was opened from the web page. Optionally replace the web clicks above by:
    #   When the user selects the responsibility "<responsibility>"
    #   And launches the "<menu > function>" form
    #   Then the Oracle Forms Navigator window should be active
    And the Oracle Forms window should be open
    And in Forms the user clicks the unnamed control at position 59,246 of the Forms window
    And in Forms the user enters "M1" in the "Find" field of "Organizations"
    And in Forms the user clicks the unnamed control at position 142,451 of the Forms window
    And in Forms the user chooses the menu "View > Query By Example > Enter" at positions "91,43;147,162;241,162" with shortcut "F11"
    And in Forms the user enters "AS18947" in the "Item Required" field of "Master Item (V1)"
    And in Forms the user chooses the menu "View > Query By Example > Run" at positions "91,43;147,162;240,188" with shortcut "Ctrl+F11"
    And in Forms the user clicks the unnamed control at position 264,319 of the Forms window
    And in Forms the user clicks the unnamed control at position 846,359 of the Forms window
    And in Forms the user clicks the unnamed control at position 280,249 of the Forms window
    And in Forms the user clicks the unnamed control at position 401,376 of the Forms window
    And in Forms the user clicks the unnamed control at position 938,237 of the Forms window
    And in Forms the user clicks "Order Management" at position 877,540 of the Forms window
    And in Forms the user clicks the unnamed control at position 641,379 of the Forms window
    And in Forms the user clicks the unnamed control at position 638,441 of the Forms window
    And in Forms the user clicks the unnamed control at position 645,523 of the Forms window
    And in Forms the user clicks the unnamed control at position 987,94 of the Forms window
    And in Forms the user clicks "File" at position 17,43 of the Forms window
    And in Forms the user clicks "Close Form" at position 103,328 of the Forms window
    And in Forms the user clicks the unnamed control at position 729,494 of the Forms window
