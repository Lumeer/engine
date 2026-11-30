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

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * State of a long running administration job. Times are in milliseconds since the epoch.
 */
public class AdminJob {

   public static final String ORGANIZATIONS_CLEANUP = "organizationsCleanup";
   public static final String ORPHANS = "orphans";

   public enum State {
      /** the job has never been started */
      NONE,
      RUNNING,
      FINISHED,
      FAILED,
      /** the job did not report for a long time, most likely the server was restarted */
      INTERRUPTED
   }

   public enum Phase {
      FINDING_ORGANIZATIONS,
      DELETING_ORGANIZATIONS,
      FINDING_ORPHANS,
      REMOVING_ORPHANS
   }

   private String name;
   private State state = State.NONE;
   private Phase phase;
   private boolean dryRun;
   private int organizations;
   private int organizationsDeleted;
   private int orphans;
   private int orphansRemoved;
   private int failed;
   private Map<String, Integer> orphanKinds = new LinkedHashMap<>();
   private Long startedAt;
   private Long updatedAt;
   private Long finishedAt;
   private String message;

   public AdminJob() {
   }

   public AdminJob(final String name) {
      this.name = name;
   }

   public String getName() {
      return name;
   }

   public void setName(final String name) {
      this.name = name;
   }

   public State getState() {
      return state;
   }

   public void setState(final State state) {
      this.state = state;
   }

   public Phase getPhase() {
      return phase;
   }

   public void setPhase(final Phase phase) {
      this.phase = phase;
   }

   public boolean isDryRun() {
      return dryRun;
   }

   public void setDryRun(final boolean dryRun) {
      this.dryRun = dryRun;
   }

   public int getOrganizations() {
      return organizations;
   }

   public void setOrganizations(final int organizations) {
      this.organizations = organizations;
   }

   public int getOrganizationsDeleted() {
      return organizationsDeleted;
   }

   public void setOrganizationsDeleted(final int organizationsDeleted) {
      this.organizationsDeleted = organizationsDeleted;
   }

   public int getOrphans() {
      return orphans;
   }

   public void setOrphans(final int orphans) {
      this.orphans = orphans;
   }

   public int getOrphansRemoved() {
      return orphansRemoved;
   }

   public void setOrphansRemoved(final int orphansRemoved) {
      this.orphansRemoved = orphansRemoved;
   }

   public int getFailed() {
      return failed;
   }

   public void setFailed(final int failed) {
      this.failed = failed;
   }

   public Map<String, Integer> getOrphanKinds() {
      return orphanKinds;
   }

   public void setOrphanKinds(final Map<String, Integer> orphanKinds) {
      this.orphanKinds = orphanKinds != null ? orphanKinds : new LinkedHashMap<>();
   }

   public Long getStartedAt() {
      return startedAt;
   }

   public void setStartedAt(final Long startedAt) {
      this.startedAt = startedAt;
   }

   public Long getUpdatedAt() {
      return updatedAt;
   }

   public void setUpdatedAt(final Long updatedAt) {
      this.updatedAt = updatedAt;
   }

   public Long getFinishedAt() {
      return finishedAt;
   }

   public void setFinishedAt(final Long finishedAt) {
      this.finishedAt = finishedAt;
   }

   public String getMessage() {
      return message;
   }

   public void setMessage(final String message) {
      this.message = message;
   }
}
