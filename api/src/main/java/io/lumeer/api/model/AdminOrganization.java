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

import java.util.Date;

/**
 * Overview of an organization for the administration interface.
 */
public class AdminOrganization {

   private final String id;
   private final String code;
   private final String name;
   private final String icon;
   private final String color;
   private final String description;
   private final Date creationDate;
   private final int usersCount;
   private final Date lastLogin;
   private Integer projectsCount;
   private Payment.ServiceLevel serviceLevel = Payment.ServiceLevel.FREE;
   private Date validUntil;

   public AdminOrganization(final Organization organization, final int usersCount, final Date lastLogin) {
      this.id = organization.getId();
      this.code = organization.getCode();
      this.name = organization.getName();
      this.icon = organization.getIcon();
      this.color = organization.getColor();
      this.description = organization.getDescription();
      this.creationDate = organization.getCreationDate() != null ? Date.from(organization.getCreationDate().toInstant()) : null;
      this.usersCount = usersCount;
      this.lastLogin = lastLogin;
   }

   public String getId() {
      return id;
   }

   public String getCode() {
      return code;
   }

   public String getName() {
      return name;
   }

   public String getIcon() {
      return icon;
   }

   public String getColor() {
      return color;
   }

   public String getDescription() {
      return description;
   }

   public Date getCreationDate() {
      return creationDate;
   }

   public int getUsersCount() {
      return usersCount;
   }

   public Date getLastLogin() {
      return lastLogin;
   }

   public Integer getProjectsCount() {
      return projectsCount;
   }

   public void setProjectsCount(final Integer projectsCount) {
      this.projectsCount = projectsCount;
   }

   public Payment.ServiceLevel getServiceLevel() {
      return serviceLevel;
   }

   public void setServiceLevel(final Payment.ServiceLevel serviceLevel) {
      this.serviceLevel = serviceLevel;
   }

   public Date getValidUntil() {
      return validUntil;
   }

   public void setValidUntil(final Date validUntil) {
      this.validUntil = validUntil;
   }
}
