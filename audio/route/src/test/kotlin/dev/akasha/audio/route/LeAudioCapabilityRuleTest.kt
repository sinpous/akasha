package dev.akasha.audio.route

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LeAudioCapabilityRuleTest {
    @Test fun `requires API permission and both endpoints`() {
        assertTrue(LeAudioCapabilityRule.supported(LeAudioEndpointCapabilities(33, true, true, true)))
        assertFalse(LeAudioCapabilityRule.supported(LeAudioEndpointCapabilities(32, true, true, true)))
        assertFalse(LeAudioCapabilityRule.supported(LeAudioEndpointCapabilities(33, false, true, true)))
        assertFalse(LeAudioCapabilityRule.supported(LeAudioEndpointCapabilities(33, true, true, false)))
        assertFalse(LeAudioCapabilityRule.supported(LeAudioEndpointCapabilities(33, true, false, true)))
    }
}
