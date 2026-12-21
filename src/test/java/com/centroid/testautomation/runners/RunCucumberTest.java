package com.centroid.testautomation.runners;

import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.IncludeEngines;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

import static io.cucumber.junit.platform.engine.Constants.GLUE_PROPERTY_NAME;
import static io.cucumber.junit.platform.engine.Constants.PLUGIN_PROPERTY_NAME;

/**
 * Single JUnit Platform entry point for the Cucumber features (run by Surefire). Defaults to {@code @Smoke};
 * override at run time with {@code -Dcucumber.filter.tags="@selftest"}. JSON output feeds
 * {@code ModernHtmlReportGenerator} built by {@code ./mvnw verify} into {@code target/cucumber-html-reports/}.
 */
@Suite(failIfNoTests = false)
@IncludeEngines("cucumber")
@SelectClasspathResource("features")
@ConfigurationParameter(key = GLUE_PROPERTY_NAME, value = "com.centroid.testautomation.stepdefs")
@ConfigurationParameter(key = PLUGIN_PROPERTY_NAME, value = "pretty,"
        + "html:target/cucumber-reports/cucumber.html,"
        + "json:target/cucumber-reports/cucumber.json,"
        + "junit:target/cucumber-reports/cucumber.xml,"
        + "rerun:target/cucumber-reports/rerun.txt,"
        + "com.centroid.testautomation.runners.FailureCapturePlugin,"
        + "com.centroid.testautomation.runners.StepProgressPlugin")
public class RunCucumberTest {
}
