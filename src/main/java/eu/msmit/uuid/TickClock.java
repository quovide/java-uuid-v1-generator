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
package eu.msmit.uuid;
import java.util.Random;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;

/**
 * Hands out strictly increasing timestamps in ticks, for generators of time
 * based UUIDs. A tick is a fraction of a millisecond: for example 10 000 for
 * the 100 ns of a version 1 UUID, or 4096 for the fraction of a millisecond in
 * a version 7 UUID. The timestamps count the ticks since january 1st 1970 UTC.
 *
 * The system clock is too coarse to give every UUID its own timestamp (on some
 * systems it advances only every 15 ms), so the ticks are handed out
 * artificially:
 *
 * <pre>
 * -- prv ----- now --------
 * ... |---gap---| ..........
 * </pre>
 *
 * Every time the clock advances, a random tick in the gap between the
 * previous and the current clock value is picked. From there the ticks are
 * counted up, one for every timestamp. This way no two timestamps are equal:
 * every timestamp is strictly greater than the previous one, and never ahead
 * of the system clock. When the ticks up to the clock are used, the clock
 * waits for the system clock to advance. Sustained, that is on average half of
 * the ticks of a clock step, because of the random start in the gap.
 *
 * When the system clock moves backwards, the clock keeps counting from its
 * last timestamp, without waiting, so the order is preserved (the timestamps
 * then lie ahead of the system clock, until it catches up). Only when the last
 * timestamp is more than the given maximum rollback ahead of the system clock,
 * the system clock is considered to be set back, and its time is accepted. The
 * timestamps then go back in time, which the caller can notice as a timestamp
 * that is not greater than the previous one. With a maximum rollback of 0,
 * every step back of the system clock is accepted.
 *
 * Because the timestamps are counted and not measured, they are only as
 * accurate as the system clock: they lie behind it, by the random start in the
 * gap and by up to one clock step.
 *
 * Instances are not thread safe, callers have to synchronize.
 *
 * @author Marijn Smit
 * @since Nov 18, 2026
 */
public abstract class TickClock {

	/**
	 * Maximum size of the gap in ms
	 */
	private static final int MAX_GAP_SIZE = 50;

	/**
	 * Amount of times to yield while waiting for the system clock, before the
	 * thread is parked to save CPU time
	 */
	private static final int MAX_SPINS = 100;

	/**
	 * Time to park the thread while waiting for the system clock
	 */
	private static final long PARK_NANOS = 50000L;

	private final long ticksPerMs_;
	private final long maxRollback_;
	private final Random random_;

	/** Clock value (ms) of the current batch of ticks, -1 before the first */
	private long tsnow_ = -1;

	/** Ticks left until the clock value, negative when they are used up */
	private long tsoff_ = -1;

	/** The last timestamp, -1 before the first */
	private long last_ = -1;

	/**
	 * @param ticksPerMs
	 *            amount of ticks in a millisecond
	 * @param maxRollbackMs
	 *            when the last timestamp is more than this amount of ms ahead
	 *            of the system clock, the system clock is considered to be set
	 *            back. 0 accepts every step back.
	 * @param random
	 *            source for the start in the gap
	 */
	protected TickClock(long ticksPerMs, long maxRollbackMs, Random random) {
		if (ticksPerMs <= 0 || ticksPerMs > Integer.MAX_VALUE / MAX_GAP_SIZE) {
			throw new IllegalArgumentException("Invalid ticks per ms: "
					+ ticksPerMs);
		}
		if (maxRollbackMs < 0) {
			throw new IllegalArgumentException(
					"The maximum rollback must not be negative");
		}
		if (random == null) {
			throw new IllegalArgumentException("random is required");
		}

		ticksPerMs_ = ticksPerMs;
		maxRollback_ = maxRollbackMs * ticksPerMs;
		random_ = random;
	}

	/**
	 * Returns the next timestamp, which is greater than the previous one,
	 * unless the system clock was set back. Waits when the timestamps have
	 * reached the system clock.
	 *
	 * @return the next timestamp, in ticks since january 1st 1970 UTC
	 */
	public long next() {
		for (;;) {
			long now = currentTimeMs();
			long clock = now * ticksPerMs_;

			// The last timestamp is further ahead than the system clock may
			// be behind: the clock was set back.
			boolean reset = last_ - clock > maxRollback_;

			// The clock advanced, or was set back: pick a new start in the gap.
			if (now > tsnow_ || reset) {
				long gap = ticksPerMs_;

				if (reset) {
					last_ = -1;
				} else if (tsnow_ >= 0) {
					gap = Math.min(now - tsnow_, MAX_GAP_SIZE) * ticksPerMs_;
				}

				tsoff_ = random_.nextInt((int) gap);
				tsnow_ = now;
			}

			// The clock minus the ticks to go, counting up with every call.
			long ticks = tsnow_ * ticksPerMs_ - tsoff_;

			// The clock is a bit behind (time skew): keep counting from the
			// last timestamp.
			if (ticks <= last_) {
				ticks = last_ + 1;
			}

			// The ticks up to the clock are used, wait for the clock to
			// advance. Not when the clock is behind, that could take very long.
			if (now >= tsnow_ && ticks > clock) {
				awaitNextTimestamp(now);
				continue;
			}

			tsoff_--;
			last_ = ticks;
			return ticks;
		}
	}

	/**
	 * @return the system clock, in ms since january 1st 1970 UTC
	 */
	protected abstract long currentTimeMs();

	/**
	 * Waits for the system clock to change. Override for testing.
	 *
	 * @return a clock value neq to timestamp, could be less in case of time
	 *         skew
	 */
	protected long awaitNextTimestamp(long timestamp) {
		return awaitChange(this::currentTimeMs, timestamp);
	}

	/**
	 * Waits for the given clock to change, which is one clock resolution at
	 * most. An interrupt does not end the wait, and the interrupt status of
	 * the thread is left untouched.
	 *
	 * @param clock
	 *            the clock to wait for
	 * @param timestamp
	 *            the current value of the clock
	 * @return a value neq to timestamp, could be less in case of time skew
	 */
	public static long awaitChange(LongSupplier clock, long timestamp) {
		long now;
		int spins = 0;

		while ((now = clock.getAsLong()) == timestamp) {
			if (spins++ < MAX_SPINS) {
				Thread.yield();
			} else {
				LockSupport.parkNanos(PARK_NANOS);
			}
		}

		return now;
	}
}
