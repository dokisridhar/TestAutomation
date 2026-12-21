@Smoke @PO @EBS
Feature: Purchasing Item Search

  # Stage 1 (open): shared by every feature - login, responsibility, open the function
  Background:
    Given the user is signed in to EBS with responsibility "Purchasing, Vision Operations (USA)" and has opened the Forms function "Item Search"

  # Stage 2 (work): the only part that differs per feature
  Scenario: User searches items across organizations in one Forms session
    When selects organization "M1"
    Then the Item Search results should include "200-0065, 220-0640, 50:1 Oil"
    And changes organization to "D1"
    Then the Item Search results should include "50:1 Oil, AS18947, AS41001"
    And changes organization to "D2"
    Then the Item Search results should include "50:1 Oil, 75100001, 75100002"
    # Stage 3 (close): shared - exit Forms, log out of OAF
    And the user ends the EBS session
