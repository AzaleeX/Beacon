package org.pnx.beacon.proxy.link;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnverifiedSlotsTest {

    @Test
    void oneAddressCannotTakeTheRoomOfTheOthers() throws Exception {
        UnverifiedSlots slots = new UnverifiedSlots(6, 2);
        InetAddress attacker = InetAddress.getByName("10.0.0.1");
        InetAddress server = InetAddress.getByName("10.0.0.2");
        assertTrue(slots.tryAcquire(attacker));
        assertTrue(slots.tryAcquire(attacker));
        assertFalse(slots.tryAcquire(attacker), "per-address cap");
        assertTrue(slots.tryAcquire(server), "another address still gets in");
        slots.release(attacker);
        assertTrue(slots.tryAcquire(attacker), "a closed connection gives its slot back");
        assertEquals(3, slots.total());
    }

    @Test
    void theWholePortIsCappedToo() throws Exception {
        UnverifiedSlots slots = new UnverifiedSlots(3, 2);
        for (int i = 1; i <= 3; i++) {
            assertTrue(slots.tryAcquire(InetAddress.getByName("10.0.1." + i)));
        }
        assertFalse(slots.tryAcquire(InetAddress.getByName("10.0.1.9")));
        slots.release(InetAddress.getByName("10.0.1.1"));
        slots.release(InetAddress.getByName("10.0.1.1")); // a second release of a freed address changes nothing
        assertEquals(2, slots.total());
    }

    @Test
    void ipv6AddressesOfOneSlash64CountAsOneSource() throws Exception {
        UnverifiedSlots slots = new UnverifiedSlots(100, 2);
        assertTrue(slots.tryAcquire(InetAddress.getByName("2001:db8:1:2::1")));
        assertTrue(slots.tryAcquire(InetAddress.getByName("2001:db8:1:2::ffff")));
        assertFalse(slots.tryAcquire(InetAddress.getByName("2001:db8:1:2:abcd::9")), "same /64");
        assertTrue(slots.tryAcquire(InetAddress.getByName("2001:db8:1:3::1")), "another /64");
        assertEquals(UnverifiedSlots.group(InetAddress.getByName("10.0.0.1")), "10.0.0.1");
    }
}
