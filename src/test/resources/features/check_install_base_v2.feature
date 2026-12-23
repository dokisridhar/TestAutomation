@wip @EBS @check_install_base
Feature: check_install_base

  Scenario: check_install_base
    Given the user navigates to the Oracle EBS login page
    And the user logs in with valid credentials
    And the Oracle EBS Home Page should be displayed
    And the user selects "Install Base User"
    And the user selects "Install Base User › Oracle Installed Base"
    And the user selects "Advanced Search"
    And the user enters "AS54888" in the "Item" field
    And the user selects "Search"
    And the page should show "Search Item Instances"
    And the user selects "Sentinel Standard Desktop"
    And the page should show "Item Instance Details"
    And the page should show "AS54888"
    And the user captures the "Item Instance" field as "item_instance"
    Then the user ends the EBS session
