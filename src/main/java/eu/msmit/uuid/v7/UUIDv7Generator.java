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
package eu.msmit.uuid.v7;
import java.security.SecureRandom;
import java.util.UUID;

import eu.msmit.uuid.TickClock;
import eu.msmit.uuid.v1.Generator;

/**
 * Generates version 7 {@link UUID}s as described in RFC 9562, section 5.7.
 *
 * <pre>
 *  0                   1                   2                   3
 *  0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * |                           unix_ts_ms                          |
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * |          unix_ts_ms           |  ver  |   fraction of a ms    |
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * |var|                        rand_b                             |
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * |                            rand_b                             |
 * +-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
 * </pre>
 *
 * The 12 bits of rand_a are used as the fixed bit-length dedicated counter
 * (method 1 of section 6.2 of the RFC), positioned immediately after the
 * timestamp and randomly initialized with every new timestamp tick. The
 * counter is read as the fraction of the millisecond, in steps of 1/4096 ms
 * (about 244 ns). Together with the milliseconds this is the timestamp of the
 * UUID, counted in ticks. The fraction is counted and not measured, so this
 * is not method 3 (increased clock precision). The remaining 62 bits are
 * random data, fresh for every UUID.
 *
 * The ticks are handed out by a {@link TickClock}: a random tick in the gap
 * since the previous clock value is picked and counted up for every UUID. A
 * UUID is never ahead of the clock: when the ticks up to the clock are used,
 * the generator waits for the clock to advance, which is how the RFC advises
 * to handle a counter rollover when absolute monotonicity matters. This way no
 * two UUIDs of a generator instance have the same timestamp: every UUID is
 * strictly greater than the previous one. Sustained that is on average 2048
 * UUIDs per millisecond, half of the 4096 ticks because of the random start in
 * the gap.
 *
 * Because the timestamp is made up from ticks and not measured, it is only as
 * accurate as the system clock: it lies behind the clock, by the random start
 * in the gap and by up to one clock step. The RFC allows this: implementations
 * may alter the timestamp, and it makes no requirement on how close it must be
 * to the actual time (section 6.1).
 *
 * When the system clock moves backwards, the generator keeps counting from
 * its last timestamp without waiting, so the order is preserved (the
 * timestamps then lie ahead of the clock, until the clock catches up, which the
 * RFC allows in section 6.2). Only when the clock moves back more than
 * {@value #MAX_ROLLBACK_MS} ms the new time is accepted.
 *
 * Note that a UUID is an identifier, not a secret: it exposes its creation
 * time. Do not use it as a session token or password reset key.
 *
 * @author Marijn Smit
 * @since Nov 18, 2026
 */
public class UUIDv7Generator implements Generator {

	/**
	 * The timestamp is 48 bits
	 */
	private static final long MAX_TIMESTAMP = 0xFFFFFFFFFFFFL;

	/**
	 * The rand_a field is 12 bits, used for the fraction of a millisecond
	 */
	private static final int FRACTION_BITS = 12;

	/**
	 * Amount of ticks in a millisecond
	 */
	private static final long TICKS_PER_MS = 1L << FRACTION_BITS;

	/**
	 * First tick that does not fit in the timestamp anymore
	 */
	private static final long OVERFLOW_TICKS = (MAX_TIMESTAMP + 1) << FRACTION_BITS;

	/**
	 * The rand_b field is 62 bits
	 */
	private static final long MAX_RAND_B = 0x3FFFFFFFFFFFFFFFL;

	/**
	 * When the clock moves back more than this amount of ms, it is considered
	 * to be a clock reset instead of time skew, and the new time is accepted.
	 */
	private static final long MAX_ROLLBACK_MS = 10000L;

	private final SecureRandom random_;

	/**
	 * Hands out the ticks of the timestamp
	 */
	private final TickClock clock_;

	public UUIDv7Generator() {
		this(new SecureRandom());
	}

	public UUIDv7Generator(SecureRandom random) {
		if (random == null) {
			throw new IllegalArgumentException("random is required");
		}
		random_ = random;
		clock_ = new TickClock(TICKS_PER_MS, MAX_ROLLBACK_MS, random) {
			@Override
			protected long currentTimeMs() {
				return checkClock(UUIDv7Generator.this.currentTimeMs());
			}

			@Override
			protected long awaitNextTimestamp(long timestamp) {
				return UUIDv7Generator.this.awaitNextTimestamp(timestamp);
			}
		};
	}

	/*
	 * (non-Javadoc)
	 *
	 * @see eu.msmit.uuid.v1.Generator#next()
	 */
	public UUID next() {
		synchronized (this) {
			long ticks = clock_.next();

			if (ticks >= OVERFLOW_TICKS) {
				throw new IllegalStateException("Timestamp overflow");
			}

			return createUUID(ticks >>> FRACTION_BITS, ticks
					& (TICKS_PER_MS - 1), random_.nextLong() & MAX_RAND_B);
		}
	}

	private static long checkClock(long now) {
		if (now < 0 || now > MAX_TIMESTAMP) {
			throw new IllegalStateException(
					"System time does not fit in 48 bits: " + now);
		}
		return now;
	}

	/**
	 * Create a new UUID from the given (valid) components.
	 *
	 * @param timestamp
	 *            milliseconds since january 1st 1970 UTC
	 * @param randA
	 *            the 12 bits after the version, the fraction of the millisecond
	 * @param randB
	 *            the 62 bits after the variant
	 */
	protected UUID createUUID(long timestamp, long randA, long randB) {
		long msb = (timestamp & MAX_TIMESTAMP) << 16;
		msb |= 0x7000L;
		msb |= randA & (TICKS_PER_MS - 1);

		long lsb = 0x8000000000000000L;
		lsb |= randB & MAX_RAND_B;

		return new UUID(msb, lsb);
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
