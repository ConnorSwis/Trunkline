package dev.trunkline.core.sim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.registry.DnsNames;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReferralTest {
    private static Map<String, Object> reply(String zone, String glue) {
        return Map.of("ns", List.of(Map.of("n", zone, "t", "NS", "d", "ns." + zone)),
                "ar", List.of(Map.of("n", "ns." + zone, "t", "A", "a", glue)));
    }

    @Test
    void onlyADownwardReferralForTheQuestionWithAnAddressIsFollowed() {
        var found = DnsNames.referral(reply("site.craft", "10.0.0.5"), "www.site.craft", "");
        assertEquals("site.craft", found.zone());
        assertEquals(List.of(Ip4.parse("10.0.0.5")), found.servers());
        assertNull(DnsNames.referral(reply("site.craft", "10.0.0.5"), "other.craft", ""), "another name");
        assertNull(DnsNames.referral(reply("ite.craft", "10.0.0.5"), "site.craft", ""), "not a whole label");
        assertNull(DnsNames.referral(reply("site.craft", "10.0.0.5"), "site.craft", "site.craft"), "a loop");
        assertNull(DnsNames.referral(reply("site.craft", "nonsense"), "site.craft", ""), "no address");
        assertNull(DnsNames.referral(Map.of(), "site.craft", ""));
    }
}
