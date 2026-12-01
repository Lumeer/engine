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
package io.lumeer.core.admin;

import static org.assertj.core.api.Assertions.assertThat;

import io.lumeer.api.model.User;
import io.lumeer.core.admin.UserCleanupSelection.Decision;
import io.lumeer.core.admin.UserCleanupSelection.Reason;
import io.lumeer.core.admin.UserCleanupSelection.Result;
import io.lumeer.core.admin.UserCleanupSelection.Rules;
import io.lumeer.core.admin.UserCleanupSelection.UserClass;

import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class UserCleanupSelectionTest {

   private static final String EXISTING_ORGANIZATION = "5aedf1030b4e0ec3f46502d1";
   private static final String DELETED_ORGANIZATION = "5aedf1030b4e0ec3f46502d2";

   private final ZonedDateTime now = ZonedDateTime.now().truncatedTo(ChronoUnit.SECONDS);
   private final List<User> users = new ArrayList<>();
   private final Set<String> existingOrganizations = new HashSet<>(Set.of(EXISTING_ORGANIZATION));
   private final Set<String> members = new HashSet<>();
   private final Map<String, ZonedDateTime> lastLogins = new HashMap<>();

   private Rules rules = Rules.of(12, List.of(), List.of(), List.of());

   @Test
   public void userWithExistingOrganizationIsMember() {
      final User user = user("member@example.com", now.minusYears(3), now.minusYears(2), DELETED_ORGANIZATION, EXISTING_ORGANIZATION);

      final Decision decision = decide(user);

      assertThat(decision.getUserClass()).isEqualTo(UserClass.MEMBER);
      assertThat(decision.getReason()).isNull();
      assertThat(decision.getUser()).isSameAs(user);
   }

   @Test
   public void userNamedInPermissionsOrGroupsOfExistingOrganizationIsMember() {
      final User user = user("named@example.com", now.minusYears(3), now.minusYears(2));
      members.add(user.getId());

      assertThat(decide(user).getUserClass()).isEqualTo(UserClass.MEMBER);
   }

   @Test
   public void userOfDeletedOrganizationsOnlyIsNotMember() {
      final User deleted = user("deleted@example.com", now.minusYears(3), now.minusYears(2), DELETED_ORGANIZATION);
      final User empty = user("empty@example.com", now.minusYears(3), now.minusYears(2));
      final User noList = user("nolist@example.com", now.minusYears(3), now.minusYears(2));
      noList.setOrganizations(null);

      assertThat(decide(deleted).getUserClass()).isEqualTo(UserClass.CANDIDATE);
      assertThat(decide(empty).getUserClass()).isEqualTo(UserClass.CANDIDATE);
      assertThat(decide(noList).getUserClass()).isEqualTo(UserClass.CANDIDATE);
   }

   @Test
   public void recentLoginProtects() {
      final User recent = user("recent@example.com", now.minusYears(3), now.minusMonths(11));
      final User old = user("old@example.com", now.minusYears(3), now.minusMonths(13));

      final Decision protectedUser = decide(recent);
      assertThat(protectedUser.getUserClass()).isEqualTo(UserClass.PROTECTED);
      assertThat(protectedUser.getReason()).isEqualTo(Reason.RECENT_LOGIN);
      assertThat(protectedUser.getLastLogin()).isEqualTo(now.minusMonths(11));

      final Decision candidate = decide(old);
      assertThat(candidate.getUserClass()).isEqualTo(UserClass.CANDIDATE);
      assertThat(candidate.getReason()).isNull();
      assertThat(candidate.getLastLogin()).isEqualTo(now.minusMonths(13));
      assertThat(candidate.getCreatedAt().toInstant()).isEqualTo(now.minusYears(3).toInstant());
   }

   @Test
   public void loginExactlyAtTheEndOfThePeriodStillProtects() {
      final User edge = user("edge@example.com", now.minusYears(3), now.minusMonths(12));
      final User justOver = user("over@example.com", now.minusYears(3), now.minusMonths(12).minusSeconds(1));

      assertThat(decide(edge).getReason()).isEqualTo(Reason.RECENT_LOGIN);
      assertThat(decide(justOver).getUserClass()).isEqualTo(UserClass.CANDIDATE);
   }

   @Test
   public void monthsNeverGoBelowTheShortestPeriod() {
      final User user = user("halfyear@example.com", now.minusYears(3), now.minusMonths(6));
      final User invited = user("invited@example.com", now.minusMonths(6), null);

      rules = Rules.of(1, List.of(), List.of(), List.of());
      assertThat(rules.getMonths()).isEqualTo(InactiveOrganizations.MIN_MONTHS);
      assertThat(decide(user).getReason()).isEqualTo(Reason.RECENT_LOGIN);
      assertThat(decide(invited).getReason()).isEqualTo(Reason.NEW_ACCOUNT);

      rules = Rules.of(-5, List.of(), List.of(), List.of());
      assertThat(rules.getMonths()).isEqualTo(InactiveOrganizations.MIN_MONTHS);
      assertThat(decide(user).getReason()).isEqualTo(Reason.RECENT_LOGIN);

      assertThat(Rules.of(24, List.of(), List.of(), List.of()).getMonths()).isEqualTo(24);
   }

   @Test
   public void neverLoggedInIsJudgedByTheAgeOfTheAccount() {
      final User invited = user("invited@example.com", now.minusWeeks(1), null);
      final User forgotten = user("forgotten@example.com", now.minusYears(3), null);

      final Decision young = decide(invited);
      assertThat(young.getUserClass()).isEqualTo(UserClass.PROTECTED);
      assertThat(young.getReason()).isEqualTo(Reason.NEW_ACCOUNT);
      assertThat(young.getLastLogin()).isNull();
      assertThat(young.getCreatedAt().toInstant()).isEqualTo(now.minusWeeks(1).toInstant());

      final Decision old = decide(forgotten);
      assertThat(old.getUserClass()).isEqualTo(UserClass.CANDIDATE);
      assertThat(old.getLastLogin()).isNull();
   }

   @Test
   public void userOfUnknownAgeWithoutLoginIsKept() {
      final User legacy = new User("legacy@example.com");
      legacy.setId("not-an-object-id");
      final User noId = new User("noid@example.com");

      final Decision decision = decide(legacy);
      assertThat(decision.getUserClass()).isEqualTo(UserClass.PROTECTED);
      assertThat(decision.getReason()).isEqualTo(Reason.UNKNOWN_AGE);
      assertThat(decision.getCreatedAt()).isNull();

      assertThat(decide(noId).getReason()).isEqualTo(Reason.UNKNOWN_AGE);
   }

   @Test
   public void userOfUnknownAgeIsJudgedByTheLogin() {
      final User legacy = new User("legacy@example.com");
      legacy.setId("not-an-object-id");

      lastLogins.put(legacy.getId(), now.minusMonths(13));
      assertThat(decide(legacy).getUserClass()).isEqualTo(UserClass.CANDIDATE);

      lastLogins.put(legacy.getId(), now.minusMonths(2));
      assertThat(decide(legacy).getReason()).isEqualTo(Reason.RECENT_LOGIN);
   }

   @Test
   public void administratorIsProtected() {
      rules = Rules.of(12, List.of("other@example.com", "Admin@Example.com"), List.of(), List.of());
      final User admin = user("  ADMIN@example.COM ", now.minusYears(3), now.minusYears(2));
      final User other = user("someone@example.com", now.minusYears(3), now.minusYears(2));

      final Decision decision = decide(admin);
      assertThat(decision.getUserClass()).isEqualTo(UserClass.PROTECTED);
      assertThat(decision.getReason()).isEqualTo(Reason.ADMINISTRATOR);
      assertThat(decide(other).getUserClass()).isEqualTo(UserClass.CANDIDATE);
   }

   @Test
   public void whitelistedEmailAndDomainAreProtected() {
      rules = Rules.of(12, List.of(), List.of(" Friend@Example.com "), List.of(" Partner.Example.ORG"));
      final User friend = user("FRIEND@example.com", now.minusYears(3), now.minusYears(2));
      final User partner = user("anyone@PARTNER.example.org ", now.minusYears(3), null);
      final User stranger = user("friend@partner.example.net", now.minusYears(3), now.minusYears(2));

      assertThat(decide(friend).getUserClass()).isEqualTo(UserClass.PROTECTED);
      assertThat(decide(friend).getReason()).isEqualTo(Reason.WHITELISTED_EMAIL);
      assertThat(decide(partner).getUserClass()).isEqualTo(UserClass.PROTECTED);
      assertThat(decide(partner).getReason()).isEqualTo(Reason.WHITELISTED_DOMAIN);
      assertThat(decide(stranger).getUserClass()).isEqualTo(UserClass.CANDIDATE);
   }

   @Test
   public void blankConfigurationProtectsNobody() {
      final User user = user("someone@example.com", now.minusYears(3), now.minusYears(2));
      final User noDomain = user("nodomain@", now.minusYears(3), now.minusYears(2));

      rules = Rules.of(12, List.of(""), List.of("", "  "), List.of(" "));
      assertThat(decide(user).getUserClass()).isEqualTo(UserClass.CANDIDATE);
      assertThat(decide(noDomain).getUserClass()).isEqualTo(UserClass.CANDIDATE);

      rules = Rules.of(12, null, null, null);
      assertThat(decide(user).getUserClass()).isEqualTo(UserClass.CANDIDATE);

      rules = Rules.of(12, Arrays.asList("admin@example.com", null), Arrays.asList((String) null), Arrays.asList((String) null));
      assertThat(decide(user).getUserClass()).isEqualTo(UserClass.CANDIDATE);
   }

   @Test
   public void userWithoutEmailIsKept() {
      final User noEmail = user(null, now.minusYears(3), now.minusYears(2));
      final User blank = user("  ", now.minusYears(3), now.minusYears(2));

      assertThat(decide(noEmail).getUserClass()).isEqualTo(UserClass.PROTECTED);
      assertThat(decide(noEmail).getReason()).isEqualTo(Reason.NO_EMAIL);
      assertThat(decide(blank).getReason()).isEqualTo(Reason.NO_EMAIL);
   }

   @Test
   public void incompleteDataKeepsEveryUser() {
      final User member = user("member@example.com", now.minusYears(3), now.minusYears(2), EXISTING_ORGANIZATION);
      final User old = user("old@example.com", now.minusYears(3), now.minusYears(2));
      final User never = user("never@example.com", now.minusYears(3), null);

      final Result result = UserCleanupSelection.select(users, existingOrganizations, members, false, lastLogins, rules, now);

      assertThat(result.getCandidates()).isEmpty();
      assertThat(result.getCandidateUsers()).isEmpty();
      assertThat(classOf(result, member)).isEqualTo(UserClass.MEMBER);
      assertThat(reasonOf(result, old)).isEqualTo(Reason.INCOMPLETE_DATA);
      assertThat(reasonOf(result, never)).isEqualTo(Reason.INCOMPLETE_DATA);
      assertThat(result.getProtectedCounts()).containsEntry(Reason.INCOMPLETE_DATA, 2);
   }

   @Test
   public void missingInputsKeepEveryUser() {
      user("old@example.com", now.minusYears(3), now.minusYears(2));
      user("never@example.com", now.minusYears(3), null);

      assertThat(UserCleanupSelection.select(users, null, members, true, lastLogins, rules, now).getCandidates()).isEmpty();
      assertThat(UserCleanupSelection.select(users, existingOrganizations, null, true, lastLogins, rules, now).getCandidates()).isEmpty();
      assertThat(UserCleanupSelection.select(users, existingOrganizations, members, true, null, rules, now).getCandidates()).isEmpty();
      assertThat(UserCleanupSelection.select(users, existingOrganizations, members, true, lastLogins, rules, now).getCandidates()).hasSize(2);
      assertThat(UserCleanupSelection.select(null, existingOrganizations, members, true, lastLogins, rules, now).getUsersCount()).isZero();
   }

   @Test
   public void reasonsHaveFixedPrecedence() {
      rules = Rules.of(12, List.of("admin@example.com"), List.of("admin@example.com", "friend@example.com"), List.of("example.com"));
      final User admin = user("admin@example.com", now.minusWeeks(1), now.minusDays(1));
      final User friend = user("friend@example.com", now.minusWeeks(1), now.minusDays(1));
      final User colleague = user("colleague@example.com", now.minusWeeks(1), now.minusDays(1));
      final User noEmail = user(null, now.minusWeeks(1), now.minusDays(1));

      assertThat(decide(admin).getReason()).isEqualTo(Reason.ADMINISTRATOR);
      assertThat(decide(friend).getReason()).isEqualTo(Reason.WHITELISTED_EMAIL);
      assertThat(decide(colleague).getReason()).isEqualTo(Reason.WHITELISTED_DOMAIN);
      assertThat(decide(noEmail).getReason()).isEqualTo(Reason.NO_EMAIL);
      assertThat(UserCleanupSelection.classify(admin, existingOrganizations, members, false, lastLogins, rules, now).getReason()).isEqualTo(Reason.INCOMPLETE_DATA);
   }

   @Test
   public void resultSummarizesAllUsers() {
      rules = Rules.of(12, List.of("admin@example.com"), List.of(), List.of("partner.example.org"));
      final User member = user("member@example.com", now.minusYears(3), now.minusYears(2), EXISTING_ORGANIZATION);
      final User named = user("named@example.com", now.minusYears(3), null);
      members.add(named.getId());
      user("admin@example.com", now.minusYears(3), now.minusYears(2));
      user("one@partner.example.org", now.minusYears(3), now.minusYears(2));
      user("two@partner.example.org", now.minusYears(3), now.minusYears(2));
      user("recent@example.com", now.minusYears(3), now.minusMonths(1));
      user("invited@example.com", now.minusWeeks(1), null);
      final User old = user("old@example.com", now.minusYears(3), now.minusMonths(13), DELETED_ORGANIZATION);
      final User forgotten = user("forgotten@example.com", now.minusYears(2), null);
      users.add(null);

      final Result result = UserCleanupSelection.select(users, existingOrganizations, members, true, lastLogins, rules, now);

      assertThat(result.getMonths()).isEqualTo(12);
      assertThat(result.getUsersCount()).isEqualTo(9);
      assertThat(result.getMembersCount()).isEqualTo(2);
      assertThat(result.getWithoutOrganizationCount()).isEqualTo(7);
      assertThat(result.getProtectedCount()).isEqualTo(5);
      assertThat(result.getProtectedCounts()).containsOnly(
            Map.entry(Reason.INCOMPLETE_DATA, 0), Map.entry(Reason.NO_EMAIL, 0), Map.entry(Reason.UNKNOWN_AGE, 0),
            Map.entry(Reason.ADMINISTRATOR, 1), Map.entry(Reason.WHITELISTED_EMAIL, 0), Map.entry(Reason.WHITELISTED_DOMAIN, 2),
            Map.entry(Reason.RECENT_LOGIN, 1), Map.entry(Reason.NEW_ACCOUNT, 1));
      assertThat(result.getDecisions()).hasSize(9);
      assertThat(classOf(result, member)).isEqualTo(UserClass.MEMBER);
      assertThat(classOf(result, named)).isEqualTo(UserClass.MEMBER);

      assertThat(result.getCandidateUsers()).containsExactly(old, forgotten);
      assertThat(result.getCandidates()).extracting(candidate -> candidate.getUser().getEmail()).containsExactly("old@example.com", "forgotten@example.com");
      assertThat(result.getCandidates().get(0).getLastLogin()).isEqualTo(now.minusMonths(13));
      assertThat(result.getCandidates().get(0).getCreatedAt().toInstant()).isEqualTo(now.minusYears(3).toInstant());
      assertThat(result.getCandidates().get(1).getLastLogin()).isNull();
      assertThat(result.getCandidates().get(1).getCreatedAt().toInstant()).isEqualTo(now.minusYears(2).toInstant());
   }

   @Test
   public void readsAccountCreationFromTheId() {
      final String id = new ObjectId(Date.from(now.minusDays(40).toInstant())).toHexString();

      assertThat(UserCleanupSelection.accountCreation(id).toInstant()).isEqualTo(now.minusDays(40).toInstant());
      assertThat(UserCleanupSelection.accountCreation("user1")).isNull();
      assertThat(UserCleanupSelection.accountCreation("")).isNull();
      assertThat(UserCleanupSelection.accountCreation(null)).isNull();
   }

   private Decision decide(final User user) {
      return UserCleanupSelection.classify(user, existingOrganizations, members, true, lastLogins, rules, now);
   }

   private UserClass classOf(final Result result, final User user) {
      return decisionOf(result, user).getUserClass();
   }

   private Reason reasonOf(final Result result, final User user) {
      return decisionOf(result, user).getReason();
   }

   private Decision decisionOf(final Result result, final User user) {
      return result.getDecisions().stream().filter(decision -> decision.getUser() == user).findFirst().orElseThrow();
   }

   private User user(final String email, final ZonedDateTime created, final ZonedDateTime lastLogin, final String... organizations) {
      final User user = new User(email);
      user.setId(new ObjectId(Date.from(created.toInstant())).toHexString());
      user.setOrganizations(new HashSet<>(Set.of(organizations)));
      users.add(user);
      if (lastLogin != null) {
         lastLogins.put(user.getId(), lastLogin);
      }
      return user;
   }
}
