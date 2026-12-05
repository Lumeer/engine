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

import java.util.List;
import java.util.Optional;

public class TokenAudiencesTest {

   private static final String APP = "https://app.lumeer.test/";
   private static final String ENGINE = "https://engine.lumeer.test/lumeer-engine";
   private static final String PROFILE = "https://lumeer.test/userinfo";

   @Test
   public void tokenForListedAudienceIsAccepted() {
      final TokenAudiences audiences = new TokenAudiences(APP + " , " + ENGINE + ",");

      assertThat(audiences.isChecked()).isTrue();
      assertThat(audiences.getAudiences()).containsExactly(APP, ENGINE);
      assertThat(audiences.accepts(List.of(APP, PROFILE))).isTrue();
      assertThat(audiences.accepts(List.of(ENGINE))).isTrue();
   }

   @Test
   public void tokenForAnotherAudienceIsRefused() {
      final TokenAudiences audiences = new TokenAudiences(APP);

      assertThat(audiences.accepts(List.of("https://other-api.test/", PROFILE))).isFalse();
      assertThat(audiences.accepts(List.of(PROFILE))).isFalse();
      assertThat(audiences.accepts(List.of())).isFalse();
      assertThat(audiences.accepts(null)).isFalse();
   }

   @Test
   public void audienceIsComparedExactly() {
      final TokenAudiences audiences = new TokenAudiences(APP);

      assertThat(audiences.accepts(List.of("https://app.lumeer.test"))).isFalse();
      assertThat(audiences.accepts(List.of("https://APP.lumeer.test/"))).isFalse();
      assertThat(audiences.accepts(List.of(APP + "extra"))).isFalse();
   }

   @Test
   public void withoutListTheAudienceIsNotChecked() {
      for (final TokenAudiences audiences : List.of(new TokenAudiences(null), new TokenAudiences(" , "), TokenAudiences.fromConfiguration(Optional.empty()))) {
         assertThat(audiences.isChecked()).isFalse();
         assertThat(audiences.accepts(List.of("https://other-api.test/"))).isTrue();
         assertThat(audiences.accepts(null)).isTrue();
      }
   }
}
