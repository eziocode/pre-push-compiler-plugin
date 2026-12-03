package com.github.prepushchecker.review;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

public class ReviewSettingsTest extends BasePlatformTestCase {
    private static final String ENABLED = "prepushchecker.review.enabled";
    private static final String MIGRATED = "prepushchecker.review.enabledDefaultMigrated";
    private static final String MODE = "prepushchecker.review.mode";
    private static final String MANDATORY = "prepushchecker.review.mandatory";
    private static final String NOTICE = "prepushchecker.review.defaultsNoticeShown";

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        PropertiesComponent props = PropertiesComponent.getInstance(getProject());
        props.unsetValue(ENABLED);
        props.unsetValue(MIGRATED);
        props.unsetValue(MODE);
        props.unsetValue(MANDATORY);
        props.unsetValue(NOTICE);
        ReviewStateStore.getInstance(getProject()).clear();
    }

    public void testNewProjectDefaultsOff() {
        assertFalse(ReviewSettings.isEnabled(getProject()));
        assertTrue(PropertiesComponent.getInstance(getProject()).isValueSet(MIGRATED));
    }

    public void testExistingUserKeepsReviewOn() {
        ReviewSettings.migrateEnabledDefault(getProject(), () -> true);
        assertTrue(ReviewSettings.isEnabled(getProject()));
        assertTrue(PropertiesComponent.getInstance(getProject()).getBoolean(ENABLED, false));
    }

    public void testExistingReviewStateCountsAsUsedBefore() {
        ReviewStateStore.getInstance(getProject()).record("/r/A.java", "blob1", java.util.List.of());
        assertTrue(ReviewSettings.isEnabled(getProject()));
    }

    public void testMigrationRunsOnce() {
        ReviewSettings.migrateEnabledDefault(getProject(), () -> false);
        ReviewSettings.migrateEnabledDefault(getProject(), () -> true);
        assertFalse(ReviewSettings.isEnabled(getProject()));
    }

    public void testExplicitOffIsKept() {
        PropertiesComponent.getInstance(getProject()).setValue(ENABLED, "false");
        ReviewSettings.migrateEnabledDefault(getProject(), () -> true);
        assertFalse(ReviewSettings.isEnabled(getProject()));
    }

    public void testSetEnabledRoundTrips() {
        ReviewSettings.setEnabled(getProject(), true);
        assertTrue(ReviewSettings.isEnabled(getProject()));
        ReviewSettings.setEnabled(getProject(), false);
        assertFalse(ReviewSettings.isEnabled(getProject()));
    }

    public void testNeverChosenDefaultsToOnPushAndMandatory() {
        ReviewSettings.setEnabled(getProject(), true);
        assertEquals(ReviewSettings.Mode.ON_PUSH, ReviewSettings.mode(getProject()));
        assertTrue(ReviewSettings.isMandatoryFallback(getProject()));
    }

    public void testMigratedProjectGetsOnPushAndMandatory() {
        ReviewSettings.migrateEnabledDefault(getProject(), () -> true);
        assertTrue(ReviewSettings.isEnabled(getProject()));
        assertEquals(ReviewSettings.Mode.ON_PUSH, ReviewSettings.mode(getProject()));
        assertTrue(ReviewSettings.isMandatoryFallback(getProject()));
    }

    public void testExplicitOnDemandAndNotMandatoryAreKept() {
        ReviewSettings.setMode(getProject(), ReviewSettings.Mode.ON_DEMAND);
        ReviewSettings.setMandatoryFallback(getProject(), false);
        assertEquals(ReviewSettings.Mode.ON_DEMAND, ReviewSettings.mode(getProject()));
        assertFalse(ReviewSettings.isMandatoryFallback(getProject()));
        // Choosing the default value is stored too, so it survives any later default change.
        ReviewSettings.setMode(getProject(), ReviewSettings.Mode.ON_PUSH);
        ReviewSettings.setMandatoryFallback(getProject(), true);
        PropertiesComponent props = PropertiesComponent.getInstance(getProject());
        assertTrue(props.isValueSet(MODE));
        assertTrue(props.isValueSet(MANDATORY));
    }

    public void testDefaultsNoticeOnlyForEnabledProjectsWithUnsetChoicesAndOnlyOnce() {
        ReviewSettings.setEnabled(getProject(), true);
        assertTrue(ReviewSettings.claimDefaultsNotice(getProject()));
        assertFalse(ReviewSettings.claimDefaultsNotice(getProject()));
    }

    public void testNoDefaultsNoticeWhenChoiceStoredOrReviewOff() {
        assertFalse(ReviewSettings.claimDefaultsNotice(getProject()));
        PropertiesComponent.getInstance(getProject()).unsetValue(NOTICE);
        ReviewSettings.setEnabled(getProject(), true);
        ReviewSettings.setMode(getProject(), ReviewSettings.Mode.ON_DEMAND);
        assertFalse(ReviewSettings.claimDefaultsNotice(getProject()));
    }
}
