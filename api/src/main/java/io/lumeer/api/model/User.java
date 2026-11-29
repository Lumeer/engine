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
package io.lumeer.api.model;

import io.lumeer.api.adapter.ZonedDateTimeAdapter;
import io.lumeer.api.adapter.ZonedDateTimeDeserializer;
import io.lumeer.api.exception.InsaneObjectException;
import io.lumeer.api.view.UserViews;
import io.lumeer.engine.api.data.DataDocument;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonView;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import javax.xml.bind.annotation.adapters.XmlJavaTypeAdapter;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class User implements HealthChecking {

   public static final String ID = "id";
   public static final String NAME = "name";
   public static final String EMAIL = "email";
   public static final String ORGANIZATIONS = "organizations";
   public static final String WISHES = "wishes";
   public static final String AGREEMENT = "agreement";
   public static final String AGREEMENT_DATE = "agreementDate";
   public static final String NEWSLETTER = "newsletter";
   public static final String WIZARD_DISMISSED = "wizard";
   public static final String REFERRAL = "referral";
   public static final String AFFILIATE_PARTNER = "affiliatePartner";
   public static final String EMAIL_VERIFIED = "emailVerified";
   public static final String NOTIFICATIONS_SETTINGS = "notifications";
   public static final String HINTS = "hints";
   public static final String TIME_ZONE = "timeZone";
   public static final String ONBOARDING = "onboarding";
   public static final String ADMIN = "admin";

   @JsonView(UserViews.DefaultView.class)
   private String id;

   @JsonView(UserViews.DefaultView.class)
   private String name;

   @JsonView(UserViews.DefaultView.class)
   private String email;

   @JsonIgnore
   private Set<String> authIds;

   @JsonView(UserViews.DefaultView.class)
   private Set<String> organizations;

   @JsonView(UserViews.FullView.class)
   private DefaultWorkspace defaultWorkspace;

   @JsonView(UserViews.FullView.class)
   private Boolean agreement;

   @JsonView(UserViews.FullView.class)
   @XmlJavaTypeAdapter(ZonedDateTimeAdapter.class)
   @JsonDeserialize(using = ZonedDateTimeDeserializer.class)
   private ZonedDateTime agreementDate;

   @JsonView(UserViews.FullView.class)
   private Boolean newsletter;

   @JsonView(UserViews.FullView.class)
   private Boolean wizardDismissed;

   @JsonView(UserViews.DefaultView.class)
   private String referral;

   @JsonView(UserViews.DefaultView.class)
   @JsonProperty(AFFILIATE_PARTNER)
   private boolean affiliatePartner = false;

   @JsonView(UserViews.DefaultView.class)
   @JsonProperty(EMAIL_VERIFIED)
   private boolean emailVerified = false;

   @JsonView(UserViews.DefaultView.class)
   @JsonProperty(NOTIFICATIONS_SETTINGS)
   private NotificationsSettings notifications;

   private List<String> wishes;

   @JsonView(UserViews.DefaultView.class)
   @JsonProperty(HINTS)
   private DataDocument hints;

   @JsonView(UserViews.DefaultView.class)
   @XmlJavaTypeAdapter(ZonedDateTimeAdapter.class)
   @JsonDeserialize(using = ZonedDateTimeDeserializer.class)
   private ZonedDateTime lastLoggedIn;

   @JsonView(UserViews.DefaultView.class)
   private String timeZone;

   @JsonView(UserViews.DefaultView.class)
   private String language;

   @JsonView(UserViews.DefaultView.class)
   @JsonProperty(ONBOARDING)
   private UserOnboarding onboarding;

   /* computed from the server configuration, never stored and never accepted from a client */
   @JsonView(UserViews.FullView.class)
   @JsonProperty(value = ADMIN, access = JsonProperty.Access.READ_ONLY)
   private boolean admin = false;

   public User(final String email) {
      this.email = email;
      this.organizations = new HashSet<>();
   }

   public User(final String id, final String name, final String email, final Set<String> organizations) {
      this.id = id;
      this.name = name;
      this.email = email;
      this.organizations = organizations;
   }

   @JsonCreator
   public User(@JsonProperty(ID) final String id,
         @JsonProperty(NAME) final String name,
         @JsonProperty(EMAIL) final String email,
         @JsonProperty(ORGANIZATIONS) final Set<String> organizations,
         @JsonProperty(WISHES) final List<String> wishes,
         @JsonProperty(AGREEMENT) final Boolean agreement,
         @JsonProperty(AGREEMENT_DATE) final ZonedDateTime agreementDate,
         @JsonProperty(NEWSLETTER) final Boolean newsletter,
         @JsonProperty(WIZARD_DISMISSED) final Boolean wizardDismissed,
         @JsonProperty(REFERRAL) final String referral,
         @JsonProperty(NOTIFICATIONS_SETTINGS) final NotificationsSettings notifications,
         @JsonProperty(HINTS) final DataDocument hints) {
      this.id = id;
      this.name = name;
      this.email = email;
      this.organizations = organizations;
      this.wishes = wishes;
      this.agreement = agreement;
      this.agreementDate = agreementDate;
      this.newsletter = newsletter;
      this.wizardDismissed = wizardDismissed;
      this.referral = referral;
      this.notifications = notifications;
      this.hints = hints;
   }

   public String getId() {
      return id;
   }

   public void setId(final String id) {
      this.id = id;
   }

   public String getName() {
      return name;
   }

   public void setName(final String name) {
      this.name = name;
   }

   public String getEmail() {
      return email;
   }

   public void setEmail(final String email) {
      this.email = email;
   }

   public Set<String> getAuthIds() {
      return authIds;
   }

   public void setAuthIds(final Set<String> authIds) {
      this.authIds = authIds;
   }

   public Set<String> getOrganizations() {
      return organizations;
   }

   public void setOrganizations(final Set<String> organizations) {
      this.organizations = organizations;
   }

   public void setOrganization(final String organizationId) {
      Set<String> organizations = new HashSet<>();
      organizations.add(organizationId);
      setOrganizations(organizations);
   }

   public DefaultWorkspace getDefaultWorkspace() {
      return defaultWorkspace;
   }

   public void setDefaultWorkspace(final DefaultWorkspace defaultWorkspace) {
      this.defaultWorkspace = defaultWorkspace;
   }

   public List<String> getWishes() {
      return wishes;
   }

   public void setWishes(final List<String> wishes) {
      this.wishes = wishes;
   }

   public Boolean hasAgreement() {
      return agreement;
   }

   public void setAgreement(final Boolean agreement) {
      this.agreement = agreement;
   }

   public ZonedDateTime getAgreementDate() {
      return agreementDate;
   }

   public void setAgreementDate(final ZonedDateTime agreementDate) {
      this.agreementDate = agreementDate;
   }

   public Boolean hasNewsletter() {
      return newsletter;
   }

   public void setNewsletter(final Boolean newsletter) {
      this.newsletter = newsletter;
   }

   public Boolean getWizardDismissed() {
      return wizardDismissed;
   }

   public void setWizardDismissed(final Boolean wizardDismissed) {
      this.wizardDismissed = wizardDismissed;
   }

   public String getReferral() {
      return referral;
   }

   public void setReferral(final String referral) {
      this.referral = referral;
   }

   public boolean isAffiliatePartner() {
      return affiliatePartner;
   }

   public void setAffiliatePartner(final boolean affiliatePartner) {
      this.affiliatePartner = affiliatePartner;
   }

   public boolean isEmailVerified() {
      return emailVerified;
   }

   public void setEmailVerified(final boolean emailVerified) {
      this.emailVerified = emailVerified;
   }

   public NotificationsSettings getNotifications() {
      return notifications;
   }

   @JsonIgnore
   public List<NotificationSetting> getNotificationsSettingsList() {
      return notifications != null ? notifications.getSettings() : Collections.emptyList();
   }

   public void setNotifications(final NotificationsSettings notifications) {
      this.notifications = notifications;
   }

   @JsonIgnore
   public String getNotificationsLanguage() {
      return notifications != null ? notifications.getLanguage() : null;
   }

   public DataDocument getHints() {
      return hints;
   }

   public void setHints(final DataDocument hints) {
      this.hints = hints;
   }

   public boolean hasNotificationEnabled(final NotificationType type, final NotificationChannel channel) {
      return notifications.getSettings().stream().anyMatch(n -> n.getNotificationType() == type && n.getNotificationChannel() == channel);
   }

   public String getTimeZone() {
      return timeZone;
   }

   public void setTimeZone(final String timeZone) {
      this.timeZone = timeZone;
   }

   public String getLanguage() {
      return language;
   }

   public void setLanguage(final String language) {
      this.language = language;
   }

   public UserOnboarding getOnboarding() {
      return onboarding;
   }

   public void setOnboarding(final UserOnboarding onboarding) {
      this.onboarding = onboarding;
   }

   @Override
   public String toString() {
      return "User{" +
            "id='" + id + '\'' +
            ", name='" + name + '\'' +
            ", email='" + email + '\'' +
            ", authIds=" + authIds +
            ", organizations=" + organizations +
            ", defaultWorkspace=" + defaultWorkspace +
            ", agreement=" + agreement +
            ", agreementDate=" + agreementDate +
            ", newsletter=" + newsletter +
            ", wizardDismissed=" + wizardDismissed +
            ", wishes=" + wishes +
            ", lastLoggedIn=" + lastLoggedIn +
            ", referral=" + referral +
            ", affiliatePartner=" + affiliatePartner +
            ", emailVerified=" + emailVerified +
            ", onboarding=" + onboarding +
            ", notifications=" + notifications +
            ", hints=" + hints +
            ", language=" + language +
            ", timeZone=" + timeZone +
            '}';
   }

   @Override
   public boolean equals(final Object o) {
      if (this == o) {
         return true;
      }
      if (o == null || getClass() != o.getClass()) {
         return false;
      }
      final User user = (User) o;
      return Objects.equals(id, user.id);
   }

   @Override
   public int hashCode() {
      return Objects.hash(id);
   }

   public boolean isAdmin() {
      return admin;
   }

   public void setAdmin(final boolean admin) {
      this.admin = admin;
   }

   public void setLastLoggedIn(final ZonedDateTime lastLoggedIn) {
      this.lastLoggedIn = lastLoggedIn;
   }

   public ZonedDateTime getLastLoggedIn() {
      return lastLoggedIn;
   }

   @Override
   public void checkHealth() throws InsaneObjectException {
      checkStringLength("name", name, MAX_STRING_LENGTH);
      checkStringLength("email", email, MAX_STRING_LENGTH);
      checkStringLength("timeZone", timeZone, MAX_STRING_LENGTH);
   }
}
