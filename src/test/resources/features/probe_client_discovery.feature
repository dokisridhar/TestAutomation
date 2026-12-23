@probe @EBS
Feature: Client discovery probe
  Finds out which Java and launcher the Oracle Forms client uses and lets the framework learn its screen
  components. Needs a reachable EBS instance. Run it from the GUI ("Discover client") or with
  -Dcucumber.filter.tags=@probe. Everything it learns is stored in .ta-profile/ and used by later runs.

  Scenario: Discover the Forms client and learn its components
    Given the user navigates to the Oracle EBS login page
    When the user logs in with valid credentials
    Then the Oracle EBS Home Page should be displayed
    When the user selects the responsibility "System Administrator"
    And launches the "Profile > System" form
    Then the Oracle Forms Navigator window should be active
    And the Forms client environment is profiled
    And the Forms keyboard shortcuts are compared with the settings
