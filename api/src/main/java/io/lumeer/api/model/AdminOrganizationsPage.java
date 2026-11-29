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

import java.util.List;

/**
 * One page of organizations for the administration interface.
 */
public class AdminOrganizationsPage {

   private final List<AdminOrganization> organizations;
   private final int totalCount;

   public AdminOrganizationsPage(final List<AdminOrganization> organizations, final int totalCount) {
      this.organizations = organizations;
      this.totalCount = totalCount;
   }

   public List<AdminOrganization> getOrganizations() {
      return organizations;
   }

   public int getTotalCount() {
      return totalCount;
   }
}
