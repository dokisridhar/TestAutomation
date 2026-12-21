@Smoke @Login @EBS
Feature: Oracle EBS Unified Authentication and Forms Launch

  Scenario: User logs into EBS OAF and launches the Forms Navigator
    Given the user navigates to the Oracle EBS login page
    When the user logs in with valid credentials
    Then the Oracle EBS Home Page should be displayed
    When the user selects the responsibility "System Administrator"
    And launches the "Profile > System" form
    Then the Oracle Forms Navigator window should be active
