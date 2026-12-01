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
package eu.msmit.uuid.test;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import junit.framework.TestCase;

import org.junit.Test;

import eu.msmit.uuid.TickClock;

/**
 * @author Marijn Smit
 * @since Nov 18, 2026
 */
public class TestTickClock extends TestCase {

	private static final long TICKS_PER_MS = 100L;
	private static final long MAX_ROLLBACK_MS = 1000L;

	/**
	 * Clock controlled by the test. The system clock only advances when the
	 * tick clock waits for it.
	 */
	private static class FixedClock extends TickClock {
		long now_;
		int awaits_;

		FixedClock(long now) {
			this(now, MAX_ROLLBACK_MS);
		}

		FixedClock(long now, long maxRollbackMs) {
			super(TICKS_PER_MS, maxRollbackMs, new Random());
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
	}

	@Test
	public void testFirstTimestampIsInTheGap() throws Exception {
		FixedClock clock = new FixedClock(1000);
		long ticks = clock.next();

		assertTrue(ticks > 999 * TICKS_PER_MS);
		assertTrue(ticks <= 1000 * TICKS_PER_MS);
		assertEquals(0, clock.awaits_);
	}

	@Test
	public void testStartInTheGapIsRandom() throws Exception {
		Set<Long> firstGap = new HashSet<Long>();
		Set<Long> laterGap = new HashSet<Long>();

		for (int i = 0; i < 200; i++) {
			FixedClock clock = new FixedClock(1000);

			// The first gap is one ms: 100 possible starts
			long first = clock.next();
			assertTrue(first > 999 * TICKS_PER_MS);
			assertTrue(first <= 1000 * TICKS_PER_MS);
			firstGap.add(first);

			// The clock advances 20 ms: 2000 possible starts, all after the
			// previous timestamp
			clock.now_ = 1020;
			long second = clock.next();
			assertTrue(second > 1000 * TICKS_PER_MS);
			assertTrue(second <= 1020 * TICKS_PER_MS);
			laterGap.add(second);
		}

		// Expected about 86 and 190 different values
		assertTrue("first=" + firstGap.size(), firstGap.size() > 40);
		assertTrue("later=" + laterGap.size(), laterGap.size() > 150);
	}

	@Test
	public void testStrictlyIncreasingAndNeverAheadOfTheClock()
			throws Exception {
		FixedClock clock = new FixedClock(1000);
		Set<Long> uniqCheck = new HashSet<Long>();
		long prev = clock.next();
		uniqCheck.add(prev);

		for (int i = 0; i < 10000; i++) {
			long ticks = clock.next();

			if (prev >= ticks) {
				fail(prev + " >= " + ticks);
			}
			if (ticks > clock.now_ * TICKS_PER_MS) {
				fail("Ahead of the clock: " + ticks + ", now=" + clock.now_);
			}
			uniqCheck.add(ticks);
			prev = ticks;
		}

		assertEquals(10001, uniqCheck.size());

		// At most the 100 ticks of a millisecond, on average half of it
		assertTrue("awaits=" + clock.awaits_, clock.awaits_ >= 90);
	}

	@Test
	public void testClockBehindKeepsCounting() throws Exception {
		FixedClock clock = new FixedClock(1000);
		long prev = clock.next();

		// The clock moves back, but less than the maximum rollback
		clock.now_ = 900;
		for (int i = 0; i < 1000; i++) {
			long ticks = clock.next();
			if (prev >= ticks) {
				fail(prev + " >= " + ticks);
			}
			prev = ticks;
		}

		// No waiting for a clock that moves back
		assertEquals(0, clock.awaits_);

		// The clock catches up
		clock.now_ = 1010;
		long ticks = clock.next();
		assertTrue(prev < ticks);
		assertTrue(ticks <= clock.now_ * TICKS_PER_MS);
	}

	@Test
	public void testClockSetBackIsAccepted() throws Exception {
		FixedClock clock = new FixedClock(100000);
		long prev = clock.next();

		clock.now_ = 50000;
		long ticks = clock.next();

		assertTrue(ticks < prev);
		assertTrue(ticks > 49999 * TICKS_PER_MS);
		assertTrue(ticks <= 50000 * TICKS_PER_MS);

		// And it goes on from there
		assertTrue(ticks < clock.next());
	}

	@Test
	public void testRollbackOfZeroAcceptsEveryStepBack() throws Exception {
		FixedClock clock = new FixedClock(1000, 0);
		long prev = clock.next();

		clock.now_ = 999;
		long ticks = clock.next();

		assertTrue(ticks < prev);
		assertTrue(ticks <= 999 * TICKS_PER_MS);
		assertEquals(0, clock.awaits_);
	}

	@Test
	public void testInvalidArguments() throws Exception {
		try {
			new FixedClock(1000, -1);
			fail("Expected an IllegalArgumentException");
		} catch (IllegalArgumentException e) {
			// expected
		}

		try {
			new TickClock(0, 1, new Random()) {
				@Override
				protected long currentTimeMs() {
					return 0;
				}
			};
			fail("Expected an IllegalArgumentException");
		} catch (IllegalArgumentException e) {
			// expected
		}

		try {
			new TickClock(1, 1, null) {
				@Override
				protected long currentTimeMs() {
					return 0;
				}
			};
			fail("Expected an IllegalArgumentException");
		} catch (IllegalArgumentException e) {
			// expected
		}
	}
}
