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
package eu.msmit.uuid.v1.test;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import junit.framework.TestCase;

import org.junit.Test;

import eu.msmit.uuid.v1.DefaultGenerator;
import eu.msmit.uuid.v1.Generator;
import eu.msmit.uuid.v1.ParallelGenerator;
import eu.msmit.uuid.v1.UUIDv1;

/**
 * @author Marijn Smit
 * @since Nov 18, 2026
 */
public class TestUUIDv1 extends TestCase {

	private static final long EPOCH_MS = 0xB1D069B5400L;
	private static final long INTERVALS_PER_MS = 10000L;

	/**
	 * Generator with a clock controlled by the test. The clock only advances
	 * when the generator waits for it.
	 */
	private static class FixedClockGenerator extends DefaultGenerator {
		long now_;
		int awaits_;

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
	public void testStrictlyIncreasingAndNeverAheadOfTheClock()
			throws Exception {
		FixedClockGenerator gen = new FixedClockGenerator();
		gen.now_ = 1000000;

		Set<UUID> uniqCheck = new HashSet<UUID>();
		UUID prev = gen.next();
		uniqCheck.add(prev);

		for (int i = 0; i < 200000; i++) {
			UUID next = gen.next();

			// The timestamp of a version 1 UUID is not in the order of the
			// UUID itself, so it is the timestamp that has to increase
			if (prev.timestamp() >= next.timestamp()) {
				fail(prev + " >= " + next);
			}
			assertEquals(prev.clockSequence(), next.clockSequence());
			assertEquals(prev.node(), next.node());

			long clock = (EPOCH_MS + gen.now_) * INTERVALS_PER_MS;
			if (next.timestamp() > clock) {
				fail("Ahead of the clock: " + next + ", now=" + gen.now_);
			}

			uniqCheck.add(next);
			prev = next;
		}

		assertEquals(200001, uniqCheck.size());

		// At most the 10000 ticks of a millisecond, on average half of it
		assertTrue("awaits=" + gen.awaits_, gen.awaits_ >= 15);
	}

	@Test
	public void testClockMovesBackwards() throws Exception {
		FixedClockGenerator gen = new FixedClockGenerator();
		gen.now_ = 1000000;

		UUID prev = gen.next();
		for (int i = 0; i < 100; i++) {
			prev = gen.next();
		}

		// The new time is accepted, with a new clock sequence
		gen.now_ -= 50;
		UUID next = gen.next();
		assertTrue(next.timestamp() < prev.timestamp());
		assertEquals((prev.clockSequence() + 1) & 0x3FFF,
				next.clockSequence());

		// And it goes on from there, strictly increasing again
		UUID after = gen.next();
		assertTrue(next.timestamp() < after.timestamp());
		assertEquals(next.clockSequence(), after.clockSequence());
	}

	@Test
	public void testDefaultGenerator() throws Exception {
		assertTrue(UUIDv1.getGenerator() instanceof ParallelGenerator);
		assertTrue(UUIDv1.createGenerator(null) instanceof ParallelGenerator);
		assertTrue(UUIDv1.createGenerator(" ") instanceof ParallelGenerator);
		assertEquals(1, UUIDv1.next().version());
	}

	@Test
	public void testConfiguredGenerator() throws Exception {
		Generator generator = UUIDv1.createGenerator(DefaultGenerator.class
				.getName());
		assertEquals(DefaultGenerator.class, generator.getClass());
	}

	@Test
	public void testInvalidGenerator() throws Exception {
		String[] invalid = new String[] { "does.not.Exist",
				String.class.getName() };

		for (String className : invalid) {
			try {
				UUIDv1.createGenerator(className);
				fail("Expected an IllegalStateException for " + className);
			} catch (IllegalStateException e) {
				// expected
			}
		}
	}

	@Test
	public void testParallelGeneratorUsesUniqueNodes() throws Exception {
		int concurrency = 16;
		Generator generator = new ParallelGenerator(concurrency);
		Set<Long> nodes = new HashSet<Long>();

		for (int i = 0; i < concurrency; i++) {
			nodes.add(generator.next().node());
		}

		assertEquals(concurrency, nodes.size());
	}

	@Test
	public void testInterruptedThreadKeepsOrder() throws Exception {
		DefaultGenerator generator = new DefaultGenerator();
		Thread.currentThread().interrupt();

		try {
			long now = (System.currentTimeMillis() + 0xB1D069B5400L) * 10000L;
			UUID prev = generator.next();

			for (int i = 0; i < 50000; i++) {
				UUID next = generator.next();
				assertTrue(next.timestamp() > prev.timestamp());
				assertEquals(prev.clockSequence(), next.clockSequence());
				prev = next;
			}

			// Timestamps are never issued ahead of the clock
			long after = (System.currentTimeMillis() + 0xB1D069B5400L) * 10000L;
			assertTrue(prev.timestamp() >= now - 10000L);
			assertTrue(prev.timestamp() <= after);
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
	}
}
