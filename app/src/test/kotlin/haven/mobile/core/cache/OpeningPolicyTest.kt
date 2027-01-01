package haven.mobile.core.cache

import cloud.filecoin.foc.cache.RetrievalPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class OpeningPolicyTest {
    @Test fun knownMappingsKeepTheirSourcePolicy() {
        for (policy in RetrievalPolicy.values()) assertEquals(policy, openingPolicy(true, policy))
    }

    @Test fun unknownMappingsCannotLearnIdentityFromProvisionalRanges() {
        for (policy in listOf(RetrievalPolicy.LocalOnly, RetrievalPolicy.LocalFirst, RetrievalPolicy.DeviceOnly)) {
            assertEquals(RetrievalPolicy.DeviceOnly, openingPolicy(false, policy))
        }
        assertThrows(IllegalArgumentException::class.java) { openingPolicy(false, RetrievalPolicy.RemoteOnly) }
    }
}
