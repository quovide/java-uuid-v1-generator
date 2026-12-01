/**
 * Copyright 2015 Marijn Smit
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package eu.msmit.uuid.v7.test;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import junit.framework.TestCase;

import org.junit.Test;

import eu.msmit.uuid.v7.UUIDv7;
import eu.msmit.uuid.v7.UUIDv7Generator;

/**
 * @author Marijn Smit
 * @since Nov 18, 2026
 */
public class TestUUIDv7 extends TestCase {

	private static final long TICKS_PER_MS = 4096L;

	/**
	 * Generator with a clock controlled by the test. The clock only advances
	 * when the generator waits for it.
	 */
	private static class FixedClockGenerator extends UUIDv7Generator {
		long now_;
		int awaits_;

		FixedClockGenerator(long now) {
			now_ = now;
		}

		@Override
		protected long currentTimeMs() {
			return now_;
		}

		@Override
		protected long awaitNextTimestamp(long timestamp) {
			awaits_++;
			now_ = timestamp + 1;
			return now_;
		}

		@Override
		public UUID createUUID(long timestamp, long randA, long randB) {
			return super.createUUID(timestamp, randA, randB);
		}
	}

	/** The timestamp in ticks: the milliseconds and the fraction of it */
	private static long ticks(UUID uuid) {
		long msb = uuid.getMostSignificantBits();
		return ((msb >>> 16) << 12) | (msb & 0xFFFL);
	}

	/** Compare as unsigned 128 bits, like the order of the bytes does */
	private static int compare(UUID a, UUID b) {
		int msb = Long.compareUnsigned(a.getMostSignificantBits(),
				b.getMostSignificantBits());
		return msb != 0 ? msb : Long.compareUnsigned(
				a.getLeastSignificantBits(), b.getLeastSignificantBits());
	}

	/**
	 * Fails when next is not greater than prev, as timestamp, as unsigned 128
	 * bits and as text: the orders in which a database or a sort of the text
	 * would put them.
	 */
	private static void assertAscending(UUID prev, UUID next) {
		if (ticks(prev) >= ticks(next)) {
			fail("Timestamp " + prev + " >= " + next);
		}
		if (compare(prev, next) >= 0) {
			fail("Bytes " + prev + " >= " + next);
		}
		if (prev.toString().compareTo(next.toString()) >= 0) {
			fail("Text " + prev + " >= " + next);
		}
	}

	@Test
	public void testLayout() throws Exception {
		FixedClockGenerator gen = new FixedClockGenerator(0);

		// Test vector of RFC 9562, appendix A.6
		UUID uuid = gen.createUUID(0x017F22E279B0L, 0xCC3L,
				0x18C4DC0C0C07398FL);
		assertEquals("017f22e2-79b0-7cc3-98c4-dc0c0c07398f", uuid.toString());

		uuid = gen.createUUID(0, 0, 0);
		assertEquals("00000000-0000-7000-8000-000000000000", uuid.toString());

		uuid = gen.createUUID(-1L, -1L, -1L);
		assertEquals("ffffffff-ffff-7fff-bfff-ffffffffffff", uuid.toString());
	}

	@Test
	public void testNext() throws Exception {
		long before = System.currentTimeMillis();
		UUID uuid = UUIDv7.next();
		long after = System.currentTimeMillis();

		assertEquals(7, uuid.version());
		assertEquals(2, uuid.variant());
		assertTrue(UUIDv7.isV7(uuid));

		// Never ahead of the clock, and behind by at most the maximum gap
		assertTrue(UUIDv7.timestamp(uuid) >= before - 50);
		assertTrue(UUIDv7.timestamp(uuid) <= after);
	}

	@Test
	public void testTimestampRejectsOtherVersions() throws Exception {
		assertFalse(UUIDv7.isV7(null));
		assertFalse(UUIDv7.isV7(UUID.randomUUID()));

		try {
			UUIDv7.timestamp(UUID.randomUUID());
			fail("Expected an IllegalArgumentException");
		} catch (IllegalArgumentException e) {
			// expected
		}
	}

	@Test
	public void testFirstUUIDIsInTheGap() throws Exception {
		FixedClockGenerator gen = new FixedClockGenerator(1000);
		long ticks = ticks(gen.next());

		assertTrue(ticks > 999 * TICKS_PER_MS);
		assertTrue(ticks <= 1000 * TICKS_PER_MS);
		assertEquals(0, gen.awaits_);
	}

	@Test
	public void testStrictlyIncreasingAndNeverAheadOfTheClock()
			throws Exception {
		FixedClockGenerator gen = new FixedClockGenerator(1000);
		UUID prev = gen.next();

		for (int i = 0; i < 100000; i++) {
			UUID next = gen.next();

			assertAscending(prev, next);

			if (ticks(next) > gen.now_ * TICKS_PER_MS) {
				fail("Ahead of the clock: " + next + ", now=" + gen.now_);
			}
			prev = next;
		}

		// At most the 4096 ticks of a millisecond, on average half of it
		assertTrue("awaits=" + gen.awaits_, gen.awaits_ >= 20);
	}

	@Test
	public void testRandomBitsDiffer() throws Exception {
		FixedClockGenerator gen = new FixedClockGenerator(1000);
		Set<Long> random = new HashSet<Long>();

		for (int i = 0; i < 1000; i++) {
			random.add(gen.next().getLeastSignificantBits());
		}

		assertEquals(1000, random.size());
	}

	@Test
	public void testClockBehindKeepsOrder() throws Exception {
		FixedClockGenerator gen = new FixedClockGenerator(100000);
		UUID prev = gen.next();

		// The clock moves back, more UUIDs than there are ticks left
		gen.now_ = 99000;
		for (int i = 0; i < 10000; i++) {
			UUID next = gen.next();
			assertAscending(prev, next);
			prev = next;
		}

		// No waiting for a clock that moves back, the timestamps run ahead
		assertEquals(0, gen.awaits_);
		assertTrue(ticks(prev) / TICKS_PER_MS >= 100000);
		assertTrue(ticks(prev) / TICKS_PER_MS <= 100003);

		// The clock catches up
		gen.now_ = 100010;
		UUID next = gen.next();
		assertAscending(prev, next);
		assertTrue(ticks(next) <= gen.now_ * TICKS_PER_MS);
	}

	@Test
	public void testClockResetIsAccepted() throws Exception {
		FixedClockGenerator gen = new FixedClockGenerator(100000);
		gen.next();

		gen.now_ = 50000;
		long ms = UUIDv7.timestamp(gen.next());
		assertTrue(ms >= 49999 && ms <= 50000);
	}

	@Test
	public void testInvalidClock() throws Exception {
		try {
			new FixedClockGenerator(-1).next();
			fail("Expected an IllegalStateException");
		} catch (IllegalStateException e) {
			// expected
		}

		try {
			new FixedClockGenerator(1L << 48).next();
			fail("Expected an IllegalStateException");
		} catch (IllegalStateException e) {
			// expected
		}
	}

	@Test
	public void testTimestampOverflow() throws Exception {
		FixedClockGenerator gen = new FixedClockGenerator(0xFFFFFFFFFFFFL);

		try {
			for (int i = 0; i < 10000; i++) {
				gen.next();
			}
			fail("Expected an IllegalStateException");
		} catch (IllegalStateException e) {
			// expected
		}
	}

	@Test
	public void testConcurrentUnique() throws Exception {
		final int threads = 8;
		final int amount = 50000;
		final Set<Long> uniqCheck = Collections
				.synchronizedSet(new HashSet<Long>());

		Thread[] pool = new Thread[threads];
		for (int t = 0; t < threads; t++) {
			pool[t] = new Thread() {
				@Override
				public void run() {
					UUID prev = UUIDv7.next();
					uniqCheck.add(ticks(prev));

					for (int i = 1; i < amount; i++) {
						UUID next = UUIDv7.next();
						assertAscending(prev, next);
						uniqCheck.add(ticks(next));
						prev = next;
					}
				}
			};
			pool[t].start();
		}

		for (Thread thread : pool) {
			thread.join();
		}

		// No two UUIDs with the same timestamp
		assertEquals(threads * amount, uniqCheck.size());
	}
}
