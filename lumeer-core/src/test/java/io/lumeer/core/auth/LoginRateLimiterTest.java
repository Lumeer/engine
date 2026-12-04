/*
 * Lumeer: Modern Data Definition and Processing Platform
 *
 * Copyright (C) since 2017 Lumeer.io, s.r.o. and/or its affiliates.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package io.lumeer.core.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

public class LoginRateLimiterTest {

   private static final String CLIENT = "203.0.113.7";

   private long now = Instant.parse("2026-12-04T10:00:00Z").toEpochMilli();

   private final LoginRateLimiter limiter = new LoginRateLimiter(new Clock() {
      @Override
      public ZoneId getZone() {
         return ZoneId.of("UTC");
      }

      @Override
      public Clock withZone(final ZoneId zone) {
         return this;
      }

      @Override
      public Instant instant() {
         return Instant.ofEpochMilli(now);
      }
   });

   @Test
   public void attemptsOverTheMinuteLimitWaitForTheRestOfTheMinute() {
      for (int i = 0; i < LoginRateLimiter.PER_MINUTE; i++) {
         assertThat(limiter.secondsToWait(CLIENT)).isZero();
      }

      now += 20_000;
      assertThat(limiter.secondsToWait(CLIENT)).isEqualTo(40);
      // a refused attempt does not prolong the wait
      now += 39_000;
      assertThat(limiter.secondsToWait(CLIENT)).isEqualTo(1);

      now += 1_000;
      assertThat(limiter.secondsToWait(CLIENT)).isZero();
   }

   @Test
   public void clientsAreCountedSeparately() {
      for (int i = 0; i < LoginRateLimiter.PER_MINUTE; i++) {
         limiter.secondsToWait(CLIENT);
      }

      assertThat(limiter.secondsToWait(CLIENT)).isPositive();
      assertThat(limiter.secondsToWait("203.0.113.8")).isZero();
   }

   @Test
   public void attemptsOverTheHourLimitWaitForTheRestOfTheHour() {
      int allowed = 0;
      // a patient client that never gets over the minute limit
      for (int minute = 0; minute < 10; minute++) {
         for (int i = 0; i < LoginRateLimiter.PER_MINUTE; i++) {
            if (limiter.secondsToWait(CLIENT) == 0) {
               allowed++;
            }
         }
         now += 60_000;
      }

      assertThat(allowed).isEqualTo(LoginRateLimiter.PER_HOUR);
      assertThat(limiter.secondsToWait(CLIENT)).isEqualTo(50 * 60);

      now += 50 * 60_000;
      assertThat(limiter.secondsToWait(CLIENT)).isZero();
   }

   @Test
   public void addressesOfOneIpv6NetworkAreOneClient() {
      assertThat(LoginRateLimiter.client("2001:db8:1:2:aaaa::1")).isEqualTo(LoginRateLimiter.client("2001:db8:1:2:bbbb::2"));
      assertThat(LoginRateLimiter.client("2001:db8:1:2::1")).isNotEqualTo(LoginRateLimiter.client("2001:db8:1:3::1"));
      assertThat(LoginRateLimiter.client("203.0.113.7")).isEqualTo("203.0.113.7");

      for (int i = 0; i < LoginRateLimiter.PER_MINUTE; i++) {
         limiter.secondsToWait("2001:db8:1:2::" + Integer.toHexString(i + 1));
      }
      assertThat(limiter.secondsToWait("2001:db8:1:2:ffff::9")).isPositive();
   }

   @Test
   public void missingOrUnreadableAddressesShareOneCount() {
      final String unknown = LoginRateLimiter.client(null);

      // none of these may get to a parser that would look a name up
      for (final String address : new String[] { "", "  ", "not:an:address", "example.com", "host", "1.2.3.4\nforged", "12345", ":::::::::" + "1".repeat(60), "1.2.3.999", "1.2.3", "01.2.3.4", "2001:db8:::1", "gggg::1" }) {
         assertThat(LoginRateLimiter.client(address)).as(address).isEqualTo(unknown);
      }
   }

   @Test
   public void oneClientIsOneCountHoweverItsAddressIsWritten() {
      assertThat(LoginRateLimiter.client("::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
      assertThat(LoginRateLimiter.client(" 203.0.113.7 ")).isEqualTo("203.0.113.7");
      assertThat(LoginRateLimiter.client("[2001:db8:1:2::1]")).isEqualTo(LoginRateLimiter.client("2001:db8:1:2::1"));
      assertThat(LoginRateLimiter.client("fe80::1%nosuchif0")).isEqualTo(LoginRateLimiter.client("fe80::2"));
   }

   @Test
   public void theNumberOfRememberedClientsIsBounded() {
      for (int i = 0; i < LoginRateLimiter.MAX_ADDRESSES + 5; i++) {
         assertThat(limiter.secondsToWait("10." + (i >> 16) + "." + ((i >> 8) & 0xff) + "." + (i & 0xff))).isZero();
      }

      // after an hour the old clients are forgotten and a known client is still counted
      now += 60 * 60_000;
      for (int i = 0; i < LoginRateLimiter.PER_MINUTE; i++) {
         assertThat(limiter.secondsToWait(CLIENT)).isZero();
      }
      assertThat(limiter.secondsToWait(CLIENT)).isPositive();
   }
}
