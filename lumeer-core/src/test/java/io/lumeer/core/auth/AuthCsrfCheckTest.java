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

/**
 * The CSRF defence of the cookie-driven auth endpoints: the custom header and the origin of the request.
 */
public class AuthCsrfCheckTest {

   private static final String APP = "https://app.example.com";
   private static final String LOCAL = "http://localhost:7000";
   private static final String OTHER = "https://other.example.com";

   private final CorsPolicy policy = new CorsPolicy(APP + "," + LOCAL, "true");

   @Test
   public void headerHasItsName() {
      assertThat(AuthCsrfCheck.HEADER).isEqualTo("X-Lumeer-Auth");
   }

   @Test
   public void anyNonEmptyHeaderValueMeansNewShape() {
      assertThat(AuthCsrfCheck.isNewShape("1")).isTrue();
      assertThat(AuthCsrfCheck.isNewShape("anything")).isTrue();
      assertThat(AuthCsrfCheck.isNewShape(null)).isFalse();
      assertThat(AuthCsrfCheck.isNewShape("")).isFalse();
      assertThat(AuthCsrfCheck.isNewShape("  ")).isFalse();
   }

   @Test
   public void allowListedOriginWithHeaderPasses() {
      assertThat(AuthCsrfCheck.isAllowed("1", APP, null, policy)).isTrue();
      assertThat(AuthCsrfCheck.isAllowed("1", APP, "same-origin", policy)).isTrue();
      assertThat(AuthCsrfCheck.isAllowed("1", LOCAL, "same-site", policy)).isTrue();
      assertThat(AuthCsrfCheck.isAllowed("1", APP, "cross-site", policy)).isTrue();
   }

   @Test
   public void sameOriginRequestWithHeaderPasses() {
      assertThat(AuthCsrfCheck.isAllowed("1", null, "same-origin", policy)).isTrue();
      // the origin of the engine itself does not have to be on the list
      assertThat(AuthCsrfCheck.isAllowed("1", "https://engine.example.com", "same-origin", policy)).isTrue();
   }

   @Test
   public void sameSiteAloneIsNotEnough() {
      assertThat(AuthCsrfCheck.isAllowed("1", null, "same-site", policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", OTHER, "same-site", policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", "", "same-site", policy)).isFalse();
   }

   @Test
   public void missingHeaderIsRefusedWhateverTheOrigin() {
      for (final String header : new String[] { null, "", " " }) {
         assertThat(AuthCsrfCheck.isAllowed(header, APP, "same-origin", policy)).isFalse();
         assertThat(AuthCsrfCheck.isAllowed(header, APP, null, policy)).isFalse();
         assertThat(AuthCsrfCheck.isAllowed(header, null, "same-origin", policy)).isFalse();
      }
   }

   @Test
   public void unlistedOrUnknownOriginIsRefused() {
      assertThat(AuthCsrfCheck.isAllowed("1", OTHER, null, policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", OTHER, "cross-site", policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", "null", null, policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", "null", "cross-site", policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", null, null, policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", null, "none", policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", null, "cross-site", policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", APP + ".evil.test", null, policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", "http://app.example.com", null, policy)).isFalse();
   }

   @Test
   public void fetchSiteValueMustMatchExactly() {
      assertThat(AuthCsrfCheck.isAllowed("1", null, "same-origin, cross-site", policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", null, "same-originx", policy)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", null, "", policy)).isFalse();
   }

   @Test
   public void emptyAllowListLeavesOnlySameOrigin() {
      final CorsPolicy empty = new CorsPolicy(null, null);

      assertThat(AuthCsrfCheck.isAllowed("1", APP, null, empty)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", APP, "same-site", empty)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", APP, "same-origin", empty)).isTrue();
   }

   @Test
   public void reportOnlyModeDoesNotWeakenTheCheck() {
      final CorsPolicy reportOnly = new CorsPolicy(APP, "false");

      assertThat(AuthCsrfCheck.isAllowed("1", OTHER, null, reportOnly)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", OTHER, "same-site", reportOnly)).isFalse();
      assertThat(AuthCsrfCheck.isAllowed("1", APP, null, reportOnly)).isTrue();
   }
}
