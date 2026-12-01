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

import io.lumeer.api.model.User;

import org.bson.types.ObjectId;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Tells which users belong to no organization any more and are not protected, so that they can be deleted.
 * The only place where these rules live, both the preview and the job ask here.
 */
public final class UserCleanupSelection {

   public enum UserClass {
      /** belongs to an organization that exists */
      MEMBER,
      /** belongs to no organization, but must be kept */
      PROTECTED,
      /** belongs to no organization and can be deleted */
      CANDIDATE
   }

   /**
    * Why a user without an organization is kept. When more reasons apply, the first one in this order is given.
    */
   public enum Reason {
      /** the data needed to decide could not be read completely */
      INCOMPLETE_DATA,
      /** the user has no email, so the administrators and the whitelists cannot be checked */
      NO_EMAIL,
      ADMINISTRATOR,
      WHITELISTED_EMAIL,
      WHITELISTED_DOMAIN,
      /** the last login is within the protection period */
      RECENT_LOGIN,
      /** never logged in and the account is younger than the protection period */
      NEW_ACCOUNT,
      /** never logged in and the age of the account cannot be told */
      UNKNOWN_AGE
   }

   private UserCleanupSelection() {
   }

   /**
    * Classifies all the users.
    *
    * @param existingOrganizationIds
    *       ids of all the organizations that exist
    * @param memberUserIds
    *       ids of all the users named in the permissions of an existing organization or in any of its teams, whatever their role
    * @param dataComplete
    *       false when anything of the above could not be read completely, nobody is a candidate then
    * @param lastLogins
    *       the most recent login by the id of the user, without the users who never logged in
    */
   public static Result select(final Collection<User> users, final Set<String> existingOrganizationIds, final Set<String> memberUserIds,
         final boolean dataComplete, final Map<String, ZonedDateTime> lastLogins, final Rules rules, final ZonedDateTime now) {
      Objects.requireNonNull(rules);
      final List<Decision> decisions = Objects.requireNonNullElse(users, List.<User>of()).stream()
                                              .filter(Objects::nonNull)
                                              .map(user -> classify(user, existingOrganizationIds, memberUserIds, dataComplete, lastLogins, rules, now))
                                              .collect(Collectors.toList());
      return new Result(rules.getMonths(), decisions);
   }

   /**
    * Classifies a single user, see {@link #select(Collection, Set, Set, boolean, Map, Rules, ZonedDateTime)}.
    */
   public static Decision classify(final User user, final Set<String> existingOrganizationIds, final Set<String> memberUserIds,
         final boolean dataComplete, final Map<String, ZonedDateTime> lastLogins, final Rules rules, final ZonedDateTime now) {
      Objects.requireNonNull(user);
      Objects.requireNonNull(rules);
      Objects.requireNonNull(now);

      final String userId = user.getId();
      final ZonedDateTime lastLogin = userId != null && lastLogins != null ? lastLogins.get(userId) : null;
      final ZonedDateTime createdAt = accountCreation(userId);

      if (isMember(user, existingOrganizationIds, memberUserIds)) {
         return new Decision(user, UserClass.MEMBER, null, lastLogin, createdAt);
      }

      final Reason reason = protection(user, dataComplete && existingOrganizationIds != null && memberUserIds != null && lastLogins != null,
            lastLogin, createdAt, rules, now);
      return new Decision(user, reason != null ? UserClass.PROTECTED : UserClass.CANDIDATE, reason, lastLogin, createdAt);
   }

   /**
    * @return when the account was created according to the id of the user, null when the id does not tell
    */
   public static ZonedDateTime accountCreation(final String userId) {
      if (userId == null || !ObjectId.isValid(userId)) {
         return null;
      }
      return ZonedDateTime.ofInstant(new ObjectId(userId).getDate().toInstant(), ZoneOffset.UTC);
   }

   private static boolean isMember(final User user, final Set<String> existingOrganizationIds, final Set<String> memberUserIds) {
      if (user.getId() != null && memberUserIds != null && memberUserIds.contains(user.getId())) {
         return true;
      }
      return existingOrganizationIds != null && user.getOrganizations() != null
            && user.getOrganizations().stream().anyMatch(id -> id != null && existingOrganizationIds.contains(id));
   }

   private static Reason protection(final User user, final boolean dataComplete, final ZonedDateTime lastLogin, final ZonedDateTime createdAt,
         final Rules rules, final ZonedDateTime now) {
      if (!dataComplete) {
         return Reason.INCOMPLETE_DATA;
      }

      final String email = InactiveOrganizations.normalizeEmail(user.getEmail());
      if (email.isEmpty()) {
         return Reason.NO_EMAIL;
      }
      if (rules.administratorEmails.contains(email)) {
         return Reason.ADMINISTRATOR;
      }
      if (rules.whitelistedEmails.contains(email)) {
         return Reason.WHITELISTED_EMAIL;
      }
      if (rules.whitelistedDomains.contains(InactiveOrganizations.emailDomain(email))) {
         return Reason.WHITELISTED_DOMAIN;
      }

      if (lastLogin != null) {
         return isWithinPeriod(lastLogin, rules.months, now) ? Reason.RECENT_LOGIN : null;
      }
      if (createdAt == null) {
         return Reason.UNKNOWN_AGE;
      }
      return isWithinPeriod(createdAt, rules.months, now) ? Reason.NEW_ACCOUNT : null;
   }

   private static boolean isWithinPeriod(final ZonedDateTime moment, final int months, final ZonedDateTime now) {
      return !moment.plusMonths(months).isBefore(now);
   }

   /**
    * The protection period and the emails that are never deleted, prepared for comparison.
    */
   public static final class Rules {

      private final int months;
      private final Set<String> administratorEmails;
      private final Set<String> whitelistedEmails;
      private final Set<String> whitelistedDomains;

      private Rules(final int months, final Set<String> administratorEmails, final Set<String> whitelistedEmails, final Set<String> whitelistedDomains) {
         this.months = months;
         this.administratorEmails = administratorEmails;
         this.whitelistedEmails = whitelistedEmails;
         this.whitelistedDomains = whitelistedDomains;
      }

      /**
       * @param months
       *       the protection period, raised to {@link InactiveOrganizations#MIN_MONTHS} when shorter
       */
      public static Rules of(final int months, final Collection<String> administratorEmails, final Collection<String> whitelistedEmails,
            final Collection<String> whitelistedDomains) {
         return new Rules(Math.max(months, InactiveOrganizations.MIN_MONTHS), InactiveOrganizations.normalizeEmails(administratorEmails),
               InactiveOrganizations.normalizeEmails(whitelistedEmails), InactiveOrganizations.normalizeEmails(whitelistedDomains));
      }

      /**
       * @return the protection period that is really used
       */
      public int getMonths() {
         return months;
      }
   }

   /**
    * What was decided about one user.
    */
   public static final class Decision {

      private final User user;
      private final UserClass userClass;
      private final Reason reason;
      private final ZonedDateTime lastLogin;
      private final ZonedDateTime createdAt;

      private Decision(final User user, final UserClass userClass, final Reason reason, final ZonedDateTime lastLogin, final ZonedDateTime createdAt) {
         this.user = user;
         this.userClass = userClass;
         this.reason = reason;
         this.lastLogin = lastLogin;
         this.createdAt = createdAt;
      }

      public User getUser() {
         return user;
      }

      public UserClass getUserClass() {
         return userClass;
      }

      /**
       * @return why the user is kept, null unless the user is {@link UserClass#PROTECTED}
       */
      public Reason getReason() {
         return reason;
      }

      /**
       * @return the most recent login, null when the user never logged in
       */
      public ZonedDateTime getLastLogin() {
         return lastLogin;
      }

      /**
       * @return when the account was created, null when the id of the user does not tell
       */
      public ZonedDateTime getCreatedAt() {
         return createdAt;
      }
   }

   /**
    * What was decided about all the users.
    */
   public static final class Result {

      private final int months;
      private final List<Decision> decisions;
      private final List<Decision> candidates;
      private final int membersCount;
      private final Map<Reason, Integer> protectedCounts;

      private Result(final int months, final List<Decision> decisions) {
         this.months = months;
         this.decisions = Collections.unmodifiableList(decisions);
         this.candidates = decisions.stream().filter(decision -> decision.getUserClass() == UserClass.CANDIDATE).collect(Collectors.toUnmodifiableList());
         this.membersCount = (int) decisions.stream().filter(decision -> decision.getUserClass() == UserClass.MEMBER).count();

         final Map<Reason, Integer> counts = new EnumMap<>(Reason.class);
         for (final Reason reason : Reason.values()) {
            counts.put(reason, 0);
         }
         decisions.stream().map(Decision::getReason).filter(Objects::nonNull).forEach(reason -> counts.merge(reason, 1, Integer::sum));
         this.protectedCounts = Collections.unmodifiableMap(counts);
      }

      /**
       * @return the protection period that was really used
       */
      public int getMonths() {
         return months;
      }

      /**
       * @return all the users in the order they were given
       */
      public List<Decision> getDecisions() {
         return decisions;
      }

      public int getUsersCount() {
         return decisions.size();
      }

      public int getMembersCount() {
         return membersCount;
      }

      /**
       * @return the number of users who belong to no existing organization, both the protected ones and the candidates
       */
      public int getWithoutOrganizationCount() {
         return decisions.size() - membersCount;
      }

      public int getProtectedCount() {
         return getWithoutOrganizationCount() - candidates.size();
      }

      /**
       * @return the number of protected users by the reason, with a zero for the reasons nobody has
       */
      public Map<Reason, Integer> getProtectedCounts() {
         return protectedCounts;
      }

      /**
       * @return the users that can be deleted, with their last login and the creation of their account
       */
      public List<Decision> getCandidates() {
         return candidates;
      }

      /**
       * @return the users that can be deleted
       */
      public List<User> getCandidateUsers() {
         return candidates.stream().map(Decision::getUser).collect(Collectors.toUnmodifiableList());
      }
   }
}
