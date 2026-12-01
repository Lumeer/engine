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
package io.lumeer.core.facade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.lumeer.api.model.User;
import io.lumeer.api.model.UserCleanupIdentity;
import io.lumeer.api.model.UserCleanupLeftover;
import io.lumeer.api.model.UserCleanupPreview;
import io.lumeer.core.admin.UserCleanupSelection;
import io.lumeer.core.auth.Auth0Filter;
import io.lumeer.core.auth.Auth0RemoverConfiguration;

import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jakarta.servlet.ServletContext;

public class AdminCleanupFacadeTest {

   private static final String ORGANIZATION = "5aedf1030b4e0ec3f46502d1";

   private final ZonedDateTime now = ZonedDateTime.now().truncatedTo(ChronoUnit.SECONDS);

   @Test
   public void previewHoldsCountsAndCandidates() {
      final User member = user("member@example.com", now.minusYears(3), ORGANIZATION);
      final User recent = user("recent@example.com", now.minusYears(3));
      final User admin = user("admin@example.com", now.minusYears(3));
      final User fresh = user("fresh@example.com", now.minusDays(7));
      final User away = user("away@example.com", now.minusYears(3));
      final User never = user("never@example.com", now.minusYears(2));
      final Map<String, ZonedDateTime> lastLogins = Map.of(recent.getId(), now.minusMonths(1), away.getId(), now.minusMonths(20));

      final UserCleanupSelection.Result result = UserCleanupSelection.select(List.of(member, recent, admin, fresh, away, never), Set.of(ORGANIZATION), Set.of(), true,
            lastLogins, UserCleanupSelection.Rules.of(3, List.of(" Admin@Example.com "), List.of(), List.of()), now);
      final UserCleanupPreview preview = AdminCleanupFacade.toPreview(result);

      assertThat(preview.getMonths()).isEqualTo(9);
      assertThat(preview.getUsersCount()).isEqualTo(6);
      assertThat(preview.getMembersCount()).isEqualTo(1);
      assertThat(preview.getWithoutOrganizationCount()).isEqualTo(5);
      assertThat(preview.getProtectedCount()).isEqualTo(3);
      assertThat(preview.getCandidatesCount()).isEqualTo(2);
      assertThat(preview.getProtectedCounts()).containsOnlyKeys("INCOMPLETE_DATA", "NO_EMAIL", "ADMINISTRATOR", "WHITELISTED_EMAIL", "WHITELISTED_DOMAIN",
            "RECENT_LOGIN", "NEW_ACCOUNT", "UNKNOWN_AGE");
      assertThat(preview.getProtectedCounts()).containsEntry("ADMINISTRATOR", 1).containsEntry("RECENT_LOGIN", 1).containsEntry("NEW_ACCOUNT", 1)
                                              .containsEntry("WHITELISTED_EMAIL", 0);

      assertThat(preview.getCandidates()).extracting(UserCleanupPreview.Candidate::getEmail).containsExactly("away@example.com", "never@example.com");
      final UserCleanupPreview.Candidate first = preview.getCandidates().get(0);
      assertThat(first.getId()).isEqualTo(away.getId());
      assertThat(first.getLastLogin()).isEqualTo(now.minusMonths(20).toInstant().toEpochMilli());
      assertThat(first.getCreatedAt()).isEqualTo(now.minusYears(3).toInstant().toEpochMilli());
      assertThat(preview.getCandidates().get(1).getLastLogin()).isNull();
   }

   @Test
   public void pendingRecordIsNotAttemptedUnlessTheJobRuns() {
      final UserCleanupIdentity pending = new UserCleanupIdentity("auth0|1", "5aedf1030b4e0ec3f46502aa", "gone@example.com", UserCleanupIdentity.State.PENDING, null, now, now.plusSeconds(5));
      final UserCleanupIdentity failed = new UserCleanupIdentity("auth0|2", "5aedf1030b4e0ec3f46502aa", "gone@example.com", UserCleanupIdentity.State.FAILED, "refused", now, now);

      final UserCleanupLeftover notAttempted = AdminCleanupFacade.toLeftover(pending, false, true);
      assertThat(notAttempted.getState()).isEqualTo(UserCleanupLeftover.State.NOT_ATTEMPTED);
      assertThat(notAttempted.getAuthId()).isEqualTo("auth0|1");
      assertThat(notAttempted.getUserId()).isEqualTo("5aedf1030b4e0ec3f46502aa");
      assertThat(notAttempted.getEmail()).isEqualTo("gone@example.com");
      assertThat(notAttempted.getError()).isNull();
      assertThat(notAttempted.getCreatedAt()).isEqualTo(now.toInstant().toEpochMilli());
      assertThat(notAttempted.getUpdatedAt()).isEqualTo(now.plusSeconds(5).toInstant().toEpochMilli());
      assertThat(notAttempted.isInUse()).isTrue();

      assertThat(AdminCleanupFacade.toLeftover(pending, true, false).getState()).isEqualTo(UserCleanupLeftover.State.PENDING);

      final UserCleanupLeftover refused = AdminCleanupFacade.toLeftover(failed, true, false);
      assertThat(refused.getState()).isEqualTo(UserCleanupLeftover.State.FAILED);
      assertThat(refused.getError()).isEqualTo("refused");
      assertThat(refused.isInUse()).isFalse();
      assertThat(AdminCleanupFacade.toLeftover(failed, false, false).getState()).isEqualTo(UserCleanupLeftover.State.FAILED);
   }

   @Test
   public void recordWithoutStateOrTimesIsListedAsNotAttempted() {
      final UserCleanupLeftover leftover = AdminCleanupFacade.toLeftover(new UserCleanupIdentity("auth0|3", null, null, null, null, null, null), false, false);

      assertThat(leftover.getState()).isEqualTo(UserCleanupLeftover.State.NOT_ATTEMPTED);
      assertThat(leftover.getCreatedAt()).isNull();
      assertThat(leftover.getUpdatedAt()).isNull();
   }

   @Test
   public void auth0ConfigurationIsReadFromTheServletContext() {
      final ServletContext context = mock(ServletContext.class);
      when(context.getInitParameter(Auth0Filter.DOMAIN_PARAMETER)).thenReturn("tenant.example.com");
      when(context.getInitParameter(Auth0Filter.BACKEND_CLIENT_ID_PARAMETER)).thenReturn("client");
      when(context.getInitParameter(Auth0Filter.BACKEND_CLIENT_SECRET_PARAMETER)).thenReturn("secret");

      final Auth0RemoverConfiguration configuration = AdminCleanupFacade.auth0Configuration(context, false, " TRUE ");

      assertThat(configuration.getDomain()).isEqualTo("tenant.example.com");
      assertThat(configuration.getBackendClientId()).isEqualTo("client");
      assertThat(configuration.getBackendClientSecret()).isEqualTo("secret");
      assertThat(configuration.isSecurityOff()).isFalse();
      assertThat(configuration.isDeletionEnabled()).isTrue();
   }

   @Test
   public void auth0DeletionIsOffUnlessSetToTrue() {
      final ServletContext context = mock(ServletContext.class);

      for (final String value : new String[] { null, "", "false", "yes", "1" }) {
         assertThat(AdminCleanupFacade.auth0Configuration(context, false, value).isDeletionEnabled()).isFalse();
      }
   }

   @Test
   public void missingAuth0ConfigurationDoesNotSwitchSecurityOff() {
      final Auth0RemoverConfiguration configuration = AdminCleanupFacade.auth0Configuration(mock(ServletContext.class), false, "true");

      assertThat(configuration.isSecurityOff()).isFalse();
      assertThat(configuration.getDomain()).isNull();
      assertThat(configuration.getBackendClientId()).isNull();
      assertThat(configuration.getBackendClientSecret()).isNull();

      assertThat(AdminCleanupFacade.auth0Configuration(mock(ServletContext.class), true, null).isSecurityOff()).isTrue();
   }

   private User user(final String email, final ZonedDateTime createdAt, final String... organizations) {
      final User user = new User(email);
      user.setId(new ObjectId(Date.from(createdAt.toInstant())).toHexString());
      user.setOrganizations(Set.of(organizations));
      return user;
   }
}
