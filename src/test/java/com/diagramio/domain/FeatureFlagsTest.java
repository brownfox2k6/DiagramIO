package com.diagramio.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FeatureFlagsTest {

    @Test
    void allDisabled_turnsOffEveryPhase2Flag() {
        FeatureFlags flags = FeatureFlags.allDisabled();

        assertThat(flags.listProjection()).isFalse();
        assertThat(flags.readCache()).isFalse();
        assertThat(flags.shareTokenCache()).isFalse();
        assertThat(flags.etag()).isFalse();
        assertThat(flags.gzip()).isFalse();
        assertThat(flags.rateLimiting()).isFalse();
        assertThat(flags.bcryptBulkhead()).isFalse();
        assertThat(flags.writeOptimization()).isFalse();
    }

    @Test
    void constructor_togglesEachFlagIndependently() {
        FeatureFlags flags = new FeatureFlags(true, false, true, false, true, false, true, false);

        assertThat(flags.listProjection()).isTrue();
        assertThat(flags.readCache()).isFalse();
        assertThat(flags.shareTokenCache()).isTrue();
        assertThat(flags.etag()).isFalse();
        assertThat(flags.gzip()).isTrue();
        assertThat(flags.rateLimiting()).isFalse();
        assertThat(flags.bcryptBulkhead()).isTrue();
        assertThat(flags.writeOptimization()).isFalse();
    }

    @Test
    void usesRedis_isFalseOnlyWhenAllRedisFlagsAreFalse() {
        assertThat(FeatureFlags.allDisabled().usesRedis()).isFalse();
        assertThat(new FeatureFlags(true, false, false, true, true, false, true, true).usesRedis()).isFalse();
        assertThat(new FeatureFlags(false, true, false, false, false, false, false, false).usesRedis()).isTrue();
        assertThat(new FeatureFlags(false, false, true, false, false, false, false, false).usesRedis()).isTrue();
        assertThat(new FeatureFlags(false, false, false, false, false, true, false, false).usesRedis()).isTrue();
    }
}
