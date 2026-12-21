@selftest @EBS
Feature: Framework self-test against an offline OAF replica
  Proves the web layer, Forms launcher download, audit trail and reporting work
  without access to an Oracle EBS instance. Safe to run headless and in CI.

  Scenario: Web layer signs in, opens a responsibility and receives the Forms launcher
    Given the offline OAF mock login page is open
    When the user logs in with the self-test account
    Then the Oracle EBS Home Page should be displayed
    When the user selects the responsibility "System Administrator"
    And requests the "Profile > System" form without launching it
    Then the Oracle Forms launch file should be downloaded
    And every click should be captured in the audit trail
