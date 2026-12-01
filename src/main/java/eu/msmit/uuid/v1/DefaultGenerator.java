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
package eu.msmit.uuid.v1;
import java.security.SecureRandom;
import java.util.Random;
import java.util.UUID;

import eu.msmit.uuid.TickClock;

/**
 * The base {@link UUID} generator implementation.
 *
 * The timestamps are handed out by a {@link TickClock}, in ticks of 100 ns: a
 * random tick in the gap since the previous clock value is picked and counted
 * up for every UUID. A UUID is never ahead of the clock: when the ticks up to
 * the clock are used, the generator waits for the clock to advance.
 *
 * When the clock moves backwards, the new time is accepted and the clock
 * sequence is incremented.
 *
 * @author Marijn Smit
 * @since Mar 24, 2015
 */
public class DefaultGenerator implements Generator {

	/**
	 * For clock sequence and -don't care- bits
	 */
	private static final Random RANDOM = new SecureRandom();

	/**
	 * The maximum clock sequence
	 */
	private static final long MAX_CLOCK_SEQUENCE = 0x3FFFL;

	/**
	 * System.longTimeMillis() returns time from january 1st 1970. UUID time
	 * starts with Gregorian calendar (15-oct-1582).
	 */
	private static final long UUID_EPOCH_TO_UTC_EPOCH_MS = 0xB1D069B5400L;

	/**
	 * Maximum ticks per millisecond interval (1 millisecond = 1 000 000
	 * nanoseconds) / 100
	 */
	private static final long INTERVALS_PER_MS = 10000L;

	private final long node_;
	private UUID prevUUID_;

	/**
	 * Hands out the timestamps. Every step back of the clock is time skew.
	 */
	private final TickClock clock_ = new TickClock(INTERVALS_PER_MS, 0, RANDOM) {
		@Override
		protected long currentTimeMs() {
			return DefaultGenerator.this.currentTimeMs();
		}

		@Override
		protected long awaitNextTimestamp(long timestamp) {
			return DefaultGenerator.this.awaitNextTimestamp(timestamp);
		}
	};

	public DefaultGenerator() {
		this(new Node());
	}

	public DefaultGenerator(Node node) {
		node_ = node.getValue();
	}

	/*
	 * (non-Javadoc)
	 *
	 * @see eu.msmit.uuid.v1.Generator#next()
	 */
	public UUID next() {
		synchronized (this) {
			UUID current = prevUUID_;
			try {
				long timestamp = nextTimestamp();

				if (current == null || current.node() != node_) {
					current = newUUID(timestamp);
				} else {
					if (current.timestamp() >= timestamp) {
						current = incrementClockSequence(current, timestamp);
					} else {
						current = incrementTime(current, timestamp);
					}
				}

				return current;
			} finally {
				prevUUID_ = current;
			}
		}
	}

	/**
	 * @return the next random clock sequence
	 */
	private int randomClock() {
		return RANDOM.nextInt();
	}

	/**
	 * Increment the clock sequence, setting the given new timestamp.
	 */
	private UUID incrementClockSequence(UUID current, long timestamp) {
		return createUUID(timestamp, node_, current.clockSequence() + 1);
	}

	/**
	 * Create a new UUID with time incremented.
	 *
	 * @throws IllegalArgumentException
	 *             when timestamp is eq or less than timestamp in UUID
	 */
	private UUID incrementTime(UUID current, long timestamp) {
		if (current.timestamp() >= timestamp) {
			throw new IllegalArgumentException("Timestamp was not incremented");
		}

		return createUUID(timestamp, node_, current.clockSequence());
	}

	/**
	 * Create a new UUID with a random clock seq.
	 */
	private UUID newUUID(long timestamp) {
		return createUUID(timestamp, node_, randomClock());
	}

	/**
	 * Create a new UUID from the given (valid) components.
	 */
	protected UUID createUUID(long timestamp, long node, int clock) {
		long timeLow = timestamp & 0xFFFFFFFFL;
		long timeMid = timestamp >>> 32 & 0xFFFFL;
		long timeHiAndVer = (timestamp >>> 48 & 0xFFFL) | 0x1000L;
		long msb = (timeLow << 32) | (timeMid << 16) | (timeHiAndVer);

		long lsb = 0x8000000000000000L;
		lsb |= (clock & MAX_CLOCK_SEQUENCE) << 48;
		lsb |= node & 0xFFFFFFFFFFFFL;

		return new UUID(msb, lsb);
	}

	/**
	 * Returns the next timestamp, which is greater than the previous one. Only
	 * when the clock moved backwards (time skew), the time could also be less
	 * than the previous one. This is totally valid. Waits when the timestamps
	 * have reached the clock.
	 *
	 * @return the next timestamp, in 100 ns ticks since the start of the
	 *         Gregorian calendar
	 */
	protected long nextTimestamp() {
		return clock_.next() + UUID_EPOCH_TO_UTC_EPOCH_MS * INTERVALS_PER_MS;
	}

	/** Override for testing **/
	protected long currentTimeMs() {
		return System.currentTimeMillis();
	}

	/**
	 * Waits for the clock to change, when the timestamps have reached the
	 * clock. Override for testing.
	 *
	 * @return a clock value neq to timestamp, could be less in case of time
	 *         skew
	 */
	protected long awaitNextTimestamp(final long timestamp) {
		return TickClock.awaitChange(this::currentTimeMs, timestamp);
	}
}
