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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import jakarta.servlet.http.HttpServletRequest;

public class CorsPolicyTest {

   private static final String APP = "https://app.example.com";

   private final List<String> logLines = new ArrayList<>();
   private final Handler logHandler = new Handler() {
      @Override
      public void publish(final LogRecord record) {
         logLines.add(record.getMessage());
      }

      @Override
      public void flush() {
      }

      @Override
      public void close() {
      }
   };

   @BeforeEach
   public void setUp() {
      final Logger logger = Logger.getLogger(CorsPolicy.class.getName());
      logger.addHandler(logHandler);
      // the tests report thousands of origins; keep them out of the build log, which has a maximum length on CI
      logger.setUseParentHandlers(false);
   }

   @AfterEach
   public void tearDown() {
      final Logger logger = Logger.getLogger(CorsPolicy.class.getName());
      logger.removeHandler(logHandler);
      logger.setUseParentHandlers(true);
   }

   @Test
   public void originMustMatchExactly() {
      final CorsPolicy policy = new CorsPolicy(APP + " , http://localhost:7000", "true");

      assertThat(policy.isAllowedOrigin(APP)).isTrue();
      assertThat(policy.isAllowedOrigin("http://localhost:7000")).isTrue();
      assertThat(policy.isAllowedOrigin(null)).isFalse();
      assertThat(policy.isAllowedOrigin("")).isFalse();
      assertThat(policy.isAllowedOrigin("null")).isFalse();
      assertThat(policy.isAllowedOrigin("http://app.example.com")).isFalse();
      assertThat(policy.isAllowedOrigin("https://app.example.com:8443")).isFalse();
      assertThat(policy.isAllowedOrigin("https://app.example.com.evil.test")).isFalse();
      assertThat(policy.isAllowedOrigin("https://app.example.com/")).isFalse();
      assertThat(policy.isAllowedOrigin(" https://app.example.com")).isFalse();
      assertThat(policy.isAllowedOrigin("http://localhost:7001")).isFalse();
      assertThat(policy.isAllowedOrigin("http://localhost")).isFalse();
   }

   @Test
   public void configuredOriginsAreNormalizedAndInvalidOnesIgnored() {
      final CorsPolicy policy = new CorsPolicy("HTTPS://App.Example.com/, *, null, https://with.path.example.com/app, app.example.org, https://user@host.example.com,,", "true");

      assertThat(policy.getAllowedOrigins()).containsExactly(APP);
      assertThat(logLines.stream().filter(line -> line.startsWith("Ignoring")).collect(Collectors.toList())).hasSize(5);
   }

   @Test
   public void missingValuesFailClosed() {
      final CorsPolicy policy = CorsPolicy.fromConfiguration(Optional.empty(), Optional.empty());

      assertThat(policy.isEnforced()).isTrue();
      assertThat(policy.getAllowedOrigins()).isEmpty();
      assertThat(policy.isAllowedOrigin(APP)).isFalse();
      assertThat(logLines).anyMatch(line -> line.contains("enforce") && line.contains("[]"));
   }

   @Test
   public void onlyExplicitFalseIsReportOnly() {
      assertThat(new CorsPolicy(APP, "false").isEnforced()).isFalse();
      assertThat(new CorsPolicy(APP, " False ").isEnforced()).isFalse();
      assertThat(new CorsPolicy(APP, "true").isEnforced()).isTrue();
      assertThat(new CorsPolicy(APP, "").isEnforced()).isTrue();
      assertThat(new CorsPolicy(APP, "no").isEnforced()).isTrue();
      assertThat(new CorsPolicy(APP, null).isEnforced()).isTrue();
   }

   @Test
   public void decisions() {
      final CorsPolicy enforce = new CorsPolicy(APP, "true");
      final CorsPolicy report = new CorsPolicy(APP, "false");
      final String other = "https://other.example.com";

      for (final CorsPolicy policy : new CorsPolicy[] { enforce, report }) {
         assertThat(policy.decide(null, true, false)).isEqualTo(CorsPolicy.Decision.NONE);
         assertThat(policy.decide("", false, false)).isEqualTo(CorsPolicy.Decision.NONE);
         assertThat(policy.decide(APP, false, false)).isEqualTo(CorsPolicy.Decision.ALLOW_LISTED);
         assertThat(policy.decide(APP, true, false)).isEqualTo(CorsPolicy.Decision.ALLOW_LISTED);
         assertThat(policy.decide(APP, false, true)).isEqualTo(CorsPolicy.Decision.ALLOW_LISTED);
         assertThat(policy.decide(other, false, true)).isEqualTo(CorsPolicy.Decision.NONE);
      }

      assertThat(enforce.decide(other, false, false)).isEqualTo(CorsPolicy.Decision.NONE);
      assertThat(enforce.decide(other, true, false)).isEqualTo(CorsPolicy.Decision.PUBLIC);
      assertThat(enforce.decide("null", true, false)).isEqualTo(CorsPolicy.Decision.PUBLIC);
      assertThat(report.decide(other, false, false)).isEqualTo(CorsPolicy.Decision.REPORT_ONLY);
      assertThat(report.decide(other, true, false)).isEqualTo(CorsPolicy.Decision.REPORT_ONLY);
   }

   @Test
   public void enforceModeDoesNotReportOrigins() {
      final CorsPolicy policy = new CorsPolicy(APP, "true");

      policy.decide("https://other.example.com", false, false);

      assertThat(logLines).isEmpty();
   }

   @Test
   public void reportedOriginsAreBoundedAndTheLimitIsSaidOnce() {
      final CorsPolicy policy = new CorsPolicy(APP, "false");

      for (int i = 0; i < CorsPolicy.MAX_REPORTED_ORIGINS + 50; i++) {
         policy.decide("https://o" + i + ".example.com", false, false);
         policy.decide("https://o" + i + ".example.com", false, false);
      }
      // served anyway, just not remembered and logged
      assertThat(policy.decide("https://late.example.com", false, false)).isEqualTo(CorsPolicy.Decision.REPORT_ONLY);

      assertThat(lines("would be refused")).hasSize(CorsPolicy.MAX_REPORTED_ORIGINS);
      assertThat(logLines).noneMatch(line -> line.contains("late.example.com"));
      final List<String> limitLines = lines("limit of");
      assertThat(limitLines).hasSize(1);
      assertThat(limitLines.get(0)).contains(String.valueOf(CorsPolicy.MAX_REPORTED_ORIGINS)).contains("until restart");
      assertThat(logLines).hasSize(CorsPolicy.MAX_REPORTED_ORIGINS + 1);
   }

   @Test
   public void limitIsNotSaidBeforeItIsReached() {
      final CorsPolicy policy = new CorsPolicy(APP, "false");

      for (int i = 0; i < CorsPolicy.MAX_REPORTED_ORIGINS - 1; i++) {
         policy.decide("https://o" + i + ".example.com", false, false);
      }
      assertThat(lines("limit of")).isEmpty();

      policy.decide("https://last.example.com", false, false);
      assertThat(lines("limit of")).hasSize(1);
      assertThat(lines("would be refused")).hasSize(CorsPolicy.MAX_REPORTED_ORIGINS);
   }

   @Test
   public void valuesThatAreNotOriginsAreServedAsBeforeButTakeNoSlotAndGiveNoLine() {
      final CorsPolicy policy = new CorsPolicy(APP, "false");
      final String[] garbage = { "null", "garbage", "https://", "https://other.example.com/path", "https://a.example.com https://b.example.com",
            "https://a.example.com,https://b.example.com", "HTTPS://other.example.com", "https://user@other.example.com", "*", " ", "//other.example.com" };

      for (int i = 0; i < CorsPolicy.MAX_REPORTED_ORIGINS + 50; i++) {
         for (final String value : garbage) {
            assertThat(policy.decide(value + (i == 0 ? "" : "?" + i), false, false)).as(value).isEqualTo(CorsPolicy.Decision.REPORT_ONLY);
            assertThat(policy.decide(value + (i == 0 ? "" : "?" + i), false, true)).as(value).isEqualTo(CorsPolicy.Decision.NONE);
         }
      }
      assertThat(logLines).isEmpty();

      // the log the operator relies on still works
      policy.decide("https://other.example.com", false, false);
      policy.decide("https://other.example.com", false, true);
      assertThat(lines("would be refused")).hasSize(1);
      assertThat(lines("refused on the auth endpoints")).hasSize(1);
      assertThat(lines("limit of")).isEmpty();
   }

   @Test
   public void refusalOnAuthEndpointsIsLoggedOncePerOriginInBothModes() {
      final String other = "https://other.example.com";

      for (final String enforce : new String[] { "true", "false" }) {
         logLines.clear();
         final CorsPolicy policy = new CorsPolicy(APP, enforce);

         assertThat(policy.decide(other, false, true)).isEqualTo(CorsPolicy.Decision.NONE);
         assertThat(policy.decide(other, false, true)).isEqualTo(CorsPolicy.Decision.NONE);
         assertThat(policy.decide("https://third.example.com", false, true)).isEqualTo(CorsPolicy.Decision.NONE);
         // neither an allow-listed nor a missing origin is refused
         policy.decide(APP, false, true);
         policy.decide(null, false, true);
         policy.decide("", false, true);

         assertThat(logLines).as(enforce).containsExactly(
               "CORS: origin 'https://other.example.com' is not in cors_allowed_origins and is refused on the auth endpoints.",
               "CORS: origin 'https://third.example.com' is not in cors_allowed_origins and is refused on the auth endpoints.");
      }
   }

   @Test
   public void refusalOnAuthEndpointsIsLoggedAtWarning() {
      final List<LogRecord> records = new ArrayList<>();
      final Handler handler = new Handler() {
         @Override
         public void publish(final LogRecord record) {
            records.add(record);
         }

         @Override
         public void flush() {
         }

         @Override
         public void close() {
         }
      };
      Logger.getLogger(CorsPolicy.class.getName()).addHandler(handler);
      try {
         new CorsPolicy(APP, "true").decide("https://other.example.com", false, true);
      } finally {
         Logger.getLogger(CorsPolicy.class.getName()).removeHandler(handler);
      }

      assertThat(records).hasSize(1);
      assertThat(records.get(0).getLevel()).isEqualTo(Level.WARNING);
   }

   @Test
   public void oneOriginAppearsOnceInEachOfTheTwoLogs() {
      final CorsPolicy policy = new CorsPolicy(APP, "false");
      final String other = "https://other.example.com";

      for (int i = 0; i < 3; i++) {
         policy.decide(other, false, false);
         policy.decide(other, false, true);
      }

      assertThat(lines("would be refused")).hasSize(1);
      assertThat(lines("refused on the auth endpoints")).hasSize(1);
      assertThat(logLines).hasSize(2);
   }

   @Test
   public void refusalsOnAuthEndpointsShareTheLimit() {
      final CorsPolicy policy = new CorsPolicy(APP, "false");

      for (int i = 0; i < CorsPolicy.MAX_REPORTED_ORIGINS; i++) {
         policy.decide("https://o" + i + ".example.com", false, i % 2 == 0);
      }
      assertThat(policy.decide("https://late.example.com", false, true)).isEqualTo(CorsPolicy.Decision.NONE);
      assertThat(policy.decide("https://late.example.com", false, false)).isEqualTo(CorsPolicy.Decision.REPORT_ONLY);

      assertThat(lines("would be refused")).hasSize(CorsPolicy.MAX_REPORTED_ORIGINS / 2);
      assertThat(lines("refused on the auth endpoints")).hasSize(CorsPolicy.MAX_REPORTED_ORIGINS / 2);
      assertThat(lines("limit of")).hasSize(1);
      assertThat(logLines).noneMatch(line -> line.contains("late.example.com"));
   }

   @Test
   public void refusedOriginIsCutAndCleanedInLogOfAuthEndpoints() {
      final CorsPolicy policy = new CorsPolicy(APP, "true");

      policy.decide("https://" + "a".repeat(5000) + ".example.com", false, true);
      policy.decide("https://ex\u0007am\u00e9ple.com", false, true);

      assertThat(logLines).hasSize(2);
      assertThat(logLines.get(0).length()).isLessThan(500);
      assertThat(logLines.get(1)).contains("'https://ex?am?ple.com'");
   }

   @Test
   public void longOriginIsCutInLog() {
      final CorsPolicy policy = new CorsPolicy(APP, "false");

      policy.decide("https://" + "a".repeat(5000) + ".example.com", false, false);

      assertThat(logLines).hasSize(1);
      assertThat(logLines.get(0).length()).isLessThan(500);
   }

   @Test
   public void recognisesPaths() {
      assertThat(CorsPolicy.isAuthEndpoint(path("/auth/refresh"))).isTrue();
      assertThat(CorsPolicy.isAuthEndpoint(path("/auth"))).isTrue();
      assertThat(CorsPolicy.isAuthEndpoint(path("/authors"))).isFalse();
      assertThat(CorsPolicy.isAuthEndpoint(path("/users/auth/x"))).isFalse();
      assertThat(CorsPolicy.isAuthEndpoint(path(null))).isFalse();

      assertThat(CorsPolicy.isPublicPath(path("/p/organizations/a/projects/b"))).isTrue();
      assertThat(CorsPolicy.isPublicPath(path("/templates/code"))).isTrue();
      assertThat(CorsPolicy.isPublicPath(path("/projects/p/1"))).isFalse();
      assertThat(CorsPolicy.isPublicPath(path("/pusher"))).isFalse();
      assertThat(CorsPolicy.isPublicPath(path("/auth/refresh"))).isFalse();
      assertThat(CorsPolicy.isPublicPath(path(null))).isFalse();
   }

   private List<String> lines(final String part) {
      return logLines.stream().filter(line -> line.contains(part)).collect(Collectors.toList());
   }

   private HttpServletRequest path(final String path) {
      final HttpServletRequest req = mock(HttpServletRequest.class);
      when(req.getPathInfo()).thenReturn(path);
      return req;
   }
}
