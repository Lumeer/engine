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

import java.net.InetAddress;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Limits the logins with user name and password ({@code POST rest/users/login}) one client address may try,
 * so that the endpoint cannot be used for guessing passwords at speed. Every attempt that is let through counts,
 * whatever its result.
 * <p>
 * The counts are kept in the memory of the node: with more nodes a client may get the limit on each of them.
 * The address is the one the server sees. Behind a proxy the server must be set to take it from the proxy, and the
 * proxy must overwrite the forwarding header it gets from the client: otherwise either all clients share one
 * limit, or a client picks its address and with it a fresh limit for every attempt.
 */
@ApplicationScoped
public class LoginRateLimiter {

   static final int PER_MINUTE = 10;
   static final int PER_HOUR = 60;
   static final int MAX_ADDRESSES = 10_000;

   private static final long MINUTE = 60_000L;
   private static final long HOUR = 60 * MINUTE;
   private static final String UNKNOWN = "unknown";
   private static final String OCTET = "(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])";
   private static final Pattern IPV4 = Pattern.compile(OCTET + "(\\." + OCTET + "){3}");
   private static final Pattern IPV6 = Pattern.compile("(?=.*:)[0-9A-Fa-f:.]{2,45}");

   private static final Logger log = Logger.getLogger(LoginRateLimiter.class.getName());

   private static final class Attempts {

      private long minuteStart;
      private int inMinute;
      private long hourStart;
      private int inHour;
      private boolean reported;

      private Attempts(final long now) {
         minuteStart = now;
         hourStart = now;
      }
   }

   private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();

   private Clock clock = Clock.systemUTC();

   public LoginRateLimiter() {
   }

   LoginRateLimiter(final Clock clock) {
      this.clock = clock;
   }

   /**
    * Counts one login attempt of the client.
    *
    * @param remoteAddress
    *       the address of the client as the server sees it.
    * @return 0 when the attempt may go on, otherwise the number of seconds after which the client may try again.
    */
   public long secondsToWait(final String remoteAddress) {
      final long now = clock.millis();
      final String client = client(remoteAddress);

      if (attempts.size() >= MAX_ADDRESSES && !attempts.containsKey(client)) {
         attempts.values().removeIf(a -> {
            synchronized (a) {
               return now - a.hourStart >= HOUR;
            }
         });
         if (attempts.size() >= MAX_ADDRESSES) { // too many clients to remember, better to forget than to run out of memory
            log.warning("Too many client addresses in the limiter of user logins, the counts start again.");
            attempts.clear();
         }
      }

      final long[] wait = new long[1];
      // counted inside the map operation, so that an entry being counted cannot be removed at the same time
      attempts.compute(client, (key, known) -> {
         final Attempts a = known != null ? known : new Attempts(now);
         synchronized (a) {
            if (now - a.minuteStart >= MINUTE) {
               a.minuteStart = now;
               a.inMinute = 0;
            }
            if (now - a.hourStart >= HOUR) {
               a.hourStart = now;
               a.inHour = 0;
               a.reported = false;
            }

            long waitMillis = 0;
            if (a.inHour >= PER_HOUR) {
               waitMillis = a.hourStart + HOUR - now;
            } else if (a.inMinute >= PER_MINUTE) {
               waitMillis = a.minuteStart + MINUTE - now;
            }

            if (waitMillis > 0) {
               if (!a.reported) { // once an hour for a client, the log must not grow with the attempts
                  a.reported = true;
                  log.warning(String.format("User login refused, too many attempts [client=%s]", client));
               }
               wait[0] = (waitMillis + 999) / 1000;
            } else {
               a.inMinute++;
               a.inHour++;
            }
         }
         return a;
      });

      return wait[0];
   }

   /**
    * @return what the attempts are counted by: the IPv4 address, the /64 network of an IPv6 address (a client usually
    *       has the whole of it to pick addresses from), or one common value for anything that is not an address.
    */
   static String client(final String remoteAddress) {
      if (remoteAddress == null) {
         return UNKNOWN;
      }

      String address = remoteAddress.trim();
      if (address.startsWith("[") && address.endsWith("]")) {
         address = address.substring(1, address.length() - 1);
      }
      final int zone = address.indexOf('%');
      if (zone >= 0) {
         address = address.substring(0, zone);
      }
      // only literal addresses get to the parser, anything else it would look up in DNS
      if (IPV4.matcher(address).matches()) {
         return address;
      }
      if (!IPV6.matcher(address).matches()) {
         return UNKNOWN;
      }

      try {
         final InetAddress parsed = InetAddress.getByName("[" + address + "]"); // in brackets it is never taken for a name
         final byte[] bytes = parsed.getAddress();
         if (bytes.length != 16) { // also the IPv4 address written in the IPv6 form
            return parsed.getHostAddress();
         }
         final StringBuilder prefix = new StringBuilder();
         for (int i = 0; i < 8; i += 2) {
            prefix.append(String.format("%x:", ((bytes[i] & 0xff) << 8) | (bytes[i + 1] & 0xff)));
         }
         return prefix.append(":/64").toString();
      } catch (Exception e) {
         return UNKNOWN;
      }
   }
}
