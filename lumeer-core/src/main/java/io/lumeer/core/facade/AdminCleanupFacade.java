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

import io.lumeer.api.model.AdminJob;
import io.lumeer.core.admin.AdminJobRunner;
import io.lumeer.core.admin.AdminJobStore;
import io.lumeer.core.exception.BadFormatException;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;

/**
 * Starts and watches the cleanup jobs of the administration interface. They touch all organizations,
 * hence every public method must start with {@link io.lumeer.core.auth.PermissionsChecker#checkSystemPermission()}.
 */
@RequestScoped
public class AdminCleanupFacade extends AbstractFacade {

   @Inject
   private AdminJobRunner jobRunner;

   @Inject
   private AdminJobStore jobStore;

   public AdminJob getOrganizationsCleanup() {
      permissionsChecker.checkSystemPermission();

      return jobStore.get(AdminJob.ORGANIZATIONS_CLEANUP);
   }

   /**
    * Starts deleting all organizations where nobody has logged in for the given number of months.
    */
   public AdminJob startOrganizationsCleanup(final int months) {
      permissionsChecker.checkSystemPermission();

      return started(jobRunner.startOrganizationsCleanup(months));
   }

   public AdminJob getOrphans() {
      permissionsChecker.checkSystemPermission();

      return jobStore.get(AdminJob.ORPHANS);
   }

   /**
    * Starts counting what deleted organizations, projects, tables and link types left behind.
    *
    * @param remove
    *       true to remove it as well
    */
   public AdminJob startOrphans(final boolean remove) {
      permissionsChecker.checkSystemPermission();

      return started(jobRunner.startOrphans(remove));
   }

   private AdminJob started(final AdminJob job) {
      if (job == null) {
         throw new BadFormatException("Another administration job is running.");
      }
      return job;
   }
}
